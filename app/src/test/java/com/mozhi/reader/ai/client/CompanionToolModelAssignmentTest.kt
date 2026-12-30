package com.mozhi.reader.ai.client

import com.mozhi.reader.ai.provider.AiProviderRepository
import com.mozhi.reader.core.database.dao.AiProviderDao
import com.mozhi.reader.core.database.entity.AiModelEntity
import com.mozhi.reader.core.database.entity.AiModelType
import com.mozhi.reader.core.database.entity.AiProviderEntity
import com.mozhi.reader.core.database.entity.AiProviderType
import com.mozhi.reader.core.database.entity.ModelAssignmentEntity
import com.mozhi.reader.core.database.entity.ModelRole
import com.mozhi.reader.core.datastore.GlobalPromptPresetStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionToolModelAssignmentTest {
    private val dao = mockk<AiProviderDao>()
    private val repository = mockk<AiProviderRepository>()
    private val globalPresets = mockk<GlobalPromptPresetStore>()
    private val factory = AiClientFactory(dao, repository, mockk(), mockk(), mockk(), OkHttpClient(), globalPresets)
    private val provider = AiProviderEntity(1, "Test", "https://example.invalid", "test-key", AiProviderType.CHAT, createdAt = 0)

    init {
        coEvery { dao.getProvider(1) } returns provider
        every { repository.apiKeyFor(provider) } returns "test-only-key"
        coEvery { dao.getModel(7) } returns AiModelEntity(7, 1, "cheap-model", createdAt = 0)
        coEvery { dao.getModel(8) } returns AiModelEntity(8, 1, "tool-model", createdAt = 0)
        coEvery { dao.getModel(9) } returns AiModelEntity(9, 1, "embedding-model", type = AiModelType.EMBEDDING, createdAt = 0)
    }

    @Test
    fun unassignedCompanionToolsDoesNotFallBackToCheapOrChat() = runTest {
        coEvery { dao.getAssignment(any()) } returns null
        coEvery { dao.getAssignment(ModelRole.CHEAP) } returns ModelAssignmentEntity(ModelRole.CHEAP, 7)
        coEvery { dao.getAssignment(ModelRole.CHAT) } returns ModelAssignmentEntity(ModelRole.CHAT, 7)

        val error = runCatching { factory.forRole(ModelRole.COMPANION_TOOLS) }.exceptionOrNull()
        assertTrue(error is AiClientException.NotConfigured)
        coVerify(exactly = 0) { globalPresets.current() }
    }

    @Test
    fun explicitCompanionToolsAssignmentResolvesWithoutChatPresets() = runTest {
        coEvery { dao.getAssignment(ModelRole.COMPANION_TOOLS) } returns ModelAssignmentEntity(ModelRole.COMPANION_TOOLS, 8)

        assertEquals("tool-model", factory.forRole(ModelRole.COMPANION_TOOLS).modelName)
        coVerify(exactly = 0) { globalPresets.current() }
        coVerify(exactly = 0) { dao.getAssignment(ModelRole.CHEAP) }
        coVerify(exactly = 0) { dao.getAssignment(ModelRole.CHAT) }
    }

    @Test
    fun companionToolsRejectsNonChatModelAssignment() = runTest {
        coEvery { dao.getAssignment(ModelRole.COMPANION_TOOLS) } returns ModelAssignmentEntity(ModelRole.COMPANION_TOOLS, 9)

        val error = runCatching { factory.forRole(ModelRole.COMPANION_TOOLS) }.exceptionOrNull()
        assertTrue(error is AiClientException.NotConfigured)
    }
}
