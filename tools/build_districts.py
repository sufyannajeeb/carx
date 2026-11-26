#!/usr/bin/env python3
"""Build the app's compact offline district-boundary asset.

Inputs are the geoBoundaries simplified GeoJSON files for India:

  https://www.geoboundaries.org/api/current/gbOpen/IND/ADM2/
  https://www.geoboundaries.org/api/current/gbOpen/IND/ADM1/

ADM2 (district) polygons are simplified and clipped by selection to the area
covered by carx. ADM1 (state) polygons are used only to label each district.

Output format (one line per outer ring):

  district<TAB>state<TAB>lng,lat;lng,lat;...

Usage:
  python tools/build_districts.py ind_adm2.geojson ind_adm1.geojson \
      app/src/main/assets/districts.tsv

Sources: geoBoundaries (_india_ ADM2: ODbL 1.0, ADM1: CC BY 2.5 IN).
"""

import argparse
import json
import math
import sys
import unicodedata

BBOX = (74.1, 7.3, 78.2, 13.6)  # min_lng, min_lat, max_lng, max_lat
TOLERANCE = 0.00012             # degrees, roughly 13 m at this latitude


def plain(name):
    """Drop diacritics so geoBoundaries' 'Tamil Nādu' matches the app's name."""
    return "".join(c for c in unicodedata.normalize("NFKD", name)
                   if not unicodedata.combining(c))


def outer_rings(geom):
    if geom["type"] == "Polygon":
        return [geom["coordinates"][0]]
    if geom["type"] == "MultiPolygon":
        return [polygon[0] for polygon in geom["coordinates"]]
    return []


def ring_bbox(ring):
    lons = [p[0] for p in ring]
    lats = [p[1] for p in ring]
    return min(lons), min(lats), max(lons), max(lats)


def intersects(box, other):
    return not (box[2] < other[0] or box[0] > other[2] or
                box[3] < other[1] or box[1] > other[3])


def point_in_ring(x, y, ring):
    inside = False
    j = len(ring) - 1
    for i in range(len(ring)):
        xi, yi = ring[i]
        xj, yj = ring[j]
        if (yi > y) != (yj > y) and x < (xj - xi) * (y - yi) / (yj - yi) + xi:
            inside = not inside
        j = i
    return inside


def in_any_ring(x, y, rings):
    return any(point_in_ring(x, y, ring) for ring in rings)


def ring_area(ring):
    total = 0.0
    for (x1, y1), (x2, y2) in zip(ring, ring[1:]):
        total += x1 * y2 - x2 * y1
    return abs(total) / 2


def interior_point(rings):
    best = max(rings, key=ring_area)
    xs = [p[0] for p in best]
    ys = [p[1] for p in best]
    cx, cy = sum(xs) / len(xs), sum(ys) / len(ys)
    if in_any_ring(cx, cy, rings):
        return cx, cy
    min_x, min_y, max_x, max_y = ring_bbox(best)
    for i in range(1, 20):
        for j in range(1, 20):
            x = min_x + (max_x - min_x) * i / 20
            y = min_y + (max_y - min_y) * j / 20
            if in_any_ring(x, y, rings):
                return x, y
    return cx, cy


def perpendicular_distance(p, a, b):
    dx, dy = b[0] - a[0], b[1] - a[1]
    if dx == 0 and dy == 0:
        return math.hypot(p[0] - a[0], p[1] - a[1])
    t = ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / (dx * dx + dy * dy)
    t = max(0.0, min(1.0, t))
    return math.hypot(p[0] - (a[0] + t * dx), p[1] - (a[1] + t * dy))


def rdp(points, tolerance):
    if len(points) <= 2:
        return points
    start, end = points[0], points[-1]
    index, farthest = 0, -1.0
    for i in range(1, len(points) - 1):
        d = perpendicular_distance(points[i], start, end)
        if d > farthest:
            index, farthest = i, d
    if farthest <= tolerance:
        return [start, end]
    return rdp(points[:index + 1], tolerance)[:-1] + rdp(points[index:], tolerance)


def simplify_ring(ring, tolerance):
    ring = [tuple(p) for p in ring]
    if ring[0] == ring[-1]:
        ring = ring[:-1]
    if len(ring) < 3:
        return ring + [ring[0]] if ring else ring
    start = 0
    far = max(range(len(ring)), key=lambda i: math.hypot(
        ring[i][0] - ring[start][0], ring[i][1] - ring[start][1]))
    # Walk around the closed ring in both directions from the farthest point.
    a = [ring[i] for i in range(start, far + 1)]
    b = [ring[i] for i in range(far, len(ring))] + [ring[start]]
    result = rdp(a, tolerance)[:-1] + rdp(b, tolerance)[:-1]
    if len(result) < 3:
        return ring + [ring[start]]
    return result + [result[0]]


def state_for_rings(rings, states):
    x, y = interior_point(rings)
    for name, state_rings in states:
        if in_any_ring(x, y, state_rings):
            return name
    # Lakes cause a few district centroids to fall outside the state polygon.
    # Sample points pulled in from the district boundary and take the majority.
    votes = {}
    for ring in rings:
        step = max(1, len(ring) // 80)
        for px, py in ring[::step]:
            for fraction in (0.02, 0.1, 0.25):
                sx = px + (x - px) * fraction
                sy = py + (y - py) * fraction
                for name, state_rings in states:
                    if in_any_ring(sx, sy, state_rings):
                        votes[name] = votes.get(name, 0) + 1
                        break
    return max(votes, key=votes.get) if votes else None


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("adm2")
    parser.add_argument("adm1")
    parser.add_argument("output")
    args = parser.parse_args()

    with open(args.adm2, encoding="utf-8") as f:
        adm2 = json.load(f)
    with open(args.adm1, encoding="utf-8") as f:
        adm1 = json.load(f)

    states = []
    for feature in adm1["features"]:
        rings = outer_rings(feature["geometry"])
        states.append((plain(feature["properties"]["shapeName"]), rings))

    lines = [
        "# Offline district boundaries for carx (WGS84 degrees).",
        "# Source: geoBoundaries India ADM2 (ODbL 1.0), labelled with ADM1 (CC BY 2.5 IN).",
        "# Format: district<TAB>state<TAB>lng,lat;lng,lat;...",
    ]
    kept = 0
    for feature in adm2["features"]:
        rings = outer_rings(feature["geometry"])
        if not rings or not any(intersects(BBOX, ring_bbox(r)) for r in rings):
            continue
        district = feature["properties"]["shapeName"]
        state = state_for_rings(rings, states)
        if state is None:
            print(f"WARN no state for {district}", file=sys.stderr)
            continue
        for ring in rings:
            if not intersects(BBOX, ring_bbox(ring)):
                continue
            simplified = simplify_ring(ring, TOLERANCE)
            if len(simplified) < 4:
                continue
            points = ";".join(f"{x:.6f},{y:.6f}" for x, y in simplified)
            lines.append(f"{district}\t{state}\t{points}")
            kept += 1

    with open(args.output, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")
    print(f"wrote {kept} rings to {args.output}")


if __name__ == "__main__":
    main()
