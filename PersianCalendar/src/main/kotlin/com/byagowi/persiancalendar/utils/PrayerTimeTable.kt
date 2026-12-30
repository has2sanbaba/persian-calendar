package com.byagowi.persiancalendar.utils

import com.byagowi.persiancalendar.entities.Clock
import com.byagowi.persiancalendar.entities.Jdn
import com.byagowi.persiancalendar.entities.PrayTime
import io.github.persiancalendar.praytimes.AsrMethod
import io.github.persiancalendar.praytimes.CalculationMethod
import io.github.persiancalendar.praytimes.Coordinates
import io.github.persiancalendar.praytimes.HighLatitudesMethod
import io.github.persiancalendar.praytimes.MidnightMethod
import io.github.persiancalendar.praytimes.PrayTimes
import java.util.GregorianCalendar
import java.util.SimpleTimeZone
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.round

private const val HOUR_MILLIS = 3_600_000.0
private const val DAY_MILLIS = 86_400_000L

/** A prayer occurrence with its absolute instant, rather than only a wrapped clock value. */
data class PrayerOccurrence(
    val prayer: PrayTime,
    val calculationDay: Jdn,
    val occurrenceDay: Jdn,
    val instantMillis: Long,
    val clock: Clock,
    val unwrappedHours: Double,
    val calculationOffsetMillis: Int,
) {
    /** Stable identity for delivery de-duplication across adjacent calculation days. */
    val identity: String get() = "${prayer.name}:$instantMillis"
}

/**
 * Prayer times for one civil calculation date.
 *
 * The pinned engine returns clocks in [0, 24). This table keeps those values for the existing
 * UI API, but also retains the absolute occurrence and the zone-correct wall clock. In
 * particular, an Isha at 01:11 on the following day is not confused with Fajr at 01:11 on the
 * calculation day.
 */
data class PrayerTimeTable(
    val calculationDay: Jdn,
    val timeZoneId: String,
    val calculationOffsetMillis: Int,
    val occurrences: Map<PrayTime, PrayerOccurrence>,
    val coordinates: Coordinates,
    val calculationMethod: CalculationMethod,
    val asrMethod: AsrMethod,
    val highLatitudesMethod: HighLatitudesMethod,
    val midnightMethod: MidnightMethod,
    private val timeZone: TimeZone = TimeZone.getTimeZone(timeZoneId),
) {
    fun value(prayTime: PrayTime): Double = occurrences[prayTime]?.clock?.value ?: Double.NaN

    /** Interpret a wall clock on this table's calculation date in the engine's fixed offset. */
    fun instantForClock(clock: Clock): Long? {
        val civil = calculationDay.toCivilDate()
        val date = GregorianCalendar(timeZone).apply {
            clear()
            set(civil.year, civil.month - 1, civil.dayOfMonth, 12, 0, 0)
        }
        return instantFor(date, calculationOffsetMillis, clock.value)
    }

    val imsak: Double get() = value(PrayTime.IMSAK)
    val fajr: Double get() = value(PrayTime.FAJR)
    val sunrise: Double get() = value(PrayTime.SUNRISE)
    val dhuhr: Double get() = value(PrayTime.DHUHR)
    val asr: Double get() = value(PrayTime.ASR)
    val sunset: Double get() = value(PrayTime.SUNSET)
    val maghrib: Double get() = value(PrayTime.MAGHRIB)
    val isha: Double get() = value(PrayTime.ISHA)
    val midnight: Double get() = value(PrayTime.MIDNIGHT)

    /** Calculate the same location and method for an adjacent civil calculation day. */
    fun tableForDay(dayOffset: Int): PrayerTimeTable {
        val civil = (calculationDay + dayOffset).toCivilDate()
        val adjacentZone = (timeZone.clone() as? TimeZone) ?: timeZone
        val date = GregorianCalendar(adjacentZone).apply {
            clear()
            set(civil.year, civil.month - 1, civil.dayOfMonth, 12, 0, 0)
        }
        return coordinates.calculatePrayTimes(
            calendar = date,
            calculationMethod = calculationMethod,
            asrMethod = asrMethod,
            highLatitudesMethod = highLatitudesMethod,
            midnightMethod = midnightMethod,
        )
    }

    private val nearbyTables: List<PrayerTimeTable> by lazy {
        listOf(tableForDay(-1), tableForDay(1), tableForDay(2))
    }

    /** Earliest future occurrence among [prayers], including nearby civil calculation days. */
    fun nextOccurrence(now: Long, prayers: Collection<PrayTime>): PrayerOccurrence? {
        val allowed = prayers.toList()
        if (allowed.isEmpty()) return null
        return (occurrences.values + nearbyTables.flatMap { it.occurrences.values })
            .asSequence()
            .filter { it.prayer in allowed && it.instantMillis > now }
            .minWithOrNull(
                compareBy<PrayerOccurrence> { it.instantMillis }
                    .thenBy { allowed.indexOf(it.prayer) },
            )
    }

    /** Identifies the calculation inputs used by an alarm, without logging coordinates. */
    fun calculationKey(): String = listOf(
        calculationDay.value.toString(),
        timeZoneId,
        calculationOffsetMillis.toString(),
        coordinates.latitude.toString(),
        coordinates.longitude.toString(),
        coordinates.elevation.toString(),
        calculationMethod.name,
        asrMethod.name,
        highLatitudesMethod.name,
        midnightMethod.name,
    ).joinToString("|")
}

internal fun calculatePrayerTimeTable(
    date: GregorianCalendar,
    coordinates: Coordinates,
    calculationMethod: CalculationMethod,
    asrMethod: AsrMethod,
    highLatitudesMethod: HighLatitudesMethod,
    midnightMethod: MidnightMethod,
): PrayerTimeTable {
    val zone = (date.timeZone.clone() as? TimeZone) ?: date.timeZone
    val year = date[GregorianCalendar.YEAR]
    val month = date[GregorianCalendar.MONTH] + 1
    val day = date[GregorianCalendar.DAY_OF_MONTH]
    // Noon avoids choosing the offset on the wrong side of a midnight DST transition.
    val reference = GregorianCalendar(zone).apply {
        clear()
        set(year, month - 1, day, 12, 0, 0)
    }
    val calculationOffsetMillis = reference.prayTimeOffsetMillis()
    val engineTimes = PrayTimes(
        calculationMethod,
        year,
        month,
        day,
        calculationOffsetMillis / HOUR_MILLIS,
        coordinates,
        asrMethod,
        highLatitudesMethod,
        midnightMethod,
    )
    val unwrapped = unwrapPrayerTimes(engineTimes, midnightMethod)
    val calculationDay = Jdn(date.toCivilDate())
    val occurrences = buildMap {
        for ((prayer, hours) in unwrapped) {
            val instant = instantFor(date, calculationOffsetMillis, hours) ?: continue
            val occurrenceDay = GregorianCalendar(zone).apply { timeInMillis = instant }
                .toCivilDate().let(::Jdn)
            val localMillis = try {
                Math.addExact(instant, zone.getOffset(instant).toLong())
            } catch (_: ArithmeticException) {
                continue
            }
            val millisOfDay = Math.floorMod(localMillis, DAY_MILLIS)
            put(
                prayer,
                PrayerOccurrence(
                    prayer = prayer,
                    calculationDay = calculationDay,
                    occurrenceDay = occurrenceDay,
                    instantMillis = instant,
                    clock = Clock(millisOfDay / HOUR_MILLIS),
                    unwrappedHours = hours,
                    calculationOffsetMillis = calculationOffsetMillis,
                ),
            )
        }
    }
    return PrayerTimeTable(
        calculationDay = calculationDay,
        timeZoneId = zone.id,
        calculationOffsetMillis = calculationOffsetMillis,
        occurrences = occurrences,
        coordinates = coordinates,
        calculationMethod = calculationMethod,
        asrMethod = asrMethod,
        highLatitudesMethod = highLatitudesMethod,
        midnightMethod = midnightMethod,
        timeZone = zone,
    )
}

private fun instantFor(date: GregorianCalendar, offsetMillis: Int, hours: Double): Long? {
    if (!hours.isFinite() || abs(hours) > 72.0) return null
    val base = GregorianCalendar(SimpleTimeZone(offsetMillis, "PrayerTimeTable")).apply {
        clear()
        set(
            date[GregorianCalendar.YEAR],
            date[GregorianCalendar.MONTH],
            date[GregorianCalendar.DAY_OF_MONTH],
            0,
            0,
            0,
        )
    }
    return try {
        Math.addExact(base.timeInMillis, Math.round(hours * HOUR_MILLIS))
    } catch (_: ArithmeticException) {
        null
    }
}

/**
 * Restore the day offset removed by the engine's final hour wrapping.
 *
 * The solar ordering constraints are sufficient here: Dhuhr is nearest local noon, sunrise and
 * Fajr precede it, sunset/Asr follow it, and Isha/Maghrib follow sunset. Midnight is constrained
 * by the same reference interval selected by the user. No new astronomical value is invented.
 */
internal fun unwrapPrayerTimes(
    times: PrayTimes,
    midnightMethod: MidnightMethod,
): Map<PrayTime, Double> {
    val raw = mapOf(
        PrayTime.IMSAK to times.imsak,
        PrayTime.FAJR to times.fajr,
        PrayTime.SUNRISE to times.sunrise,
        PrayTime.DHUHR to times.dhuhr,
        PrayTime.ASR to times.asr,
        PrayTime.SUNSET to times.sunset,
        PrayTime.MAGHRIB to times.maghrib,
        PrayTime.ISHA to times.isha,
        PrayTime.MIDNIGHT to times.midnight,
    )
    val result = mutableMapOf<PrayTime, Double>()
    val dhuhr = nearestNoon(raw.getValue(PrayTime.DHUHR)) ?: return result
    result[PrayTime.DHUHR] = dhuhr

    val sunrise = before(dhuhr, raw.getValue(PrayTime.SUNRISE))
    if (sunrise != null) {
        result[PrayTime.SUNRISE] = sunrise
        val fajr = before(sunrise, raw.getValue(PrayTime.FAJR))
        if (fajr != null) {
            result[PrayTime.FAJR] = fajr
            before(fajr, raw.getValue(PrayTime.IMSAK))?.let { result[PrayTime.IMSAK] = it }
        }
    }

    val sunset = after(dhuhr, raw.getValue(PrayTime.SUNSET))
    if (sunset != null) result[PrayTime.SUNSET] = sunset
    after(dhuhr, raw.getValue(PrayTime.ASR))?.let { result[PrayTime.ASR] = it }

    val maghrib = sunset?.let { after(it, raw.getValue(PrayTime.MAGHRIB)) }
    if (maghrib != null) result[PrayTime.MAGHRIB] = maghrib
    val ishaReference = maghrib ?: sunset
    if (ishaReference != null) {
        after(ishaReference, raw.getValue(PrayTime.ISHA))?.let { result[PrayTime.ISHA] = it }
    }

    val (start, endReference) = when (midnightMethod) {
        MidnightMethod.MidSunsetToSunrise -> sunset to sunrise
        MidnightMethod.MidSunsetToFajr -> sunset to result[PrayTime.FAJR]
        MidnightMethod.MidMaghribToSunrise -> maghrib to sunrise
        MidnightMethod.MidMaghribToFajr -> maghrib to result[PrayTime.FAJR]
    }
    if (start != null && endReference != null) {
        val end = strictlyAfter(start, endReference)
        val midnight = after(start, raw.getValue(PrayTime.MIDNIGHT))
        if (midnight != null && end != null && midnight in start..end) {
            result[PrayTime.MIDNIGHT] = midnight
        }
    }
    return result
}

private fun nearestNoon(value: Double): Double? {
    if (!value.isFinite()) return null
    return value + 24.0 * round((12.0 - value) / 24.0)
}

/** Latest wrapped occurrence at or before [reference], within one preceding day. */
private fun before(reference: Double, value: Double): Double? {
    if (!reference.isFinite() || !value.isFinite()) return null
    var result = value
    var guard = 0
    while (result > reference && guard++ < 4) result -= 24.0
    while (result < reference - 24.0 && guard++ < 8) result += 24.0
    return result.takeIf { it.isFinite() && abs(it - reference) <= 24.0 }
}

/** Earliest wrapped occurrence at or after [reference], within one following day. */
private fun after(reference: Double, value: Double): Double? {
    if (!reference.isFinite() || !value.isFinite()) return null
    var result = value
    var guard = 0
    while (result < reference && guard++ < 4) result += 24.0
    while (result > reference + 24.0 && guard++ < 8) result -= 24.0
    return result.takeIf { it.isFinite() && abs(it - reference) <= 24.0 }
}

private fun strictlyAfter(reference: Double, value: Double): Double? {
    if (!reference.isFinite() || !value.isFinite()) return null
    var result = value
    var guard = 0
    while (result <= reference && guard++ < 4) result += 24.0
    while (result > reference + 24.0 && guard++ < 8) result -= 24.0
    return result.takeIf { it.isFinite() && result > reference && result <= reference + 24.0 }
}
