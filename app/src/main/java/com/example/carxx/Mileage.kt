package com.example.carxx

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------- Mileage / fuel records (stored offline, with date and time) ----------
// A fill is saved in two steps:
//   1. save the litres when you fill up   -> record with km = 0 ("pending")
//   2. after the drive, save the km run   -> record gets km + completion time
data class FuelRecord(
    val at: Long,
    val liters: Double,
    val km: Double,
    val completedAt: Long = 0L
) {

    val isPending: Boolean
        get() = km <= 0.0

    val kmPerL: Double
        get() = if (liters > 0.0) km / liters else 0.0

    val lPer100Km: Double
        get() = if (km > 0.0) liters / km * 100.0 else 0.0

    val whenText: String
        get() = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.US).format(Date(at))

    val completedText: String?
        get() = if (completedAt <= 0L) null
        else SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.US).format(Date(completedAt))
}

private const val FUEL_KEY = "fuel_records"
private const val FUEL_MAX = 200
const val DRAFT_LITERS = "fuel_liters_draft"
const val DRAFT_KM = "fuel_km_draft"

/**
 * Parses the stored "fillTime|litres|km|completedTime" lines.
 * Old 3-field lines still load (treated as already completed).
 * A km value of 0 means the fill is still waiting for the km run.
 */
fun parseFuelRecords(raw: String): List<FuelRecord> =
    raw.split("\n")
        .filter { it.isNotBlank() }
        .mapNotNull { line ->
            val p = line.split("|")
            if (p.size < 3) return@mapNotNull null
            val at = p[0].toLongOrNull() ?: return@mapNotNull null
            val liters = p[1].toDoubleOrNull() ?: return@mapNotNull null
            val km = p[2].toDoubleOrNull() ?: return@mapNotNull null
            val completed = if (p.size >= 4) p[3].toLongOrNull() ?: 0L else at
            if (liters <= 0.0 || km < 0.0) null
            else FuelRecord(at, liters, km, if (km > 0.0 && completed <= 0L) at else completed)
        }
        .sortedByDescending { it.at }

fun serializeFuelRecords(records: List<FuelRecord>): String =
    records.sortedBy { it.at }
        .takeLast(FUEL_MAX)
        .joinToString("\n") { "${it.at}|${it.liters}|${it.km}|${it.completedAt}" }

fun readFuelRecords(c: Context): List<FuelRecord> =
    parseFuelRecords(Prefs.sp(c).getString(FUEL_KEY, "") ?: "")

fun pendingFuelRecord(c: Context): FuelRecord? =
    readFuelRecords(c).firstOrNull { it.isPending }

/** STEP 1 — save the litres that were just filled. */
fun saveFuelLitres(c: Context, liters: Double): FuelRecord {
    val record = FuelRecord(System.currentTimeMillis(), liters, 0.0, 0L)
    val sp = Prefs.sp(c)
    val lines = (sp.getString(FUEL_KEY, "") ?: "")
        .split("\n")
        .filter { it.isNotBlank() }
    val out = (lines + "${record.at}|${record.liters}|0.0|0")
        .takeLast(FUEL_MAX)
        .joinToString("\n")
    sp.edit().putString(FUEL_KEY, out).apply()
    return record
}

/** STEP 2 — attach the km run to the newest pending fill. */
fun completeFuelKm(c: Context, km: Double): FuelRecord? {
    val sp = Prefs.sp(c)
    val (updatedRaw, record) = completeFuelKmRecord(
        sp.getString(FUEL_KEY, "") ?: "",
        km,
        System.currentTimeMillis()
    )
    if (record != null) sp.edit().putString(FUEL_KEY, updatedRaw).apply()
    return record
}

/** Pure version of [completeFuelKm] so the two-step flow can be unit tested. */
fun completeFuelKmRecord(raw: String, km: Double, now: Long): Pair<String, FuelRecord?> {
    val records = parseFuelRecords(raw)
    val pending = records.firstOrNull { it.isPending } ?: return raw to null
    val updated = records.map {
        if (it.at == pending.at && it.isPending) it.copy(km = km, completedAt = now) else it
    }
    return serializeFuelRecords(updated) to updated.firstOrNull { it.at == pending.at }
}

/** Direct one-shot save (kept for callers that already know both values). */
fun saveFuelRecord(c: Context, liters: Double, km: Double): FuelRecord {
    val record = FuelRecord(System.currentTimeMillis(), liters, km, System.currentTimeMillis())
    val sp = Prefs.sp(c)
    val lines = (sp.getString(FUEL_KEY, "") ?: "")
        .split("\n")
        .filter { it.isNotBlank() }
    val out = (lines + "${record.at}|${record.liters}|${record.km}|${record.completedAt}")
        .takeLast(FUEL_MAX)
        .joinToString("\n")
    sp.edit().putString(FUEL_KEY, out).apply()
    return record
}

fun clearFuelRecords(c: Context) {
    Prefs.sp(c).edit().remove(FUEL_KEY).apply()
}

fun formatKmPerL(v: Double): String =
    if (v <= 0.0) "—" else String.format(Locale.US, "%.2f", v)
