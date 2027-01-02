package com.mozhi.reader.core.update

import com.mozhi.reader.feature.settings.formatHistoryDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppUpdateHistoryTest {
    @Test
    fun parsesFeedNewestFirstAndKeepsEntriesWithoutApk() {
        val json = """
            [
              {"tag_name":"v1.6.0-qa.9","name":"QA 1.6.0-qa.9","body":"## 更新说明\n- 旧版","draft":false,"published_at":"2027-01-01T00:00:00Z","assets":[]},
              {"tag_name":"v1.6.0-qa.10","name":"QA 1.6.0-qa.10","body":"## 更新说明\n- 新版\n\n## 使用说明\n1. 点这里","draft":false,"published_at":"2027-01-02T08:30:21Z","assets":[{"name":"MoRead-QA-1.6.0-qa.10.apk","browser_download_url":"https://example.com/a.apk","size":1}]},
              {"tag_name":"v1.6.0-qa.11","name":"草稿","body":"draft","draft":true,"published_at":"2027-01-03T00:00:00Z","assets":[]},
              {"tag_name":"","name":"无 tag","body":"x","draft":false,"assets":[]}
            ]
        """.trimIndent()

        val entries = parseReleaseHistory(json)

        assertEquals(listOf("v1.6.0-qa.10", "v1.6.0-qa.9"), entries.map { it.tag })
        assertEquals("QA 1.6.0-qa.10", entries[0].title)
        assertEquals("## 更新说明\n- 新版\n\n## 使用说明\n1. 点这里", entries[0].notes)
        assertEquals("2027-01-02T08:30:21Z", entries[0].publishedAt)
        assertEquals("## 更新说明\n- 旧版", entries[1].notes)
    }

    @Test
    fun updateFeedCandidatesKeepPrimaryThenFallbackWithoutDuplicates() {
        assertEquals(
            listOf("https://gitee.example/releases.json", "https://api.github.com/releases"),
            updateFeedUrls(
                "https://gitee.example/releases.json",
                " https://api.github.com/releases, ,https://gitee.example/releases.json"
            )
        )
        assertEquals(listOf("https://api.github.com/releases"), updateFeedUrls("https://api.github.com/releases", ""))
    }

    @Test
    fun formatsIsoDateOnlyWhenValid() {
        assertEquals("2027-01-02", formatHistoryDate("2027-01-02T08:30:21Z"))
        assertNull(formatHistoryDate(""))
        assertNull(formatHistoryDate("unknown"))
    }
}
