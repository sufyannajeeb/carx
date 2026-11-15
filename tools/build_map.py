#!/usr/bin/env python3
"""
Builds the offline map + routing data for carx from an OpenStreetMap extract.

Input : kerala.osm.pbf  (OSM France / Geofabrik extract)
Output: app/src/main/assets/map/kerala.bin   (render ways, names, places)
        app/src/main/assets/map/graph.bin    (routing nodes + edges)

Everything is projected to Web-Mercator "world pixels" at zoom 20 and stored
as int32 varint deltas, so the Android side can draw and route with no
internet and no extra libraries.

Data © OpenStreetMap contributors, ODbL 1.0.
"""
import math
import os
import struct
import sys
from array import array

import osmium

# ---------------------------------------------------------------- settings
MIN_LNG, MIN_LAT, MAX_LNG, MAX_LAT = 74.2, 7.4, 78.1, 13.5

WORLD = 256 * (1 << 20)          # world pixels at zoom 20
M_PER_PX = 0.1493                # at the equator

# render classes
C_MOTORWAY, C_TRUNK, C_PRIMARY, C_SECONDARY, C_TERTIARY = 1, 2, 3, 4, 5
C_MINOR, C_LINK, C_RAIL = 6, 7, 8
C_RIVER, C_WATER, C_GREEN = 9, 10, 11
C_COAST = 12

DRIVE_CLASS = {
    'motorway': C_MOTORWAY, 'trunk': C_TRUNK, 'primary': C_PRIMARY,
    'secondary': C_SECONDARY, 'tertiary': C_TERTIARY,
    'unclassified': C_MINOR, 'residential': C_MINOR, 'living_street': C_MINOR,
    'motorway_link': C_LINK, 'trunk_link': C_LINK, 'primary_link': C_LINK,
    'secondary_link': C_LINK, 'tertiary_link': C_LINK,
}
LINK_PARENT = {
    'motorway_link': 'motorway', 'trunk_link': 'trunk', 'primary_link': 'primary',
    'secondary_link': 'secondary', 'tertiary_link': 'tertiary',
}

SPEED = {
    C_MOTORWAY: 70, C_TRUNK: 60, C_PRIMARY: 50, C_SECONDARY: 45,
    C_TERTIARY: 40, C_MINOR: 25, C_LINK: 40,
}

# simplification tolerance in metres, per render class
TOLERANCE = {
    C_MOTORWAY: 8, C_TRUNK: 8, C_PRIMARY: 8, C_SECONDARY: 10,
    C_TERTIARY: 12, C_MINOR: 18, C_LINK: 10, C_RAIL: 15,
    C_RIVER: 15, C_WATER: 25, C_GREEN: 35, C_COAST: 25,
}

# road classes that are part of the routing graph
ROUTABLE = {C_MOTORWAY, C_TRUNK, C_PRIMARY, C_SECONDARY, C_TERTIARY, C_MINOR, C_LINK}

# ---------------------------------------------------------------- projection
def merc(lat, lng):
    x = (lng + 180.0) / 360.0 * WORLD
    s = math.sin(math.radians(lat))
    y = (0.5 - math.log((1.0 + s) / (1.0 - s)) / (4.0 * math.pi)) * WORLD
    return int(round(x)), int(round(y))


def unmerc(x, y):
    lng = x / WORLD * 360.0 - 180.0
    lat = math.degrees(math.atan(math.sinh(math.pi * (1.0 - 2.0 * y / WORLD))))
    return lat, lng


def haversine(lat1, lng1, lat2, lng2):
    r = 6371000.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp = math.radians(lat2 - lat1)
    dl = math.radians(lng2 - lng1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.atan2(math.sqrt(a), math.sqrt(1 - a))


# ---------------------------------------------------------------- simplify
def simplify(points, tol_px):
    """Douglas-Peucker on a list of (x, y) ints. Returns kept points."""
    if len(points) < 3 or tol_px <= 0:
        return points
    keep = [False] * len(points)
    keep[0] = keep[-1] = True
    stack = [(0, len(points) - 1)]
    while stack:
        a, b = stack.pop()
        if b <= a + 1:
            continue
        ax, ay = points[a]
        bx, by = points[b]
        dx, dy = bx - ax, by - ay
        seg = math.hypot(dx, dy)
        best_i, best_d = -1, -1.0
        for i in range(a + 1, b):
            px, py = points[i]
            if seg < 1e-9:
                d = math.hypot(px - ax, py - ay)
            else:
                d = abs(dy * px - dx * py + bx * ay - by * ax) / seg
            if d > best_d:
                best_i, best_d = i, d
        if best_d > tol_px:
            keep[best_i] = True
            stack.append((a, best_i))
            stack.append((best_i, b))
    return [p for p, k in zip(points, keep) if k]


def simplify_keep(points, fixed_idx, tol_px):
    """Simplify each stretch between fixed indices, keeping the joints exactly."""
    fixed = sorted(set(i for i in fixed_idx if 0 <= i < len(points)))
    if not fixed or fixed[0] != 0:
        fixed.insert(0, 0)
    if fixed[-1] != len(points) - 1:
        fixed.append(len(points) - 1)
    if len(fixed) < 2:
        return points, {0: 0}

    out = []
    mapping = {}
    for n, (a, b) in enumerate(zip(fixed, fixed[1:])):
        part = points[a:b + 1]
        simplified = simplify(part, tol_px)
        if n > 0:
            simplified = simplified[1:]
        start = len(out)
        out.extend(simplified)
        mapping[a] = start
        mapping[b] = len(out) - 1
    return out, mapping


# ---------------------------------------------------------------- collect
class Collector(osmium.SimpleHandler):
    def __init__(self):
        super().__init__()
        self.ways = []      # render ways (with graph info)
        self.places = []    # (name, kind, lat, lng)
        self.coast = []     # coastline chains

    def node(self, n):
        tags = n.tags
        place = tags.get('place')
        if place in ('city', 'town', 'village') and 'name' in tags:
            if MIN_LAT <= n.location.lat <= MAX_LAT and MIN_LNG <= n.location.lon <= MAX_LNG:
                self.places.append((tags['name'], place, n.location.lat, n.location.lon))

    def way(self, w):
        tags = w.tags
        hw = tags.get('highway')
        cls = None
        if hw in DRIVE_CLASS:
            cls = DRIVE_CLASS[hw]
        elif tags.get('railway') == 'rail':
            cls = C_RAIL
        elif tags.get('waterway') in ('river', 'canal'):
            cls = C_RIVER
        elif tags.get('natural') == 'water' or tags.get('waterway') == 'riverbank' \
                or tags.get('landuse') == 'reservoir':
            cls = C_WATER
        elif tags.get('landuse') == 'forest' or tags.get('natural') == 'wood':
            cls = C_GREEN
        elif tags.get('natural') == 'coastline':
            cls = C_COAST

        if cls is None:
            return

        # drivable? access rules
        routable = cls in ROUTABLE
        if routable:
            for key in ('access', 'motor_vehicle', 'vehicle'):
                if tags.get(key) in ('no', 'private'):
                    routable = False
            if tags.get('service') == 'parking_aisle':
                routable = False

        pts = []
        ids = []
        try:
            for n in w.nodes:
                if n.location.valid():
                    x, y = merc(n.location.lat, n.location.lon)
                    pts.append((x, y))
                    ids.append(n.ref)
        except osmium.InvalidLocationError:
            return
        if len(pts) < 2:
            return

        oneway = 0
        if routable:
            ot = (tags.get('oneway') or '').lower()
            if ot in ('yes', 'true', '1'):
                oneway = 1
            elif ot == '-1':
                oneway = -1
            elif tags.get('junction') == 'roundabout' or hw in ('motorway', 'motorway_link'):
                oneway = 1

        speed = SPEED.get(cls, 30)
        if hw in LINK_PARENT:
            speed = SPEED.get(DRIVE_CLASS.get(LINK_PARENT[hw], C_LINK), 40)

        name = tags.get('name', '').strip()
        self.ways.append({
            'cls': cls,
            'routable': routable,
            'oneway': oneway,
            'speed': speed,
            'name': name,
            'pts': pts,
            'ids': ids,
        })

        if cls == C_COAST:
            self.coast.append(pts)


# ---------------------------------------------------------------- varint
def uvarint(out, n):
    while True:
        b = n & 0x7F
        n >>= 7
        if n:
            out.append(b | 0x80)
        else:
            out.append(b)
            break


def zigzag(n):
    return (n << 1) ^ (n >> 31)


def svarint(out, n):
    uvarint(out, zigzag(n))


# ---------------------------------------------------------------- main
def main(pbf_path, assets_dir):
    print('reading', pbf_path)
    col = Collector()
    col.apply_file(pbf_path, locations=True)
    print('ways: %d   places: %d   coast chains: %d'
          % (len(col.ways), len(col.places), len(col.coast)))

    # ---- junction detection over routable ways
    usage = {}
    for w in col.ways:
        if not w['routable']:
            continue
        for nid in w['ids']:
            usage[nid] = usage.get(nid, 0) + 1
    junctions = {nid for nid, c in usage.items() if c > 1}
    print('graph nodes (junctions): %d' % len(junctions))
    del usage

    # ---- names table
    names = ['']
    name_id = {'': 0}

    def nid_of(name):
        if not name:
            return 0
        if name not in name_id:
            name_id[name] = len(names)
            names.append(name)
        return name_id[name]

    # ---- serialise render ways + build graph
    map_out = bytearray()
    map_out += b'CARXMAP1'
    map_out += struct.pack('<i', 0)  # way count placeholder

    nodes_x, nodes_y = array('i'), array('i')
    node_index = {}
    edges = []  # from,to,length,speed,flags,nameId,wayId,startPt,endPt

    way_count = 0
    total_pts = 0
    for wi, w in enumerate(col.ways):
        cls = w['cls']
        pts = w['pts']
        tol_px = TOLERANCE.get(cls, 12) / M_PER_PX

        if w['routable']:
            fixed = [0, len(pts) - 1]
            for i, nid in enumerate(w['ids']):
                if nid in junctions:
                    fixed.append(i)
            fixed = sorted(set(fixed))
            simple, mapping = simplify_keep(pts, fixed, tol_px)
        else:
            simple = simplify(pts, tol_px)
            mapping = {0: 0}

        if len(simple) < 2:
            continue

        name_idx = nid_of(w['name'])
        flags = 1 if w['oneway'] else 0

        map_out += struct.pack('<BBHH', cls, flags, name_idx, len(simple))
        map_out += struct.pack('<ii', simple[0][0], simple[0][1])
        px, py = simple[0]
        for x, y in simple[1:]:
            svarint(map_out, x - px)
            svarint(map_out, y - py)
            px, py = x, y
        total_pts += len(simple)
        way_count += 1

        if not w['routable']:
            continue

        # ---- graph edges between consecutive junctions
        fixed = sorted(mapping.keys())
        for a, b in zip(fixed, fixed[1:]):
            ia, ib = mapping[a], mapping[b]
            if ia == ib:
                continue
            seg = simple[ia:ib + 1]
            length = 0.0
            prev = seg[0]
            plat, plng = unmerc(*prev)
            for p in seg[1:]:
                lat, lng = unmerc(*p)
                length += haversine(plat, plng, lat, lng)
                plat, plng = lat, lng
            if length < 0.5:
                continue
            nid_a, nid_b = w['ids'][a], w['ids'][b]
            if nid_a not in node_index:
                node_index[nid_a] = len(nodes_x)
                nodes_x.append(simple[ia][0])
                nodes_y.append(simple[ia][1])
            if nid_b not in node_index:
                node_index[nid_b] = len(nodes_x)
                nodes_x.append(simple[ib][0])
                nodes_y.append(simple[ib][1])
            frm, to = node_index[nid_a], node_index[nid_b]
            if w['oneway'] == -1:
                frm, to = to, frm
                ia, ib = ib, ia
            edges.append((frm, to, int(min(65535, round(length))), w['speed'],
                          flags, name_idx, way_count - 1, ia, ib))

    # ---- coastline -> land polygon
    land_pts = build_land(col.coast)
    if land_pts:
        map_out += struct.pack('<BBHH', C_COAST, 0, 0, len(land_pts))
        map_out += struct.pack('<ii', land_pts[0][0], land_pts[0][1])
        px, py = land_pts[0]
        for x, y in land_pts[1:]:
            svarint(map_out, x - px)
            svarint(map_out, y - py)
            px, py = x, y
        way_count += 1
        total_pts += len(land_pts)

    # way count + names + places
    map_out[8:12] = struct.pack('<i', way_count)

    place_names = []
    for name, kind, lat, lng in col.places:
        idx = nid_of(name)
        x, y = merc(lat, lng)
        kind_code = {'city': 1, 'town': 2, 'village': 3}[kind]
        place_names.append(struct.pack('<BHii', kind_code, idx, x, y))
    map_out += struct.pack('<i', len(place_names))
    for p in place_names:
        map_out += p

    map_out += struct.pack('<i', len(names))
    for name in names:
        raw = name.encode('utf-8')
        map_out += struct.pack('<H', len(raw)) + raw

    os.makedirs(assets_dir, exist_ok=True)
    map_path = os.path.join(assets_dir, 'kerala.bin')
    with open(map_path, 'wb') as f:
        f.write(map_out)
    print('map: %s  %.1f MB  ways=%d points=%d names=%d places=%d'
          % (map_path, len(map_out) / 1e6, way_count, total_pts, len(names), len(place_names)))

    # ---- graph file
    g = bytearray()
    g += b'CARXGRF1'
    g += struct.pack('<ii', len(nodes_x), len(edges))
    for x, y in zip(nodes_x, nodes_y):
        g += struct.pack('<ii', x, y)
    for frm, to, length, speed, flags, name_idx, way_id, sp, ep in edges:
        g += struct.pack('<iiHBBHIHH', frm, to, length, speed, flags, name_idx, way_id, sp, ep)
    graph_path = os.path.join(assets_dir, 'graph.bin')
    with open(graph_path, 'wb') as f:
        f.write(g)
    print('graph: %s  %.1f MB  nodes=%d edges=%d'
          % (graph_path, len(g) / 1e6, len(nodes_x), len(edges)))


def build_land(coast_chains):
    """Join coastline chains into one line and close it along the east edge."""
    if not coast_chains:
        return []

    # keep chains with at least 2 points
    chains = [c for c in coast_chains if len(c) >= 2]
    if not chains:
        return []

    # greedy join by nearest endpoints (Kerala coast is one long line)
    used = [False] * len(chains)
    line = list(chains[0])
    used[0] = True
    for _ in range(len(chains) - 1):
        best = None
        for i, c in enumerate(chains):
            if used[i]:
                continue
            for rev in (False, True):
                cand = c[::-1] if rev else c
                d = abs(cand[0][0] - line[-1][0]) + abs(cand[0][1] - line[-1][1])
                if best is None or d < best[0]:
                    best = (d, i, rev)
        if best is None:
            break
        d, i, rev = best
        if d > 20000:   # 20 km gap -> stop joining
            break
        cand = chains[i][::-1] if rev else chains[i]
        line.extend(cand[1:] if cand[0] == line[-1] else cand)
        used[i] = True

    # orient north -> south
    if line[0][1] > line[-1][1]:
        line.reverse()

    # extend to the bbox edges, then close along the east side
    x0, _ = line[0]
    x1, _ = line[-1]
    top = merc(MAX_LAT - 0.01, unmerc(x0, line[0][1])[1])
    bot = merc(MIN_LAT + 0.01, unmerc(x1, line[-1][1])[1])
    east = merc(MAX_LAT, MAX_LNG)[0]

    poly = [top] + line + [bot, (east, bot[1]), (east, top[1])]
    # drop consecutive duplicates
    out = [poly[0]]
    for p in poly[1:]:
        if p != out[-1]:
            out.append(p)
    return out


if __name__ == '__main__':
    pbf = sys.argv[1] if len(sys.argv) > 1 else 'kerala.osm.pbf'
    assets = sys.argv[2] if len(sys.argv) > 2 else 'app/src/main/assets/map'
    main(pbf, assets)
