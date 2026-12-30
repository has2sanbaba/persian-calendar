package com.byagowi.persiancalendar

import com.byagowi.persiancalendar.entities.Clock
import com.byagowi.persiancalendar.entities.PrayTime
import com.byagowi.persiancalendar.utils.calculatePrayTimes
import io.github.persiancalendar.praytimes.AsrMethod
import io.github.persiancalendar.praytimes.CalculationMethod
import io.github.persiancalendar.praytimes.Coordinates
import io.github.persiancalendar.praytimes.HighLatitudesMethod
import io.github.persiancalendar.praytimes.MidnightMethod
import java.util.GregorianCalendar
import java.util.SimpleTimeZone
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PrayerReliabilityTests {
    @Test
    fun `issue 450 keeps high latitude Isha on the following day`() {
        val table = table(
            coordinates = Coordinates(54.083333, 12.133333, 0.0),
            date = calendar(SimpleTimeZone(2 * HOUR_MILLIS, "issue-450"), 2019, 6, 9),
        )
        val fajr = table.occurrences.getValue(PrayTime.FAJR)
        val isha = table.occurrences.getValue(PrayTime.ISHA)

        assertEquals(table.calculationDay, fajr.occurrenceDay)
        assertEquals(fajr.occurrenceDay + 1, isha.occurrenceDay)
        assertEquals(DAY_MILLIS, isha.instantMillis - fajr.instantMillis)
        assertEquals(roundedMinutes(fajr.clock), roundedMinutes(isha.clock))
        assertEquals(71, roundedMinutes(fajr.clock)) // 01:11 in the issue report
        assertEquals(71, roundedMinutes(isha.clock))
    }

    @Test
    fun `adjacent tables retain fixed offsets and select the next occurrence`() {
        val table = table(
            coordinates = Coordinates(54.083333, 12.133333, 0.0),
            date = calendar(SimpleTimeZone(2 * HOUR_MILLIS, "issue-450"), 2019, 6, 9),
        )
        val isha = table.occurrences.getValue(PrayTime.ISHA)
        val next = table.nextOccurrence(isha.instantMillis - 1, listOf(PrayTime.FAJR, PrayTime.ISHA))

        assertEquals(PrayTime.ISHA, next?.prayer)
        assertEquals(isha.instantMillis, next?.instantMillis)
        assertEquals(2 * HOUR_MILLIS, table.tableForDay(1).calculationOffsetMillis)
        assertEquals(table.calculationDay + 1, table.tableForDay(1).calculationDay)

        val followingFajr = table.nextOccurrence(isha.instantMillis + 1, listOf(PrayTime.FAJR))
        assertEquals(PrayTime.FAJR, followingFajr?.prayer)
        assertEquals(isha.occurrenceDay, followingFajr?.occurrenceDay)
        assertEquals(isha.identity, isha.copy(calculationDay = isha.calculationDay + 1).identity)
        assertNotEquals(isha.identity, isha.copy(instantMillis = isha.instantMillis + 1).identity)
    }

    @Test
    fun `next occurrence uses absolute time when wrapped clocks coincide`() {
        val table = table(
            coordinates = Coordinates(54.083333, 12.133333, 0.0),
            date = calendar(SimpleTimeZone(2 * HOUR_MILLIS, "issue-450"), 2019, 6, 9),
        )
        val isha = table.occurrences.getValue(PrayTime.ISHA)
        val beforeIsha = checkNotNull(table.instantForClock(Clock(23.0)))

        val next = table.nextOccurrence(beforeIsha, listOf(PrayTime.FAJR, PrayTime.ISHA))

        assertEquals(PrayTime.ISHA, next?.prayer)
        assertEquals(isha.instantMillis, next?.instantMillis)
        assertEquals(
            table.occurrences.getValue(PrayTime.FAJR).instantMillis,
            table.instantForClock(table.occurrences.getValue(PrayTime.FAJR).clock),
        )

        val currentTable = table.tableForDay(1)
        val nextFromCurrentTable = currentTable.nextOccurrence(
            isha.instantMillis - 1,
            listOf(PrayTime.FAJR, PrayTime.ISHA),
        )
        assertEquals(PrayTime.ISHA, nextFromCurrentTable?.prayer)
        assertEquals(isha.instantMillis, nextFromCurrentTable?.instantMillis)
    }

    @Test
    fun `Tehran and Mashhad match fixed reference calculations`() {
        val tehran = table(
            coordinates = Coordinates(35.68, 51.42, 0.0),
            date = calendar(SimpleTimeZone((3.5 * HOUR_MILLIS).toInt(), "iran-test"), 2026, 6, 21),
        )
        assertEquals(182, roundedMinutes(tehran.occurrences.getValue(PrayTime.FAJR).clock)) // 03:02
        assertEquals(726, roundedMinutes(tehran.occurrences.getValue(PrayTime.DHUHR).clock)) // 12:06
        assertEquals(1185, roundedMinutes(tehran.occurrences.getValue(PrayTime.MAGHRIB).clock)) // 19:45
        assertEquals(1244, roundedMinutes(tehran.occurrences.getValue(PrayTime.ISHA).clock)) // 20:44

        val mashhad = table(
            coordinates = Coordinates(36.305729, 59.578370, 0.0),
            date = calendar(SimpleTimeZone((3.5 * HOUR_MILLIS).toInt(), "iran-test"), 2026, 6, 21),
        )
        assertEquals(146, roundedMinutes(mashhad.occurrences.getValue(PrayTime.FAJR).clock)) // 02:26
        assertEquals(693, roundedMinutes(mashhad.occurrences.getValue(PrayTime.DHUHR).clock)) // 11:33
        assertEquals(1154, roundedMinutes(mashhad.occurrences.getValue(PrayTime.MAGHRIB).clock)) // 19:14
        assertEquals(1214, roundedMinutes(mashhad.occurrences.getValue(PrayTime.ISHA).clock)) // 20:14
    }

    @Test
    fun `European high latitude rollover retains independent identities`() {
        val table = table(
            coordinates = Coordinates(59.9139, 10.7522, 0.0),
            date = calendar(SimpleTimeZone(2 * HOUR_MILLIS, "oslo-test"), 2026, 6, 21),
        )
        val fajr = table.occurrences.getValue(PrayTime.FAJR)
        val isha = table.occurrences.getValue(PrayTime.ISHA)
        assertNotEquals(fajr.identity, isha.identity)
        assertEquals(fajr.occurrenceDay + 1, isha.occurrenceDay)
        assertEquals(DAY_MILLIS, isha.instantMillis - fajr.instantMillis)
        assertTrue(table.occurrences.values.all { it.instantMillis > 0 })
    }

    @Test
    fun `DST transition days preserve absolute instants and zone clocks`() {
        val zone = TimeZone.getTimeZone("Europe/Berlin")
        for ((year, month, day) in listOf(Triple(2026, 3, 29), Triple(2026, 10, 25))) {
            val zonedDate = calendar(zone, year, month, day)
            val offset = zone.getOffset(zonedDate.timeInMillis)
            val fixedDate = calendar(SimpleTimeZone(offset, "fixed-test"), year, month, day)
            val zoned = table(Coordinates(52.52, 13.405, 0.0), zonedDate)
            val fixed = table(Coordinates(52.52, 13.405, 0.0), fixedDate)
            assertEquals(zoned.occurrences.keys, fixed.occurrences.keys)
            for ((prayer, occurrence) in zoned.occurrences) {
                assertEquals(
                    occurrence.instantMillis,
                    fixed.occurrences.getValue(prayer).instantMillis,
                    "Different instant for $prayer on $year-$month-$day",
                )
                val local = GregorianCalendar(zone).apply { timeInMillis = occurrence.instantMillis }
                val localHours = local[GregorianCalendar.HOUR_OF_DAY] +
                    local[GregorianCalendar.MINUTE] / 60.0 +
                    local[GregorianCalendar.SECOND] / 3600.0 +
                    local[GregorianCalendar.MILLISECOND] / 3_600_000.0
                assertTrue(abs(occurrence.clock.value - localHours) < 0.0001)
            }
        }
    }

    @Test
    fun `invalid polar output is not scheduled as a prayer`() {
        val table = table(
            coordinates = Coordinates(90.0, 0.0, 0.0),
            date = calendar(SimpleTimeZone(0, "polar-test"), 2026, 6, 21),
            highLatitudesMethod = HighLatitudesMethod.None,
        )
        assertFalse(table.occurrences.containsKey(PrayTime.FAJR))
        assertFalse(table.occurrences.containsKey(PrayTime.ISHA))
        assertTrue(table.occurrences.values.all { it.clock.value.isFinite() })
    }

    @Test
    fun `calculation key changes with timezone and coordinates`() {
        val date = calendar(TimeZone.getTimeZone("Europe/Berlin"), 2026, 6, 21)
        val first = table(Coordinates(52.52, 13.405, 0.0), date)
        val otherZone = table(Coordinates(52.52, 13.405, 0.0), calendar(TimeZone.getTimeZone("UTC"), 2026, 6, 21))
        val otherPlace = table(Coordinates(52.53, 13.405, 0.0), date)
        assertNotEquals(first.calculationKey(), otherZone.calculationKey())
        assertNotEquals(first.calculationKey(), otherPlace.calculationKey())
    }

    private fun table(
        coordinates: Coordinates,
        date: GregorianCalendar,
        highLatitudesMethod: HighLatitudesMethod = HighLatitudesMethod.NightMiddle,
    ) = coordinates.calculatePrayTimes(
        calendar = date,
        calculationMethod = CalculationMethod.Tehran,
        asrMethod = AsrMethod.Standard,
        highLatitudesMethod = highLatitudesMethod,
        midnightMethod = MidnightMethod.MidSunsetToFajr,
    )

    private fun calendar(zone: TimeZone, year: Int, month: Int, day: Int) =
        GregorianCalendar(zone).apply {
            clear()
            set(year, month - 1, day, 12, 0, 0)
        }

    private fun roundedMinutes(clock: Clock) = (clock.value * 60).roundToInt()

    private companion object {
        const val HOUR_MILLIS = 3_600_000
        const val DAY_MILLIS = 86_400_000L
    }
}
