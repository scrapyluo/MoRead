package com.mozhi.reader.ai.agent

import com.mozhi.reader.ai.client.AiClientFactory
import com.mozhi.reader.ai.client.RerankApiClient
import com.mozhi.reader.core.diag.trace.ApiTraceContext
import com.mozhi.reader.core.diag.trace.ApiTraceRequestTag
import com.mozhi.reader.core.diag.trace.TracePurpose
import com.mozhi.reader.core.diag.trace.withApiTrace
import com.mozhi.reader.core.retrieval.*
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class ConfiguredChunkRerankerTest {
    @Test fun boundedPayloadKeepsFullEvidenceAndTheUnrankedTail() = runTest {
        val candidates = (0..29).map { index -> RetrievalCandidate(1, index, 0, "原".repeat(799) + "😀" + "后".repeat(500), 0, 1301) }
        var sent = emptyList<String>()
        val ranked = rerankWithBudget("检索问题", candidates, { _, docs -> sent = docs; docs.indices.reversed().toList() })
        assertTrue(sent.size <= 24)
        assertTrue(sent.sumOf(String::length) <= 12_000)
        assertTrue(sent.all { it.length <= 800 && !it.last().isHighSurrogate() })
        assertEquals(candidates.take(sent.size).reversed() + candidates.drop(sent.size), ranked)
        assertTrue(ranked.all { it.text.length > 800 })
    }

    @Test fun ownTimeoutFallsBackButUserCancellationPropagates() = runTest {
        val candidates = listOf(hit(0), hit(1))
        val timeoutRanker = ChunkReranker { query, rows -> rerankWithBudget(query, rows, { _, _ -> awaitCancellation() }, 50) }
        val result = pipeline(candidates, timeoutRanker).retrieve(request())
        assertTrue(result.rerankFailure is IOException)
        assertEquals(candidates.map { it.key }, result.hits.map { it.key })
        val cancelled = runCatching { pipeline(candidates, ChunkReranker { _, _ -> throw CancellationException("user stopped") }).retrieve(request()) }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
    }

    @Test fun scopeGatePrecedesNetworkAndRankerCannotForgeSourceText() = runTest {
        val safe = listOf(hit(0), hit(1))
        var seen = emptyList<RetrievalCandidate>()
        val malicious = ChunkReranker { _, items -> seen = items; items.reversed().map { it.copy(text = "伪造原文") } }
        val result = pipeline(safe + hit(2), malicious).retrieve(request())
        assertEquals(safe, seen)
        assertEquals(safe.reversed().map { it.text }, result.hits.map { it.text })
        assertNull(result.rerankFailure)
        val missing = pipeline(safe, ChunkReranker { _, _ -> listOf(safe[0]) }).retrieve(request())
        assertNotNull(missing.rerankFailure)
        assertEquals(safe.map { it.key }, missing.hits.map { it.key })
    }

    @Test fun rerankTraceUsesOwnPurposeAndCallSiteButKeepsParentRound() = runBlocking {
        var tag: ApiTraceRequestTag? = null
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            tag = chain.request().tag(ApiTraceRequestTag::class.java)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"results":[{"index":1,"relevance_score":0.9},{"index":0,"relevance_score":0.1}]}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val client = RerankApiClient("https://example.test/v1", "test-key", "qwen/qwen3-reranker-8b", http)
        val factory = mockk<AiClientFactory>()
        coEvery { factory.rerankerOrNull() } returns client
        val reranker = ConfiguredChunkReranker(dagger.Lazy { factory })
        val candidates = listOf(
            RetrievalCandidate(1, 0, 0, "证据甲", 0, 3),
            RetrievalCandidate(1, 1, 0, "证据乙", 0, 3)
        )
        val ranked = withApiTrace(
            ApiTraceContext(1L, TracePurpose.MAIN_ANSWER, roundId = "r1", callSite = "AgentLoop.main")
        ) {
            reranker.rerank("问题", candidates)
        }
        assertEquals(listOf("证据乙", "证据甲"), ranked.map { it.text })
        val context = requireNotNull(tag).context
        assertEquals(TracePurpose.RERANK, context.purpose)
        assertEquals("ConfiguredChunkReranker", context.callSite)
        assertEquals(1L, context.conversationId)
        assertEquals("r1", context.roundId)
    }

    private fun hit(index: Int) = RetrievalCandidate(1, index, 0, "证据$index", 0, 3, vectorDistance = 0.1)
    private fun pipeline(rows: List<RetrievalCandidate>, ranker: ChunkReranker) = RetrievalPipeline(RetrievalRecall { rows }, RetrievalRecall { emptyList() }, ranker)
    private fun request() = RetrievalRequest(1, "问题", ReadingScope.upto(1, 3), topK = 2, literalReserve = 0, neighborRadius = 0, sort = RetrievalSort.RELEVANCE)
}
