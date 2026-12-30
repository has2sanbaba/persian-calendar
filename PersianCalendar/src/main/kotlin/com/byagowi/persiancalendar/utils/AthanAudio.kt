package com.byagowi.persiancalendar.utils

import android.content.Context
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.core.net.toUri
import com.byagowi.persiancalendar.LOG_TAG
import com.byagowi.persiancalendar.R

/** Resolve a readable sound without exposing the selected URI in diagnostic logs. */
fun getPlayableAthanUri(context: Context): Uri {
    val selected = getAthanUri(context)
    if (isReadableAudio(context, selected)) return selected
    Log.w(LOG_TAG, "Selected Athan audio is unavailable; trying the bundled default")
    val bundled = context.resources.getRawUri(R.raw.special).toUri()
    if (isReadableAudio(context, bundled)) return bundled
    Log.w(LOG_TAG, "Bundled Athan audio is unavailable; using the system alarm sound")
    return Settings.System.DEFAULT_ALARM_URI
}

private fun isReadableAudio(context: Context, uri: Uri): Boolean = runCatching {
    context.contentResolver.openInputStream(uri)?.use { input -> input.read() >= 0 } == true
}.getOrDefault(false)
