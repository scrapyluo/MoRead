package com.mozhi.reader.core.favorites

import com.mozhi.reader.core.cloud.BookKeys
import com.mozhi.reader.core.cloud.CloudRepoSettings
import com.mozhi.reader.core.database.entity.MessageEntity
import com.mozhi.reader.core.library.MessageAttachment
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteCodecTest {
    @Test
    fun bookKeyIsStableAcrossWhitespaceAndCase() {
        val a = BookKeys.forTitle("  The   Hobbit ")
        val b = BookKeys.forTitle("the hobbit")
        assertEquals(a, b)
        assertTrue(a.endsWith("-" + BookKeys.sha256Hex("the hobbit").take(8)))
    }

    @Test
    fun cloudRepoPathsReserveSiblingBooksDirectory() {
        val settings = CloudRepoSettings(owner = "o", repo = "r", rootDir = "moread")
        assertEquals("moread/favorites/books/key-123/fav", settings.favoriteDir("key-123", "fav"))
        assertEquals("moread/favorites/library/fav", settings.favoriteDir(null, "fav"))
        assertEquals("moread/books", settings.booksRoot)
    }

    @Test
    fun rewritesAndRestoresAssetTokens() {
        val root = Files.createTempDirectory("favorite-test").toFile()
        val asset = File(root, "favorites/fav/assets/abc.jpg")
        asset.parentFile?.mkdirs()
        asset.writeBytes(byteArrayOf(1, 2, 3))
        val snapshot = FavoriteSnapshot(
            conversation = FavoriteConversation(
                title = "t",
                type = "COMPANION",
                createdAt = 1,
                updatedAt = 2
            ),
            messages = listOf(
                FavoriteMessage(
                    role = "user",
                    content = "看图 asset:abc",
                    createdAt = 1,
                    attachments = listOf(
                        FavoriteAttachment(
                            type = MessageAttachment.TYPE_IMAGE,
                            asset = "asset:abc",
                            mime = "image/jpeg"
                        )
                    )
                ),
                FavoriteMessage(
                    role = "assistant",
                    content = "回答",
                    createdAt = 2,
                    toolCallsJson = "{\"path\":\"asset:abc\"}"
                )
            ),
            assets = listOf(
                FavoriteAsset(
                    id = "abc",
                    file = "assets/abc.jpg",
                    mime = "image/jpeg",
                    sha256 = "x",
                    size = 3
                )
            )
        )
        val messages = FavoriteCodec.toMessageEntities(snapshot, mapOf("abc" to asset), root)
        assertEquals(2, messages.size)
        assertEquals("看图 ${asset.absolutePath}", messages[0].content)
        val attachment = MessageAttachment.decode(messages[0].attachmentsJson).single()
        assertEquals(asset.toRelativeString(root), attachment.path)
        assertEquals("{\"path\":\"${asset.absolutePath}\"}", messages[1].toolCallsJson)
    }

    @Test
    fun missingAssetIsReplacedInTextButJsonStaysValid() {
        val snapshot = FavoriteSnapshot(
            conversation = FavoriteConversation("t", "COMPANION", createdAt = 1, updatedAt = 1),
            messages = listOf(
                FavoriteMessage(
                    role = "assistant",
                    content = "看 asset:nope",
                    createdAt = 1,
                    uiStateJson = "{\"x\":\"asset:nope\"}"
                )
            )
        )
        val messages = FavoriteCodec.toMessageEntities(snapshot, emptyMap(), File("/tmp"))
        assertEquals("看 （资源缺失）", messages.single().content)
        assertEquals("{\"x\":\"\"}", messages.single().uiStateJson)
    }

    @Test
    fun decodesOfficialMarkdownScriptOutput() {
        val json = Json { ignoreUnknownKeys = true }
        val meta = json.decodeFromString(
            FavoriteMeta.serializer(),
            """{"schema":1,"favoriteId":"md-abc","title":"t","conversationType":"LIBRARY_COMPANION","book":null,"personaName":"p","createdAt":1,"updatedAt":2,"sourceUpdatedAt":2,"messageCount":1,"assetCount":0,"source":"official-markdown","complete":false,"missing":["tool-cards"]}"""
        )
        assertEquals("md-abc", meta.favoriteId)
        assertEquals("official-markdown", meta.source)
        val snapshot = json.decodeFromString(
            FavoriteSnapshot.serializer(),
            """{"schema":1,"conversation":{"title":"t","type":"LIBRARY_COMPANION","book":null,"persona":{"name":"p","avatarAsset":null},"bookScopes":[],"createdAt":1,"updatedAt":2},"messages":[{"role":"user","content":"hi","createdAt":1,"attachments":[]}],"assets":[],"missingAssets":[]}"""
        )
        assertEquals("hi", snapshot.messages.single().content)
    }

    @Test
    fun findsLocalFilePathsInText() {
        val paths = FavoriteCodec.findLocalPaths(
            "前缀 /data/app/files/a.jpg\" 后面 /data/app/files/b.png)",
            listOf("/data/app/files")
        )
        assertEquals(listOf("/data/app/files/a.jpg", "/data/app/files/b.png"), paths)
    }
}
