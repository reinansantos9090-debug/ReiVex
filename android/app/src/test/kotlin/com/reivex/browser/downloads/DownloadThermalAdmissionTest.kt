package com.reivex.browser.downloads

import android.os.Build
import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DownloadThermalAdmissionTest {
    @Test fun optInAvailabilityAndRunnableSlotAreRequiredBeforeReadingStatus() {
        assertFalse(AdvancedDownloadFlag.DEFER_THERMAL.default)
        val unexpectedRead: () -> Int? = { error("No thermal service call expected") }
        assertEquals(ThermalDownloadAdmission.ALLOW,
            thermalDownloadAdmission(false, Build.VERSION_CODES.Q, true, false, unexpectedRead))
        assertEquals(ThermalDownloadAdmission.ALLOW,
            thermalDownloadAdmission(true, Build.VERSION_CODES.P, true, false, unexpectedRead))
        assertEquals(ThermalDownloadAdmission.ALLOW,
            thermalDownloadAdmission(true, Build.VERSION_CODES.Q, false, true, unexpectedRead))
    }

    @Test fun severeThroughShutdownHoldNewStartsWithoutCancellingActiveWork() {
        val statuses = listOf(PowerManager.THERMAL_STATUS_SEVERE, PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY, PowerManager.THERMAL_STATUS_SHUTDOWN)
        for (status in statuses) {
            assertEquals(ThermalDownloadAdmission.DEFER_IDLE,
                thermalDownloadAdmission(true, Build.VERSION_CODES.Q, true, false) { status })
            assertEquals(ThermalDownloadAdmission.KEEP_ACTIVE,
                thermalDownloadAdmission(true, Build.VERSION_CODES.Q, true, true) { status })
        }
    }

    @Test fun moderateCoolAndUnrecognisedAreNotAHold() {
        for (status in listOf(null, -1, Int.MAX_VALUE, PowerManager.THERMAL_STATUS_NONE,
            PowerManager.THERMAL_STATUS_LIGHT, PowerManager.THERMAL_STATUS_MODERATE)) {
            assertEquals(ThermalDownloadAdmission.ALLOW,
                thermalDownloadAdmission(true, Build.VERSION_CODES.Q, true, false) { status })
        }
    }
}
