package com.mozhi.reader.core.usage

import androidx.room.withTransaction
import com.mozhi.reader.core.database.MoReadDatabase
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Always-on local ledger of model calls; keeps the latest [MAX_RECORDS] rows. */
@Singleton
class ModelUsageRepository @Inject constructor(
    private val database: MoReadDatabase,
    private val dao: ModelUsageDao
) {
    private val insertsSincePrune = AtomicInteger(0)

    val recent: Flow<List<ModelUsageRecord>> = dao.observeRecent(MAX_RECORDS)

    /** Long-lived daily rollup that survives [MAX_RECORDS] pruning. */
    val daily: Flow<List<ModelUsageDailyEntity>> = dao.observeDaily()

    fun observeByConversation(conversationId: Long): Flow<List<ModelUsageRecord>> =
        dao.observeByConversation(conversationId)

    fun observeByCorrelation(correlationId: String): Flow<List<ModelUsageRecord>> =
        if (correlationId.isBlank()) flowOf(emptyList()) else dao.observeByCorrelation(correlationId)

    fun observeByCorrelations(correlationIds: List<String>): Flow<List<ModelUsageRecord>> =
        if (correlationIds.isEmpty()) flowOf(emptyList()) else dao.observeByCorrelations(correlationIds)

    suspend fun insert(record: ModelUsageRecord) {
        val epochDay = Instant.ofEpochMilli(record.createdAt)
            .atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
        database.withTransaction {
            dao.insert(record)
            val existing = dao.getDaily(epochDay, record.providerName, record.modelName, record.kind)
            dao.upsertDaily(mergeModelUsageDaily(existing, record, epochDay))
        }
        // Prune in small batches so the hot path stays cheap.
        if (insertsSincePrune.incrementAndGet() >= PRUNE_EVERY) {
            insertsSincePrune.set(0)
            prune()
        }
    }

    suspend fun prune() {
        if (dao.count() <= MAX_RECORDS) return
        val cutoff = dao.cutoffId(MAX_RECORDS) ?: return
        dao.deleteUpTo(cutoff)
    }

    suspend fun clear() {
        database.withTransaction {
            dao.clear()
            dao.clearDaily()
        }
    }

    companion object {
        const val MAX_RECORDS = 5000
        private const val PRUNE_EVERY = 25
    }
}
