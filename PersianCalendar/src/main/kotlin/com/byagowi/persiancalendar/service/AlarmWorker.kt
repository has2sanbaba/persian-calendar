package com.byagowi.persiancalendar.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.byagowi.persiancalendar.KEY_EXTRA_CALCULATION_KEY
import com.byagowi.persiancalendar.KEY_EXTRA_PRAYER
import com.byagowi.persiancalendar.KEY_EXTRA_PRAYER_DAY
import com.byagowi.persiancalendar.KEY_EXTRA_PRAYER_INSTANT
import com.byagowi.persiancalendar.KEY_EXTRA_PRAYER_TIME
import com.byagowi.persiancalendar.KEY_EXTRA_TEST_ALARM
import com.byagowi.persiancalendar.entities.Jdn
import com.byagowi.persiancalendar.entities.PrayTime
import com.byagowi.persiancalendar.utils.debugLog
import com.byagowi.persiancalendar.utils.startAthan
import com.byagowi.persiancalendar.utils.startScheduledAthan

class AlarmWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val isTest = inputData.getBoolean(KEY_EXTRA_TEST_ALARM, false)
        val key = inputData.getString(KEY_EXTRA_PRAYER)
        val prayer = PrayTime.fromName(key) ?: return Result.failure()
        if (isTest) {
            startAthan(applicationContext, prayer, null)
            return Result.success()
        }

        val intendedTime = inputData.getLong(KEY_EXTRA_PRAYER_TIME, 0).takeIf { it != 0L }
        val prayerInstant = inputData.getLong(KEY_EXTRA_PRAYER_INSTANT, 0).takeIf { it != 0L }
        val calculationKey = inputData.getString(KEY_EXTRA_CALCULATION_KEY)
        debugLog("Alarms: WorkManager for $key")
        val prayerDay = inputData.getLong(KEY_EXTRA_PRAYER_DAY, 0L).takeIf { it != 0L }?.let(::Jdn)
        if (intendedTime == null || prayerDay == null || prayerInstant == null || calculationKey == null) {
            return Result.failure()
        }
        startScheduledAthan(
            applicationContext, prayer, intendedTime, prayerDay, prayerInstant, calculationKey,
        )
        return Result.success()
    }
}
