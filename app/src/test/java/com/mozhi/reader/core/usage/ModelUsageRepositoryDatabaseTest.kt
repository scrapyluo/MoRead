package com.mozhi.reader.core.usage

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mozhi.reader.core.database.MoReadDatabase
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ModelUsageRepositoryDatabaseTest {
    private val date = LocalDate.of(2026, 9, 13)
    private val createdAt = date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun record(
        model: String = "m",
        kind: String = ModelUsageKind.CHAT,
        input: Long? = null,
        output: Long? = null,
        usageMissing: Boolean = false
    ) = ModelUsageRecord(
        createdAt = createdAt, callId = "c-$model-$kind-$input-$output",
        providerName = "P", modelName = model, kind = kind,
        inputTokens = input, outputTokens = output, usageMissing = usageMissing
    )

    @Test fun insertRollsUpDailyAndClearRemovesBoth() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MoReadDatabase::class.java).build()
        try {
            val repository = ModelUsageRepository(db, db.modelUsageDao())
            repository.insert(record(input = 100, output = 20))
            repository.insert(record(input = 50, output = 10))
            repository.insert(record(kind = ModelUsageKind.EMBEDDING, input = 30, usageMissing = true))
            repository.insert(record(model = "other", input = 5))

            val daily = repository.daily.first()
            assertEquals(3, daily.size)
            val chat = daily.single { it.modelName == "m" && it.kind == ModelUsageKind.CHAT }
            assertEquals(date.toEpochDay(), chat.epochDay)
            assertEquals(2, chat.calls)
            assertEquals(150L, chat.inputTokens)
            assertEquals(30L, chat.outputTokens)
            assertEquals(0, chat.usageMissingCalls)
            val embedding = daily.single { it.modelName == "m" && it.kind == ModelUsageKind.EMBEDDING }
            assertEquals(1, embedding.calls)
            assertEquals(1, embedding.usageMissingCalls)
            assertEquals(30L, embedding.inputTokens)
            assertEquals(4, repository.recent.first().size)

            repository.clear()
            assertTrue(repository.recent.first().isEmpty())
            assertTrue(repository.daily.first().isEmpty())
        } finally { db.close() }
    }
}
