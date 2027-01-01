package com.mozhi.reader.feature.settings

import com.mozhi.reader.core.database.entity.MessageEntity
import com.mozhi.reader.core.usage.ModelUsageKind
import com.mozhi.reader.core.usage.ModelUsageRecord
import com.mozhi.reader.core.usage.RelatedRoundIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageGroupsTest {
    private fun record(roundId: String, kind: String = ModelUsageKind.CHAT, model: String = "m") =
        ModelUsageRecord(createdAt = 1, callId = roundId, roundId = roundId, kind = kind, modelName = model)

    private fun message(related: List<String>?) = MessageEntity(
        conversationId = 1,
        role = "assistant",
        content = "",
        createdAt = 1,
        clientRoundId = "primary",
        relatedRoundIdsJson = related?.let(RelatedRoundIds::encode)
    )

    @Test fun relatedGroupsFollowStoredOrderAndKeepOnlyChatRecords() {
        val usage = mapOf(
            "primary" to listOf(record("primary")),
            "r2" to listOf(record("r2", model = "planner")),
            "r3" to listOf(record("r3", kind = ModelUsageKind.EMBEDDING)),
            "r4" to listOf(record("r4", model = "planner-2"))
        )
        val groups = usageGroupsForMessage(message(listOf("r2", "r3", "missing", "r4")), usage)
        assertEquals(2, groups.size)
        assertEquals(listOf("r2"), groups[0].map { it.roundId })
        assertEquals(listOf("r4"), groups[1].map { it.roundId })
    }

    @Test fun noRelatedRoundIdsYieldsNoGroups() {
        val usage = mapOf("primary" to listOf(record("primary")))
        assertTrue(usageGroupsForMessage(message(null), usage).isEmpty())
        assertTrue(usageGroupsForMessage(message(emptyList()), usage).isEmpty())
    }
}
