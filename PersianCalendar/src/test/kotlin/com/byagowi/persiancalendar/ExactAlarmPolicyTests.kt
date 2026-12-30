package com.byagowi.persiancalendar

import com.byagowi.persiancalendar.utils.ExactAlarmAccessMonitor
import com.byagowi.persiancalendar.utils.ExactAlarmMode
import com.byagowi.persiancalendar.utils.scheduleWithExactAlarmFallback
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExactAlarmPolicyTests {
    @Test
    fun `exact alarm is preferred`() {
        var exactCalls = 0
        var inexactCalls = 0
        val result = scheduleWithExactAlarmFallback(
            canScheduleExact = { true },
            scheduleExact = { exactCalls++ },
            scheduleInexact = { inexactCalls++ },
        )
        assertEquals(ExactAlarmMode.EXACT, result.mode)
        assertEquals(1, exactCalls)
        assertEquals(0, inexactCalls)
        assertNull(result.error)
    }

    @Test
    fun `denied exact access returns an explicit inexact result`() {
        var permissionWarnings = 0
        val result = scheduleWithExactAlarmFallback(
            canScheduleExact = { false },
            scheduleExact = { error("must not be called") },
            scheduleInexact = { },
            onPermissionFailure = { permissionWarnings++ },
        )
        assertEquals(ExactAlarmMode.INEXACT, result.mode)
        assertEquals(0, permissionWarnings)
    }

    @Test
    fun `exact permission race falls back and reports the error`() {
        val failure = SecurityException("revoked")
        var warnings = 0
        val result = scheduleWithExactAlarmFallback(
            canScheduleExact = { true },
            scheduleExact = { throw failure },
            scheduleInexact = { },
            onPermissionFailure = { warnings++ },
        )
        assertEquals(ExactAlarmMode.INEXACT, result.mode)
        assertEquals(failure, result.error)
        assertEquals(1, warnings)
    }

    @Test
    fun `failed fallback is not reported as scheduled`() {
        val result = scheduleWithExactAlarmFallback(
            canScheduleExact = { false },
            scheduleExact = { },
            scheduleInexact = { error("unavailable") },
        )
        assertNull(result.mode)
    }

    @Test
    fun `access monitor reschedules on grant and revocation`() {
        val monitor = ExactAlarmAccessMonitor(false)
        var reschedules = 0
        monitor.refresh(true) { reschedules++ }
        monitor.refresh(true) { reschedules++ }
        monitor.refresh(false) { reschedules++ }
        monitor.refresh(true) { reschedules++ }
        assertEquals(3, reschedules)
    }
}
