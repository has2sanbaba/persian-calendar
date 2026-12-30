package com.byagowi.persiancalendar.utils

internal enum class ExactAlarmMode { EXACT, INEXACT }

internal data class ExactAlarmScheduleResult(
    val mode: ExactAlarmMode?,
    val error: Throwable? = null,
)

internal class ExactAlarmAccessMonitor(initialAccess: Boolean) {
    private var hadAccess = initialAccess

    fun refresh(hasAccess: Boolean, reschedule: () -> Unit) {
        val accessChanged = hasAccess != hadAccess
        hadAccess = hasAccess
        if (accessChanged) reschedule()
    }
}

/**
 * Try an exact alarm first and retain an explicit inexact fallback result.
 *
 * A fallback is not reported as an exact success. Callers can warn and arrange a later retry;
 * if both operations fail, no alarm is left looking successfully scheduled.
 */
internal fun scheduleWithExactAlarmFallback(
    canScheduleExact: () -> Boolean,
    scheduleExact: () -> Unit,
    scheduleInexact: () -> Unit,
    onPermissionFailure: (SecurityException) -> Unit = {},
    onFailure: (Throwable) -> Unit = {},
): ExactAlarmScheduleResult {
    var exactFailure: Throwable? = null
    val hasExactAccess = runCatching { canScheduleExact() }.getOrElse { exception ->
        exactFailure = exception
        if (exception is SecurityException) onPermissionFailure(exception) else onFailure(exception)
        false
    }
    if (hasExactAccess) {
        try {
            scheduleExact()
            return ExactAlarmScheduleResult(ExactAlarmMode.EXACT)
        } catch (exception: Throwable) {
            exactFailure = exception
            if (exception is SecurityException) onPermissionFailure(exception) else onFailure(exception)
        }
    }

    try {
        scheduleInexact()
        return ExactAlarmScheduleResult(ExactAlarmMode.INEXACT, exactFailure)
    } catch (exception: Throwable) {
        if (exception is SecurityException) onPermissionFailure(exception) else onFailure(exception)
        return ExactAlarmScheduleResult(null, exception)
    }
}
