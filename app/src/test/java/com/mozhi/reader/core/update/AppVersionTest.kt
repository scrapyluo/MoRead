package com.mozhi.reader.core.update

import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionTest {
    @Test
    fun comparesReleaseAndPrereleaseVersions() {
        assertTrue(compareVersionNames("v0.10.0-beta5", "0.10.0-beta4") > 0)
        assertTrue(compareVersionNames("0.10.0", "0.10.0-beta9") > 0)
        assertTrue(compareVersionNames("0.11.0-alpha1", "0.10.9") > 0)
        assertTrue(compareVersionNames("1.0.0-rc.2", "1.0.0-rc.10") < 0)
    }

    @Test
    fun comparesQaBuildVersions() {
        assertTrue(compareVersionNames("v1.6.0-qa.2", "1.6.0-qa.1") > 0)
        assertTrue(compareVersionNames("v1.6.0-qa.10", "1.6.0-qa.9") > 0)
        assertTrue(compareVersionNames("v1.6.0-qa.1", "1.6.0-qa.1") == 0)
        // 旧的无后缀 QA 包（1.6.0）不会把首个 -qa.1 当成新版本：首个 QA Release 需手动安装一次。
        assertTrue(compareVersionNames("v1.6.0-qa.1", "1.6.0") < 0)
        // 基础版本升级后，即使 QA 序号回退也视为更新。
        assertTrue(compareVersionNames("v1.6.1-qa.1", "1.6.0-qa.9") > 0)
    }
}
