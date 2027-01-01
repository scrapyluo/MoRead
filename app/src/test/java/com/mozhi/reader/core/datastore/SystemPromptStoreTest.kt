package com.mozhi.reader.core.datastore

import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.PreferencesSerializer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SystemPromptStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun dataStore(name: String, scope: CoroutineScope) = PreferenceDataStoreFactory.create(
        storage = OkioStorage(
            fileSystem = FileSystem.SYSTEM,
            serializer = PreferencesSerializer,
            producePath = { File(temporary.root, name).absolutePath.toPath() }
        ),
        scope = scope
    )

    @Test fun savesResetsAndPersistsAcrossRecreation() = runTest {
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val first = SystemPromptStore(dataStore("prompts.preferences_pb", firstScope))
        try {
            assertTrue(first.current().isEmpty())
            first.save("selection.system", "自定义 {{bookTitle}}")
            assertEquals(mapOf("selection.system" to "自定义 {{bookTitle}}"), first.current())
        } finally {
            firstScope.coroutineContext.job.cancelAndJoin()
        }

        val secondScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val second = SystemPromptStore(dataStore("prompts.preferences_pb", secondScope))
            assertEquals("自定义 {{bookTitle}}", second.current()["selection.system"])

            second.save("selection.system", "默认", defaultTemplate = "默认")
            assertTrue(second.current().isEmpty())

            second.save("a", "A")
            second.save("b", "B")
            second.reset("a")
            assertEquals(mapOf("b" to "B"), second.current())
            second.resetAll()
            assertTrue(second.current().isEmpty())
        } finally {
            secondScope.coroutineContext.job.cancelAndJoin()
        }
    }
}
