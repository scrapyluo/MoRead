package com.mozhi.reader.ai.prompt

import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.PreferencesSerializer
import com.mozhi.reader.core.datastore.SystemPromptStore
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SystemPromptResolverTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun store(scope: CoroutineScope) = SystemPromptStore(
        PreferenceDataStoreFactory.create(
            storage = OkioStorage(
                fileSystem = FileSystem.SYSTEM,
                serializer = PreferencesSerializer,
                producePath = { File(temporary.root, "resolver.preferences_pb").absolutePath.toPath() }
            ),
            scope = scope
        )
    )

    @Test fun overrideAppliesAndInvalidOverrideFallsBack() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = store(scope)
            val resolver = SystemPromptResolver(store)
            val default = SystemPromptCatalog.defaultTemplate("selection.system")
            val defaultRevision = resolver.revision("selection.system")

            store.save("selection.system", "自定义：{{bookTitle}}")
            val snapshot = resolver.snapshot(listOf("selection.system"))
            assertEquals("自定义：长安", snapshot.render("selection.system", mapOf("bookTitle" to "长安")))
            assertNotEquals(defaultRevision, resolver.revision("selection.system"))

            store.save("selection.system", "自定义 {{unknownVariable}}")
            val fallback = resolver.snapshot(listOf("selection.system"))
            assertEquals(default, fallback.template("selection.system"))
            assertEquals(defaultRevision, resolver.revision("selection.system"))

            store.reset("selection.system")
            assertTrue(store.current().isEmpty())
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test fun defaultSnapshotDoesNotNeedDataStore() {
        val rendered = PromptTemplates.DEFAULT.render(
            "selection.system",
            mapOf("bookTitle" to "长安", "chapterTitle" to "午正")
        )
        assertTrue(rendered.contains("《长安》"))
        assertTrue(rendered.contains("「午正」"))
    }
}
