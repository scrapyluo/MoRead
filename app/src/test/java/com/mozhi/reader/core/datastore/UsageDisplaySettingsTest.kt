package com.mozhi.reader.core.datastore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageDisplaySettingsTest {
    @Test fun defaultsShowModelAndCostForEveryContextButNotTokens() {
        val defaults = UsageDisplaySettings()
        UsageDisplayContext.entries.forEach { context ->
            val selection = defaults.selectionFor(context)
            assertTrue(selection.model)
            assertTrue(selection.cost)
            assertFalse(selection.tokens)
        }
    }

    @Test fun encodeDecodeRoundTripKeepsPerContextSelection() {
        val custom = UsageDisplaySettings()
            .withField(UsageDisplayContext.ANSWER, UsageDisplayField.TOKENS, true)
            .withField(UsageDisplayContext.TOOL_CALL, UsageDisplayField.COST, false)
            .withField(UsageDisplayContext.PARAGRAPH, UsageDisplayField.MODEL, false)
        val decoded = UsageDisplaySettings.decode(UsageDisplaySettings.encode(custom))
        assertEquals(custom, decoded)
        assertTrue(decoded.selectionFor(UsageDisplayContext.ANSWER).tokens)
        assertFalse(decoded.selectionFor(UsageDisplayContext.TOOL_CALL).cost)
        assertFalse(decoded.selectionFor(UsageDisplayContext.PARAGRAPH).model)
        assertTrue(decoded.selectionFor(UsageDisplayContext.TOOL_CALL).model)
    }

    @Test fun legacyTokenUsageFlagMigratesToAnswerTokenDetails() {
        val migrated = UsageDisplaySettings.migrate(legacyTokenUsage = true, raw = null)
        assertTrue(migrated.selectionFor(UsageDisplayContext.ANSWER).tokens)
        assertTrue(migrated.selectionFor(UsageDisplayContext.ANSWER).model)
        assertTrue(migrated.selectionFor(UsageDisplayContext.ANSWER).cost)
        assertFalse(migrated.selectionFor(UsageDisplayContext.TOOL_CALL).tokens)

        val off = UsageDisplaySettings.migrate(legacyTokenUsage = false, raw = null)
        assertFalse(off.selectionFor(UsageDisplayContext.ANSWER).tokens)

        // An explicit saved setting always wins over the legacy flag.
        val explicit = UsageDisplaySettings(answer = UsageFieldSelection(tokens = false))
        val fromRaw = UsageDisplaySettings.migrate(
            legacyTokenUsage = true,
            raw = UsageDisplaySettings.encode(explicit)
        )
        assertFalse(fromRaw.selectionFor(UsageDisplayContext.ANSWER).tokens)
    }

    @Test fun malformedRawFallsBackToDefaults() {
        assertEquals(UsageDisplaySettings(), UsageDisplaySettings.decode("{not json"))
        assertEquals(UsageDisplaySettings(), UsageDisplaySettings.decode(""))
    }
}
