package com.byagowi.persiancalendar.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.byagowi.persiancalendar.entities.Clock
import com.byagowi.persiancalendar.entities.Jdn
import com.byagowi.persiancalendar.entities.PrayTime
import com.byagowi.persiancalendar.utils.PrayerOccurrence
import com.byagowi.persiancalendar.utils.claimOccurrence
import com.byagowi.persiancalendar.utils.claimPrayer
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class PrayerDeliveryTest {
    @Test
    fun occurrenceClaimsAreIdempotentAndIndependent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = UUID.randomUUID().toString()
        val state = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val first = occurrence(PrayTime.FAJR)
        try {
            assertEquals(true, claimOccurrence(state, state, first))
            assertEquals(false, claimOccurrence(state, state, first))
            assertEquals(true, claimOccurrence(state, state, occurrence(PrayTime.DHUHR)))
            assertEquals(
                false,
                claimOccurrence(
                    state,
                    state,
                    occurrence(PrayTime.FAJR, day = Jdn(2460001L), instant = 1_000_000L),
                ),
            )
            assertEquals(
                true,
                claimOccurrence(
                    state,
                    state,
                    occurrence(PrayTime.FAJR, day = Jdn(2460001L), instant = 2_000_000L),
                ),
            )
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    private fun occurrence(
        prayer: PrayTime,
        day: Jdn = Jdn(2460000L),
        instant: Long = 1_000_000L,
    ) = PrayerOccurrence(
        prayer = prayer,
        calculationDay = day,
        occurrenceDay = day,
        instantMillis = instant,
        clock = Clock(1.0),
        unwrappedHours = 1.0,
        calculationOffsetMillis = 0,
    )

    @Test
    fun concurrentDeliveriesClaimOneOccurrence() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = UUID.randomUUID().toString()
        val state = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val pool = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        val outcome = runCatching {
            val results = List(2) {
                pool.submit<Boolean> {
                    start.await()
                    claimPrayer(state, state, PrayTime.FAJR, Jdn(2460000L))
                }
            }
            start.countDown()
            assertEquals(1, results.count { it.get() })
        }
        pool.shutdownNow()
        context.deleteSharedPreferences(name)
        outcome.getOrThrow()
    }
}
