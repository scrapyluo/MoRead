package com.mozhi.reader.feature.settings

import com.mozhi.reader.core.diag.trace.TracePurpose
import com.mozhi.reader.core.usage.ModelUsageKind
import com.mozhi.reader.core.usage.ModelUsageRecord
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageFormatTest {
    private fun record(purpose: String? = null, kind: String = ModelUsageKind.CHAT) =
        ModelUsageRecord(
            createdAt = 1,
            callId = "c",
            roundId = "r",
            kind = kind,
            purpose = purpose,
            modelName = "m"
        )

    @Test fun plannerChatRecordShowsPurposeOnMainLine() {
        assertTrue(usageMainLineShowsPurpose(listOf(record(TracePurpose.TOOL_PLANNER.name))))
    }

    @Test fun nonPlannerChatRecordDoesNotShowPurposeOnMainLine() {
        assertFalse(usageMainLineShowsPurpose(listOf(record(TracePurpose.MAIN_ANSWER.name))))
        assertFalse(usageMainLineShowsPurpose(listOf(record(TracePurpose.SELECTION_TRANSLATE.name))))
        assertFalse(usageMainLineShowsPurpose(listOf(record(null))))
        assertFalse(usageMainLineShowsPurpose(listOf(record("UNKNOWN"))))
        assertFalse(usageMainLineShowsPurpose(emptyList()))
    }

    @Test fun firstChatRecordDecidesEvenAfterNestedRecords() {
        val records = listOf(
            record(kind = ModelUsageKind.RERANK),
            record(TracePurpose.TOOL_PLANNER.name)
        )
        assertTrue(usageMainLineShowsPurpose(records))
        assertFalse(usageMainLineShowsPurpose(listOf(record(kind = ModelUsageKind.EMBEDDING))))
    }
}
