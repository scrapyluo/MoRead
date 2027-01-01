package com.mozhi.reader.core.diag.trace

import com.mozhi.reader.core.security.ApiKeyStore
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TracePolicyTest {
    @Test
    fun `only companion conversations are traced`() {
        assertTrue(TracePolicy.isCompanionType("COMPANION"))
        assertTrue(TracePolicy.isCompanionType("LIBRARY_COMPANION"))
        assertFalse(TracePolicy.isCompanionType("SELECTION"))
        assertFalse(TracePolicy.isCompanionType("CHAT"))
        assertFalse(TracePolicy.isCompanionType(null))
    }

    @Test
    fun `default passphrase is stored encrypted and must be long enough`() {
        val keys = mockk<ApiKeyStore>(relaxed = true)
        every { keys.get(any()) } returns "12345678"
        val store = TracePassphraseStore(keys)
        assertEquals("12345678", store.defaultPassphrase())
        store.saveDefault("abcdefgh")
        verify { keys.put(any(), "abcdefgh") }
        store.clearDefault()
        verify { keys.remove(any()) }

        every { keys.get(any()) } returns "short"
        assertNull(store.defaultPassphrase())
    }
}
