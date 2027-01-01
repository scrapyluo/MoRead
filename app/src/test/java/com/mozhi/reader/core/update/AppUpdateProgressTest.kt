package com.mozhi.reader.core.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateProgressTest {
    @Test
    fun firstProgressIsAlwaysReported() {
        assertTrue(shouldReportProgress(-1f, 0.001f, 0))
    }

    @Test
    fun smallStepsWaitForMinimumInterval() {
        assertFalse(shouldReportProgress(0.10f, 0.115f, 100))  // 前进 1.5% 但不到 250ms
        assertTrue(shouldReportProgress(0.10f, 0.115f, 250))   // 前进 1.5% 且满 250ms
        assertFalse(shouldReportProgress(0.10f, 0.105f, 600))  // 只前进 0.5% 且不到 1s
        assertTrue(shouldReportProgress(0.10f, 0.105f, 1_000)) // 满 1s 兜底
    }
}
