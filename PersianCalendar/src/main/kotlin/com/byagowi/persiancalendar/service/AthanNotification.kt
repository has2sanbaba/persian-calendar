package com.byagowi.persiancalendar.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.core.content.getSystemService
import com.byagowi.persiancalendar.ATHAN_NOTIFICATION_BASE_ID
import com.byagowi.persiancalendar.DEFAULT_ATHAN_CHANNEL_ID
import com.byagowi.persiancalendar.PREF_ATHAN_CHANNEL_ID
import com.byagowi.persiancalendar.PREF_ATHAN_GAP
import com.byagowi.persiancalendar.R
import com.byagowi.persiancalendar.entities.PrayTime
import com.byagowi.persiancalendar.entities.PrayTime.Companion.get
import com.byagowi.persiancalendar.global.athanVibration
import com.byagowi.persiancalendar.global.calculationMethod
import com.byagowi.persiancalendar.global.cityName
import com.byagowi.persiancalendar.global.numeral
import com.byagowi.persiancalendar.global.spacedComma
import com.byagowi.persiancalendar.ui.icons.material.filled.brightness4Icon
import com.byagowi.persiancalendar.ui.icons.material.filled.brightness7Icon
import com.byagowi.persiancalendar.utils.PrayerOccurrence
import com.byagowi.persiancalendar.utils.PrayerTimeTable
import com.byagowi.persiancalendar.utils.applyAppLanguage
import com.byagowi.persiancalendar.utils.debugLog
import com.byagowi.persiancalendar.utils.getPlayableAthanUri
import com.byagowi.persiancalendar.utils.logException
import com.byagowi.persiancalendar.utils.preferences
import com.byagowi.persiancalendar.utils.setDirection
import com.byagowi.persiancalendar.utils.stringResId
import com.byagowi.persiancalendar.utils.validAthanGap
import kotlin.math.abs
import kotlin.math.roundToInt

fun startAthanNotification(
    context: Context,
    prayTime: PrayTime,
    prayTimes: PrayerTimeTable? = null,
    occurrence: PrayerOccurrence? = null,
) {
    debugLog("Alarms: startAthanNotification for $prayTime")
    applyAppLanguage(context)

    val notificationId = ATHAN_NOTIFICATION_BASE_ID + prayTime.ordinal
    val notificationChannelId = currentChannelId(context).toString()
    val notificationManager = context.getSystemService<NotificationManager>() ?: return
    val soundUri = getPlayableAthanUri(context)
    runCatching {
        // Ensure a custom reminder sound can be read by the system notification service.
        context.grantUriPermission(
            "com.android.systemui", soundUri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
    }.onFailure(logException)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        ensureAthanChannel(context, notificationManager, notificationChannelId, soundUri)
    }

    val prayTimeName = context.getString(prayTime.stringResId).let {
        val athanGap =
            (context.preferences.getString(PREF_ATHAN_GAP, null)?.toDoubleOrNull().validAthanGap()
                ?: .0).roundToInt()
        if (athanGap <= 0) return@let context.getString(
            com.byagowi.persiancalendar.shared.R.string.prayer_athan, it,
        )
        val minutes = context.resources.getQuantityString(
            com.byagowi.persiancalendar.shared.R.plurals.minutes,
            abs(athanGap),
            numeral.format(abs(athanGap)),
        )
        context.getString(
            com.byagowi.persiancalendar.shared.R.string.before_prayer_athan, minutes, it,
        )
    }
    val title = if (cityName == null) prayTimeName
    else "$prayTimeName$spacedComma${
        context.getString(
            com.byagowi.persiancalendar.shared.R.string.in_city_time,
            cityName,
        )
    }"

    // Use the same calculation snapshot that authorized this occurrence. Never recalculate a
    // different day/location while constructing the notification.
    val isJafari = prayTimes?.calculationMethod?.isJafari ?: calculationMethod.isJafari
    val subtitle = prayTimes?.let { table ->
        prayTime.upcomingTimes(isJafari).joinToString(" - ") {
            "${context.getString(it.stringResId)}: ${table[it].toFormattedString()}"
        }
    }.orEmpty()

    val notificationBuilder = NotificationCompat.Builder(context, notificationChannelId)
    notificationBuilder.setAutoCancel(true)
        .setWhen(occurrence?.instantMillis ?: System.currentTimeMillis())
        .setSmallIcon(
            when (prayTime.imageVector) {
                brightness7Icon -> com.byagowi.persiancalendar.shared.R.drawable.brightness7
                brightness4Icon -> com.byagowi.persiancalendar.shared.R.drawable.brightness4
                else -> com.byagowi.persiancalendar.shared.R.drawable.brightness4
            },
        )
        .setContentTitle(title).setContentText(subtitle)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

    notificationBuilder.priority = NotificationCompat.PRIORITY_MAX
    notificationBuilder.setSound(soundUri, AudioManager.STREAM_ALARM)
    notificationBuilder.setCategory(NotificationCompat.CATEGORY_ALARM)

    val cv = RemoteViews(context.packageName, R.layout.custom_notification)
    cv.setDirection(R.id.custom_notification_root, context.resources)
    cv.setTextViewText(R.id.title, title)
    if (subtitle.isEmpty()) {
        cv.setViewVisibility(R.id.body, View.GONE)
    } else {
        cv.setTextViewText(R.id.body, subtitle)
    }

    notificationBuilder.setCustomContentView(cv)
        .setStyle(NotificationCompat.DecoratedCustomViewStyle())
    notificationManager.notify(notificationId, notificationBuilder.build())
}

private fun ensureAthanChannel(
    context: Context,
    manager: NotificationManager,
    channelId: String,
    soundUri: android.net.Uri,
) {
    val previous = manager.getNotificationChannel(channelId)
        ?: manager.getNotificationChannel((channelId.toInt() - 1).toString())
    if (previous != null && previous.id == channelId &&
        previous.audioAttributes?.usage == AudioAttributes.USAGE_ALARM
    ) {
        // Android channel values are user-controlled after creation. Do not delete or reset them.
        return
    }
    val channel = NotificationChannel(
        channelId,
        context.getString(com.byagowi.persiancalendar.shared.R.string.athan),
        NotificationManager.IMPORTANCE_HIGH,
    ).also {
        it.description = context.getString(com.byagowi.persiancalendar.shared.R.string.athan)
        if (previous != null) {
            it.importance = previous.importance
            it.description = previous.description
            it.enableVibration(previous.canVibrate())
            it.vibrationPattern = previous.vibrationPattern
            it.enableLights(previous.canShowLights())
            it.lightColor = previous.lightColor
        } else {
            it.enableLights(true)
            it.lightColor = Color.GREEN
            if (athanVibration) it.vibrationPattern = LongArray(2) { 500 }
            it.enableVibration(athanVibration)
        }
        // Athan must not request a DND bypass on the user's behalf.
        it.setBypassDnd(false)
        it.setSound(soundUri, athanAudioAttributes())
    }
    manager.createNotificationChannel(channel)
}

private fun athanAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
    .setUsage(AudioAttributes.USAGE_ALARM)
    .setLegacyStreamType(AudioManager.STREAM_ALARM)
    .build()

fun invalidateAthanChannel(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val current = context.preferences.getInt(PREF_ATHAN_CHANNEL_ID, DEFAULT_ATHAN_CHANNEL_ID)
    // Keep the old channel: deleting it discards the user's channel settings and notifications.
    context.preferences.edit { putInt(PREF_ATHAN_CHANNEL_ID, current + 1) }
}

internal fun currentChannelId(context: Context): Int {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return DEFAULT_ATHAN_CHANNEL_ID
    val preferences = context.preferences
    var current = preferences.getInt(PREF_ATHAN_CHANNEL_ID, DEFAULT_ATHAN_CHANNEL_ID)
    val manager = context.getSystemService<NotificationManager>()
    val existing = manager?.getNotificationChannel(current.toString())
    if (existing != null && existing.audioAttributes?.usage != AudioAttributes.USAGE_ALARM) {
        // Migrate legacy notification-stream channels without deleting the old channel.
        current += 1
        preferences.edit { putInt(PREF_ATHAN_CHANNEL_ID, current) }
    }
    return current
}
