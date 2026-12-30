package com.byagowi.persiancalendar.utils

import android.app.AlarmManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Resources
import android.net.Uri
import android.util.Log
import androidx.annotation.RawRes
import androidx.core.app.AlarmManagerCompat
import androidx.core.content.edit
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.work.WorkManager
import com.byagowi.persiancalendar.ALARMS_BASE_ID
import com.byagowi.persiancalendar.ALARM_TAG
import com.byagowi.persiancalendar.BROADCAST_ALARM
import com.byagowi.persiancalendar.KEY_EXTRA_CALCULATION_KEY
import com.byagowi.persiancalendar.KEY_EXTRA_PRAYER
import com.byagowi.persiancalendar.KEY_EXTRA_PRAYER_DAY
import com.byagowi.persiancalendar.KEY_EXTRA_PRAYER_INSTANT
import com.byagowi.persiancalendar.KEY_EXTRA_PRAYER_TIME
import com.byagowi.persiancalendar.LAST_PLAYED_ATHAN_JDN
import com.byagowi.persiancalendar.LAST_PLAYED_ATHAN_KEY
import com.byagowi.persiancalendar.LOG_TAG
import com.byagowi.persiancalendar.PREF_ATHAN_ALARM
import com.byagowi.persiancalendar.PREF_ATHAN_GAP
import com.byagowi.persiancalendar.PREF_ATHAN_URI
import com.byagowi.persiancalendar.R
import com.byagowi.persiancalendar.entities.Jdn
import com.byagowi.persiancalendar.entities.PrayTime
import com.byagowi.persiancalendar.entities.toGregorianCalendar
import com.byagowi.persiancalendar.global.coordinates
import com.byagowi.persiancalendar.service.BroadcastReceivers
import com.byagowi.persiancalendar.service.startAthanNotification
import java.util.GregorianCalendar
import kotlin.time.Duration.Companion.minutes

// https://stackoverflow.com/a/69505596
@Suppress("StringFormatTrivial")
fun Resources.getRawUri(@RawRes rawRes: Int) = "%s://%s/%s/%s".format(
    ContentResolver.SCHEME_ANDROID_RESOURCE, this.getResourcePackageName(rawRes),
    this.getResourceTypeName(rawRes), this.getResourceEntryName(rawRes),
)

fun getAthanUri(context: Context): Uri =
    (context.preferences.getString(PREF_ATHAN_URI, null)?.takeIf { it.isNotEmpty() }
        ?: context.resources.getRawUri(R.raw.special)).toUri()

/** Manual preview entry point. Scheduled delivery must use [startScheduledAthan]. */
fun startAthan(context: Context, prayTime: PrayTime, intendedTime: Long?, prayerDay: Jdn? = null) {
    if (intendedTime != null || prayerDay != null) {
        // Old alarms did not carry an occurrence identity. Never play one speculatively.
        debugLog("Alarms: rejected a legacy scheduled delivery without an occurrence key")
        return
    }
    startAthanBody(context, prayTime)
}

fun startScheduledAthan(
    context: Context,
    prayTime: PrayTime,
    intendedTime: Long?,
    prayerDay: Jdn?,
    prayerInstant: Long?,
    calculationKey: String?,
) {
    if (intendedTime == null || prayerDay == null || prayerInstant == null || calculationKey == null) {
        debugLog("Alarms: rejected an incomplete scheduled delivery")
        return
    }
    if (prayTime !in getEnabledAlarms(context)) return
    val location = coordinates ?: return
    val gap = currentAthanGapMillis(context)
    val table = location.calculatePrayTimes(prayerDay.toGregorianCalendar())
    val occurrence = table.occurrences[prayTime]
    val expectedKey = occurrence?.let { alarmCalculationKey(table, it, gap) }
    if (occurrence == null || expectedKey != calculationKey ||
        prayerInstant != occurrence.instantMillis || intendedTime != occurrence.instantMillis - gap
    ) {
        // The location, zone, method, gap, or calculation date changed. Do not play a stale alarm.
        debugLog("Alarms: rejected a stale occurrence and rescheduling")
        runCatching { scheduleAlarms(context.applicationContext) }.onFailure(logException)
        return
    }
    val delivered = context.getSharedPreferences("delivered-prayers", Context.MODE_PRIVATE)
    if (claimOccurrence(delivered, context.preferences, occurrence)) {
        startAthanBody(context, prayTime, table, occurrence)
    }
    // A one-shot alarm is consumed when it fires. Arm the next occurrence immediately instead
    // of waiting for the hourly update; duplicate deliveries still refresh the schedule.
    runCatching { scheduleAlarms(context.applicationContext) }.onFailure(logException)
}

private fun startAthanBody(
    context: Context,
    prayTime: PrayTime,
    table: PrayerTimeTable? = null,
    occurrence: PrayerOccurrence? = null,
) {
    val calculation = table ?: coordinates?.calculatePrayTimes()
    val resolvedOccurrence = occurrence ?: calculation?.occurrences?.get(prayTime)
    runCatching {
        startAthanNotification(context, prayTime, calculation, resolvedOccurrence)
    }.onFailure(logException)
}

@Synchronized
internal fun claimPrayer(
    delivered: SharedPreferences, previous: SharedPreferences, prayer: PrayTime, day: Jdn,
): Boolean {
    if (delivered.getJdnOrNull(prayer.name) == day) return false
    if (prayer.name !in delivered && previous.getString(
            LAST_PLAYED_ATHAN_KEY,
            null,
        ) == prayer.name &&
        previous.getJdnOrNull(LAST_PLAYED_ATHAN_JDN) == day
    ) return false
    delivered.edit { putJdn(prayer.name, day) }
    return true
}

@Synchronized
internal fun claimOccurrence(
    delivered: SharedPreferences,
    previous: SharedPreferences,
    occurrence: PrayerOccurrence,
): Boolean {
    val key = "occurrence:${occurrence.identity}"
    if (delivered.getBoolean(key, false)) return false
    // Honor the old single-prayer/day marker during the transition from the previous scheduler.
    if (delivered.getJdnOrNull(occurrence.prayer.name) == occurrence.calculationDay) return false
    if (occurrence.prayer.name !in delivered &&
        previous.getString(LAST_PLAYED_ATHAN_KEY, null) == occurrence.prayer.name &&
        previous.getJdnOrNull(LAST_PLAYED_ATHAN_JDN) == occurrence.calculationDay
    ) return false
    delivered.edit { putBoolean(key, true) }
    return true
}

fun getEnabledAlarms(context: Context): Set<PrayTime> {
    if (coordinates == null) return emptySet()
    return (context.preferences.getString(PREF_ATHAN_ALARM, null)?.trim() ?: return emptySet())
        .splitFilterNotEmpty(",").mapNotNull { PrayTime.fromName(it) }.toSet()
}

internal fun Double?.validAthanGap() = this?.takeIf { it in -1440.0..1440.0 }

private fun currentAthanGapMillis(context: Context): Long =
    (context.preferences.getString(PREF_ATHAN_GAP, null)?.toDoubleOrNull().validAthanGap()
        ?: .0).minutes.inWholeMilliseconds

private fun alarmCalculationKey(
    table: PrayerTimeTable,
    occurrence: PrayerOccurrence,
    gapMillis: Long,
) = "${table.calculationKey()}|${occurrence.identity}|gap=$gapMillis"

private data class PendingAlarm(
    val table: PrayerTimeTable,
    val occurrence: PrayerOccurrence,
    val triggerMillis: Long,
    val calculationKey: String,
)

@Synchronized
fun scheduleAlarms(context: Context) {
    val enabledAlarms = getEnabledAlarms(context)
    val location = coordinates
    val gapMillis = currentAthanGapMillis(context)
    val nowCalendar = prayerTimeCalendar()
    val now = nowCalendar.timeInMillis
    val candidates = mutableMapOf<PrayTime, PendingAlarm>()
    val seenOccurrences = mutableSetOf<String>()

    if (location != null) {
        // Include the previous calculation date: high-latitude Isha can belong to the next day,
        // while a wrapped Fajr/Im sak can belong to the preceding solar cycle.
        val date = prayerTimeCalendar().apply {
            timeInMillis = now
            add(GregorianCalendar.DATE, -1)
        }
        repeat(5) {
            val table = location.calculatePrayTimes(date)
            for (prayer in enabledAlarms) {
                val occurrence = table.occurrences[prayer] ?: continue
                val trigger = occurrence.instantMillis - gapMillis
                if (trigger < now) continue
                // Adjacent calculation dates can describe the same absolute occurrence.
                if (!seenOccurrences.add("${prayer.name}:${occurrence.instantMillis}")) continue
                val candidate = PendingAlarm(
                    table = table,
                    occurrence = occurrence,
                    triggerMillis = trigger,
                    calculationKey = alarmCalculationKey(table, occurrence, gapMillis),
                )
                val previous = candidates[prayer]
                if (previous == null || trigger < previous.triggerMillis) candidates[prayer] = candidate
            }
            date.add(GregorianCalendar.DATE, 1)
        }
    }

    // Remove WorkManager entries created by older versions. Real Athan delivery is AlarmManager-only.
    PrayTime.entries.forEach { prayer ->
        WorkManager.getInstance(context).cancelUniqueWork(ALARM_TAG + prayer.ordinal)
    }

    val manager = context.getSystemService<AlarmManager>()
    for (prayer in PrayTime.entries) {
        if (candidates[prayer] == null) cancelAlarm(context, manager, prayer.ordinal)
    }

    val scheduledSlots = mutableSetOf<String>()
    for ((prayer, candidate) in candidates) {
        val result = scheduleAlarm(context, manager, prayer, candidate)
        if (result?.mode != null) scheduledSlots += prayer.ordinal.toString()
        if (result == null || result.mode != ExactAlarmMode.EXACT || result.error != null) {
            Log.w(LOG_TAG, "Athan alarm is using an inexact fallback or needs retry")
            startWorker(context.applicationContext)
        }
    }

    val scheduleState = context.getSharedPreferences("scheduled-prayers", Context.MODE_PRIVATE)
    val previousSlots = scheduleState.getStringSet("slots", null)
    if ("slots" !in scheduleState || scheduledSlots != previousSlots) {
        scheduleState.edit { putStringSet("slots", scheduledSlots) }
    }
}

private fun cancelAlarm(context: Context, manager: AlarmManager?, prayerOrdinal: Int) {
    val intent = Intent(context, BroadcastReceivers::class.java).setAction(BROADCAST_ALARM)
    PendingIntentCompat.noCreate(context, prayerOrdinal, intent)?.let { manager?.cancel(it) }
}

/** Small wrapper keeps PendingIntent flags in one place and makes cancellation explicit. */
private object PendingIntentCompat {
    fun noCreate(context: Context, prayerOrdinal: Int, intent: Intent) =
        android.app.PendingIntent.getBroadcast(
            context,
            ALARMS_BASE_ID + prayerOrdinal,
            intent,
            android.app.PendingIntent.FLAG_NO_CREATE or android.app.PendingIntent.FLAG_IMMUTABLE,
        )
}

private fun scheduleAlarm(
    context: Context,
    manager: AlarmManager?,
    prayTime: PrayTime,
    candidate: PendingAlarm,
): ExactAlarmScheduleResult? {
    if (manager == null) return null
    val remainedMillis = candidate.triggerMillis - System.currentTimeMillis()
    if (remainedMillis < 0) return null
    debugLog("Alarms: ${prayTime.name} in ${remainedMillis / 60000} minutes")
    val pendingIntent = android.app.PendingIntent.getBroadcast(
        context,
        ALARMS_BASE_ID + prayTime.ordinal,
        Intent(context, BroadcastReceivers::class.java)
            .putExtra(KEY_EXTRA_PRAYER, prayTime.name)
            .putExtra(KEY_EXTRA_PRAYER_TIME, candidate.triggerMillis)
            .putExtra(KEY_EXTRA_PRAYER_DAY, candidate.occurrence.calculationDay.value)
            .putExtra(KEY_EXTRA_PRAYER_INSTANT, candidate.occurrence.instantMillis)
            .putExtra(KEY_EXTRA_CALCULATION_KEY, candidate.calculationKey)
            .setAction(BROADCAST_ALARM),
        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
    )
    val result = scheduleWithExactAlarmFallback(
        canScheduleExact = { AlarmManagerCompat.canScheduleExactAlarms(manager) },
        scheduleExact = {
            AlarmManagerCompat.setExactAndAllowWhileIdle(
                manager, AlarmManager.RTC_WAKEUP, candidate.triggerMillis, pendingIntent,
            )
        },
        scheduleInexact = {
            AlarmManagerCompat.setAndAllowWhileIdle(
                manager, AlarmManager.RTC_WAKEUP, candidate.triggerMillis, pendingIntent,
            )
        },
        onPermissionFailure = {
            Log.w(LOG_TAG, "Exact alarm access is unavailable; using an inexact fallback")
        },
        onFailure = logException,
    )
    if (result.mode == null) manager.cancel(pendingIntent)
    return result
}
