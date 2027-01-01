package com.mozhi.reader.core.usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RelatedRoundIdsTest {
    @Test fun encodeDecodePreservesOrderAndDeduplicates() {
        val encoded = RelatedRoundIds.encode(listOf("r2", " r1 ", "r2", "", "  "))!!
        assertEquals("""["r2","r1"]""", encoded)
        assertEquals(listOf("r2", "r1"), RelatedRoundIds.decode(encoded))
    }

    @Test fun nullBlankAndGarbageDecodeToEmpty() {
        assertEquals(emptyList<String>(), RelatedRoundIds.decode(null))
        assertEquals(emptyList<String>(), RelatedRoundIds.decode(""))
        assertEquals(emptyList<String>(), RelatedRoundIds.decode("   "))
        assertEquals(emptyList<String>(), RelatedRoundIds.decode("{not json"))
        assertEquals(emptyList<String>(), RelatedRoundIds.decode("""["", "  "]"""))
    }

    @Test fun appendKeepsExistingAndAddsNew() {
        val first = RelatedRoundIds.append(null, "r1")!!
        assertEquals(listOf("r1"), RelatedRoundIds.decode(first))
        val second = RelatedRoundIds.append(first, "r2")!!
        assertEquals(listOf("r1", "r2"), RelatedRoundIds.decode(second))
        assertEquals(second, RelatedRoundIds.append(second, "r1"))
    }

    @Test fun encodeEmptyReturnsNull() {
        assertNull(RelatedRoundIds.encode(emptyList()))
        assertNull(RelatedRoundIds.encode(listOf(" ", "")))
    }
}
