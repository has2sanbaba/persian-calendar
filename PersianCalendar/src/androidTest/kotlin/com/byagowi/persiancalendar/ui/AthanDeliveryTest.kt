package com.byagowi.persiancalendar.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.byagowi.persiancalendar.DEFAULT_ATHAN_CHANNEL_ID
import com.byagowi.persiancalendar.PREF_ATHAN_CHANNEL_ID
import com.byagowi.persiancalendar.PREF_ATHAN_URI
import com.byagowi.persiancalendar.service.currentChannelId
import com.byagowi.persiancalendar.service.invalidateAthanChannel
import com.byagowi.persiancalendar.utils.getPlayableAthanUri
import com.byagowi.persiancalendar.utils.preferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AthanDeliveryTest {
    @Test
    fun missingCustomAudioUsesAReadableFallback() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.preferences
        val previous = preferences.getString(PREF_ATHAN_URI, null)
        val missing = Uri.parse("content://persian-calendar.test/missing/athan")
        preferences.edit { putString(PREF_ATHAN_URI, missing.toString()) }
        try {
            val resolved = getPlayableAthanUri(context)
            assertNotEquals(missing, resolved)
            assertTrue(
                resolved.toString().contains("/raw/special") ||
                    resolved == Settings.System.DEFAULT_ALARM_URI,
            )
        } finally {
            preferences.edit {
                if (previous == null) remove(PREF_ATHAN_URI) else putString(PREF_ATHAN_URI, previous)
            }
        }
    }

    @Test
    fun channelMigrationDoesNotDeleteUserChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.preferences
        val manager = context.getSystemService(NotificationManager::class.java)
        val oldId = 3990
        val previous = preferences.getInt(PREF_ATHAN_CHANNEL_ID, DEFAULT_ATHAN_CHANNEL_ID)
        val channel = NotificationChannel(
            oldId.toString(),
            "Test Athan",
            NotificationManager.IMPORTANCE_HIGH,
        ).also {
            it.setSound(
                Settings.System.DEFAULT_NOTIFICATION_URI,
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build(),
            )
        }
        manager.createNotificationChannel(channel)
        preferences.edit { putInt(PREF_ATHAN_CHANNEL_ID, oldId) }
        try {
            assertEquals(oldId + 1, currentChannelId(context))
            assertNotNull(manager.getNotificationChannel(oldId.toString()))
            invalidateAthanChannel(context)
            assertEquals(oldId + 2, preferences.getInt(PREF_ATHAN_CHANNEL_ID, oldId))
            assertNotNull(manager.getNotificationChannel(oldId.toString()))
        } finally {
            manager.deleteNotificationChannel(oldId.toString())
            manager.deleteNotificationChannel((oldId + 1).toString())
            manager.deleteNotificationChannel((oldId + 2).toString())
            preferences.edit { putInt(PREF_ATHAN_CHANNEL_ID, previous) }
        }
    }
}
