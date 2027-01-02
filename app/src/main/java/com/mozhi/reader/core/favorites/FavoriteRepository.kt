package com.mozhi.reader.core.favorites

import android.content.Context
import com.mozhi.reader.core.cloud.CloudRepoSettings
import com.mozhi.reader.core.cloud.CloudRepoSettingsStore
import com.mozhi.reader.core.cloud.GitHubRepoClient
import com.mozhi.reader.core.cloud.RemoteEntry
import com.mozhi.reader.core.database.dao.FavoriteDao
import com.mozhi.reader.core.database.entity.FavoriteConversationEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

sealed interface FavoriteEvent {
    data class Message(val text: String) : FavoriteEvent
}

data class LoadedFavorite(
    val snapshot: FavoriteSnapshot,
    val assetFiles: Map<String, File>,
    val meta: FavoriteMeta?
)

/**
 * 收藏对话仓库：本地索引/缓存 + 远程 Contents API 同步。
 * 上传在仓库级协程中执行，关闭弹窗不会取消；状态落库，失败可重试。
 */
@Singleton
class FavoriteRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: FavoriteDao,
    private val settingsStore: CloudRepoSettingsStore,
    private val client: GitHubRepoClient,
    private val builder: FavoriteSnapshotBuilder
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _events = MutableSharedFlow<FavoriteEvent>(extraBufferCapacity = 16)
    val events: MutableSharedFlow<FavoriteEvent> = _events

    private val _refreshing = MutableStateFlow(false)
    val refreshing = _refreshing.asStateFlow()

    fun observeVisible(): Flow<List<FavoriteConversationEntity>> = dao.observeVisible()

    suspend fun findForConversation(conversationId: Long): FavoriteConversationEntity? =
        dao.findBySourceConversation(conversationId)

    suspend fun get(favoriteId: String): FavoriteConversationEntity? = dao.get(favoriteId)

    fun favorite(conversationId: Long) {
        scope.launch {
            val existing = dao.findBySourceConversation(conversationId)
            if (existing != null) {
                update(existing.favoriteId)
                return@launch
            }
            val settings = settingsStore.current()
            if (!settings.configured || !settings.hasToken) {
                emit("请先在 设置 → 云端仓库 配置私有仓库和 Token")
                return@launch
            }
            runCatching { client.testConnection(settings) }.onFailure { error ->
                emit("无法使用云端仓库：${error.message ?: "连接失败"}")
                return@launch
            }
            val favoriteId = UUID.randomUUID().toString()
            val built = runCatching {
                builder.build(conversationId, favoriteId, sourceUpdatedAt = null)
            }.getOrElse {
                emit("构建快照失败：${it.message ?: it.javaClass.simpleName}")
                return@launch
            } ?: run {
                emit("会话不存在，无法收藏")
                return@launch
            }
            if (built.snapshot.messages.none { it.role == "user" || it.role == "assistant" }) {
                emit("这个会话还没有可收藏的内容")
                return@launch
            }
            runCatching {
                writeCache(favoriteId, built)
                val remotePath = settings.favoriteDir(built.meta.book?.bookKey, favoriteId)
                val entity = entityFromBuilt(
                    built = built,
                    sourceConversationId = conversationId,
                    remotePath = remotePath,
                    syncState = FavoriteConversationEntity.STATE_PENDING_UPLOAD
                )
                dao.upsert(entity)
                upload(entity, built, settings)
                emit("对话已收藏")
            }.onFailure { error ->
                val message = error.message ?: "上传失败"
                dao.updateSyncState(favoriteId, FavoriteConversationEntity.STATE_FAILED, message)
                emit("收藏上传失败：$message")
            }
        }
    }

    fun update(favoriteId: String) {
        scope.launch { updateInternal(favoriteId) }
    }

    fun retry(favoriteId: String) {
        scope.launch {
            val entity = dao.get(favoriteId) ?: return@launch
            when (entity.syncState) {
                FavoriteConversationEntity.STATE_PENDING_DELETE -> deleteRemoteAndLocal(entity)
                else -> updateInternal(favoriteId)
            }
        }
    }

    private suspend fun updateInternal(favoriteId: String) {
        val entity = dao.get(favoriteId) ?: return
        val settings = settingsStore.current()
        if (!settings.configured || !settings.hasToken) {
            emit("请先在 设置 → 云端仓库 配置私有仓库和 Token")
            return
        }
        runCatching { client.testConnection(settings) }.onFailure { error ->
            emit("无法使用云端仓库：${error.message ?: "连接失败"}")
            return
        }
        val sourceId = entity.sourceConversationId
        val built = if (sourceId != null) {
            runCatching { builder.build(sourceId, favoriteId, source = entity.source) }.getOrNull()
        } else null
        runCatching {
            if (built != null) {
                writeCache(favoriteId, built)
                val remotePath = settings.favoriteDir(built.meta.book?.bookKey, favoriteId)
                val updated = entityFromBuilt(
                    built = built,
                    sourceConversationId = sourceId,
                    remotePath = remotePath,
                    syncState = FavoriteConversationEntity.STATE_PENDING_UPLOAD
                )
                dao.upsert(updated)
                upload(updated, built, settings)
            } else {
                val cached = readCached(favoriteId) ?: error("本地缓存不存在，无法重试")
                dao.updateSyncState(favoriteId, FavoriteConversationEntity.STATE_PENDING_UPLOAD, null)
                upload(entity.copy(syncState = FavoriteConversationEntity.STATE_PENDING_UPLOAD), cached, settings)
            }
            emit("收藏已更新")
        }.onFailure { error ->
            val message = error.message ?: "上传失败"
            dao.updateSyncState(favoriteId, FavoriteConversationEntity.STATE_FAILED, message)
            emit("更新收藏失败：$message")
        }
    }

    fun unfavorite(favoriteId: String) {
        scope.launch {
            val entity = dao.get(favoriteId) ?: return@launch
            dao.updateSyncState(favoriteId, FavoriteConversationEntity.STATE_PENDING_DELETE, null)
            deleteRemoteAndLocal(entity)
        }
    }

    private suspend fun deleteRemoteAndLocal(entity: FavoriteConversationEntity) {
        val settings = settingsStore.current()
        if (!settings.configured || !settings.hasToken) {
            emit("已取消收藏；配置云端仓库后会清理远程文件")
            return
        }
        runCatching {
            deleteRemote(entity)
            dao.delete(entity.favoriteId)
            cacheDir(entity.favoriteId).deleteRecursively()
            emit("已取消收藏")
        }.onFailure { error ->
            dao.updateSyncState(
                entity.favoriteId,
                FavoriteConversationEntity.STATE_PENDING_DELETE,
                error.message ?: "删除失败"
            )
            emit("远程删除失败，稍后会重试：${error.message ?: "网络错误"}")
        }
    }

    fun refresh() {
        if (_refreshing.value) return
        scope.launch {
            _refreshing.value = true
            try {
                refreshInternal()
            } finally {
                _refreshing.value = false
            }
        }
    }

    private suspend fun refreshInternal() {
        val settings = settingsStore.current()
        if (!settings.configured || !settings.hasToken) {
            emit("请先在 设置 → 云端仓库 配置私有仓库和 Token")
            return
        }
        // 先重试上次失败的取消收藏。
        dao.getAll()
            .filter { it.syncState == FavoriteConversationEntity.STATE_PENDING_DELETE }
            .forEach { entity ->
                runCatching {
                    deleteRemote(entity)
                    dao.delete(entity.favoriteId)
                    cacheDir(entity.favoriteId).deleteRecursively()
                }
            }
        val refs = runCatching {
            client.testConnection(settings)
            listRemoteFavorites(settings)
        }.getOrElse { error ->
            emit("刷新收藏失败：${error.message ?: "网络错误"}")
            return
        }
        if (refs.isEmpty()) return
        val local = dao.getAll().associateBy { it.favoriteId }
        val remoteIds = refs.map { it.favoriteId }.toSet()
        refs.forEach { ref ->
            val existing = local[ref.favoriteId]
            if (existing != null &&
                existing.syncState == FavoriteConversationEntity.STATE_SYNCED &&
                existing.metaSha == ref.metaSha
            ) return@forEach
            if (existing != null && existing.syncState != FavoriteConversationEntity.STATE_SYNCED) {
                // 本机有待上传/待删除的修改，不让远端旧 meta 覆盖。
                return@forEach
            }
            runCatching {
                val bytes = client.download("${ref.remotePath}/meta.json")
                val meta = json.decodeFromString(FavoriteMeta.serializer(), bytes.toString(Charsets.UTF_8))
                val entity = entityFromMeta(
                    meta = meta,
                    favoriteId = ref.favoriteId,
                    remotePath = ref.remotePath,
                    metaSha = ref.metaSha,
                    snapshotSha = ref.snapshotSha,
                    existing = existing
                )
                dao.upsert(entity)
            }
        }
        val currentRoot = settings.favoritesRoot
        val localSynced = local.values.filter { it.syncState == FavoriteConversationEntity.STATE_SYNCED }
        // 配置的根目录变化时不做删除对账，避免把旧目录的收藏误删。
        if (localSynced.any { it.remotePath.isNotBlank() && !it.remotePath.startsWith("$currentRoot/") }) return
        localSynced.filter { it.favoriteId !in remoteIds }.forEach { entity ->
            dao.delete(entity.favoriteId)
            cacheDir(entity.favoriteId).deleteRecursively()
        }
    }

    private data class RemoteFavoriteRef(
        val favoriteId: String,
        val remotePath: String,
        val metaSha: String?,
        val snapshotSha: String?
    )

    private suspend fun listRemoteFavorites(settings: CloudRepoSettings): List<RemoteFavoriteRef> {
        val root = settings.favoritesRoot
        val top = client.listDirectory(root)
        if (top.isEmpty()) return emptyList()
        val refs = mutableListOf<RemoteFavoriteRef>()
        val booksDir = "$root/books"
        val bookDirs = client.listDirectory(booksDir).filter { it.isDir }
        bookDirs.forEach { bookDir ->
            val favoriteDirs = client.listDirectory(bookDir.path).filter { it.isDir }
            favoriteDirs.forEach { favDir ->
                refOf(favDir, refs)
            }
        }
        val libraryDir = "$root/library"
        client.listDirectory(libraryDir).filter { it.isDir }.forEach { favDir ->
            refOf(favDir, refs)
        }
        return refs
    }

    private suspend fun refOf(favDir: RemoteEntry, out: MutableList<RemoteFavoriteRef>) {
        val files = client.listDirectory(favDir.path)
        val meta = files.firstOrNull { !it.isDir && it.name == "meta.json" } ?: return
        val conversation = files.firstOrNull { !it.isDir && it.name == "conversation.json" }
        out += RemoteFavoriteRef(
            favoriteId = favDir.name,
            remotePath = favDir.path,
            metaSha = meta.sha,
            snapshotSha = conversation?.sha
        )
    }

    suspend fun loadSnapshot(favoriteId: String): LoadedFavorite {
        val entity = dao.get(favoriteId) ?: error("收藏不存在")
        val dir = cacheDir(favoriteId).apply { mkdirs() }
        val conversationFile = File(dir, "conversation.json")
        val marker = File(dir, ".snapshot.sha")
        val expectedSha = entity.snapshotSha
        val needsDownload = entity.remotePath.isNotBlank() &&
            (!conversationFile.isFile || (expectedSha != null && marker.takeIf { it.isFile }?.readText() != expectedSha))
        if (needsDownload) {
            runCatching {
                val bytes = client.download("${entity.remotePath}/conversation.json")
                conversationFile.writeBytes(bytes)
                marker.writeText(expectedSha.orEmpty())
            }.onFailure { error ->
                // 离线时优先展示已有的本地缓存，而不是整页失败。
                if (!conversationFile.isFile) throw error
            }
        }
        val snapshot = json.decodeFromString(FavoriteSnapshot.serializer(), conversationFile.readText(Charsets.UTF_8))
        val assetFiles = LinkedHashMap<String, File>()
        val assetsDir = File(dir, "assets").apply { mkdirs() }
        snapshot.assets.forEach { asset ->
            val file = File(assetsDir, asset.file.substringAfterLast('/'))
            if (!file.isFile && entity.remotePath.isNotBlank()) {
                runCatching {
                    val bytes = client.download("${entity.remotePath}/${asset.file}")
                    if (asset.sha256.isNotBlank() && FavoriteCodec.sha256Hex(bytes) != asset.sha256) {
                        error("资源校验失败：${asset.file}")
                    }
                    file.writeBytes(bytes)
                }
            }
            if (file.isFile) assetFiles[asset.id] = file
        }
        val meta = runCatching {
            val metaFile = File(dir, "meta.json")
            if (metaFile.isFile) json.decodeFromString(FavoriteMeta.serializer(), metaFile.readText(Charsets.UTF_8)) else null
        }.getOrNull()
        return LoadedFavorite(snapshot = snapshot, assetFiles = assetFiles, meta = meta)
    }

    private suspend fun upload(
        entity: FavoriteConversationEntity,
        built: BuiltFavorite,
        settings: CloudRepoSettings
    ) {
        val dir = entity.remotePath.ifBlank { settings.favoriteDir(built.meta.book?.bookKey, entity.favoriteId) }
        val top = client.listDirectory(dir).associateBy { it.name }
        val remoteAssets = client.listDirectory("$dir/assets").associateBy { it.name }
        val wantedAssetNames = built.assets.map { it.asset.file.substringAfterLast('/') }.toSet()

        built.assets.forEach { asset ->
            val name = asset.asset.file.substringAfterLast('/')
            if (remoteAssets.containsKey(name)) return@forEach
            client.putFile(
                path = "$dir/${asset.asset.file}",
                bytes = asset.bytes,
                message = "Add favorite asset ${asset.asset.id.take(8)}",
                skipLookup = true
            )
        }
        val snapshotBytes = json.encodeToString(FavoriteSnapshot.serializer(), built.snapshot).toByteArray(Charsets.UTF_8)
        val snapshotResult = client.putFile(
            path = "$dir/conversation.json",
            bytes = snapshotBytes,
            message = "Save favorite conversation ${entity.favoriteId.take(8)}",
            existingSha = top["conversation.json"]?.sha,
            skipLookup = true
        )
        val metaBytes = json.encodeToString(FavoriteMeta.serializer(), built.meta).toByteArray(Charsets.UTF_8)
        val metaResult = client.putFile(
            path = "$dir/meta.json",
            bytes = metaBytes,
            message = "Save favorite ${built.meta.title.take(40)}",
            existingSha = top["meta.json"]?.sha,
            skipLookup = true
        )
        dao.updateSynced(
            favoriteId = entity.favoriteId,
            state = FavoriteConversationEntity.STATE_SYNCED,
            metaSha = metaResult.sha,
            snapshotSha = snapshotResult.sha,
            remotePath = dir
        )
        runCatching {
            File(cacheDir(entity.favoriteId), ".snapshot.sha").writeText(snapshotResult.sha.orEmpty())
        }
        // meta 已成功，旧资源删除失败不影响收藏可见性。
        remoteAssets.keys.filter { it !in wantedAssetNames }.forEach { name ->
            runCatching {
                client.deleteFile(
                    path = "$dir/assets/$name",
                    sha = remoteAssets[name]?.sha,
                    message = "Remove obsolete favorite asset"
                )
            }
        }
    }

    private suspend fun deleteRemote(entity: FavoriteConversationEntity) {
        val dir = entity.remotePath
        if (dir.isBlank()) return
        val top = client.listDirectory(dir).associateBy { it.name }
        // 先删 meta：列表立刻不可见，后续清理失败也只是残留。
        top["meta.json"]?.let { meta ->
            client.deleteFile("$dir/meta.json", meta.sha, "Remove favorite ${entity.favoriteId.take(8)}")
        }
        top["conversation.json"]?.let { conversation ->
            runCatching { client.deleteFile("$dir/conversation.json", conversation.sha, "Remove favorite snapshot") }
        }
        val assets = client.listDirectory("$dir/assets").filter { !it.isDir }
        assets.forEach { asset ->
            runCatching { client.deleteFile("$dir/assets/${asset.name}", asset.sha, "Remove favorite asset") }
        }
    }

    private fun writeCache(favoriteId: String, built: BuiltFavorite) {
        val dir = cacheDir(favoriteId).apply { mkdirs() }
        File(dir, "assets").apply { deleteRecursively(); mkdirs() }
        built.assets.forEach { asset ->
            val file = File(dir, asset.asset.file)
            file.parentFile?.mkdirs()
            file.writeBytes(asset.bytes)
        }
        File(dir, "conversation.json").writeText(
            json.encodeToString(FavoriteSnapshot.serializer(), built.snapshot),
            Charsets.UTF_8
        )
        File(dir, "meta.json").writeText(
            json.encodeToString(FavoriteMeta.serializer(), built.meta),
            Charsets.UTF_8
        )
        File(dir, ".snapshot.sha").delete()
    }

    private fun readCached(favoriteId: String): BuiltFavorite? {
        val dir = cacheDir(favoriteId)
        val snapshotFile = File(dir, "conversation.json")
        val metaFile = File(dir, "meta.json")
        if (!snapshotFile.isFile || !metaFile.isFile) return null
        val snapshot = runCatching {
            json.decodeFromString(FavoriteSnapshot.serializer(), snapshotFile.readText(Charsets.UTF_8))
        }.getOrNull() ?: return null
        val meta = runCatching {
            json.decodeFromString(FavoriteMeta.serializer(), metaFile.readText(Charsets.UTF_8))
        }.getOrNull() ?: return null
        val assets = snapshot.assets.mapNotNull { asset ->
            val file = File(dir, asset.file)
            if (!file.isFile) null else FavoriteAssetBytes(asset, file.readBytes())
        }
        return BuiltFavorite(meta = meta, snapshot = snapshot, assets = assets)
    }

    private fun entityFromBuilt(
        built: BuiltFavorite,
        sourceConversationId: Long?,
        remotePath: String,
        syncState: String
    ): FavoriteConversationEntity = FavoriteConversationEntity(
        favoriteId = built.meta.favoriteId,
        sourceConversationId = sourceConversationId,
        bookKey = built.meta.book?.bookKey,
        bookTitle = built.meta.book?.title,
        title = built.meta.title,
        personaName = built.meta.personaName,
        conversationType = built.meta.conversationType,
        sourceUpdatedAt = built.meta.sourceUpdatedAt,
        createdAt = built.meta.createdAt,
        updatedAt = built.meta.updatedAt,
        remotePath = remotePath,
        syncState = syncState,
        source = built.meta.source,
        messageCount = built.meta.messageCount,
        assetCount = built.meta.assetCount,
        complete = built.meta.complete,
        missingJson = json.encodeToString(ListSerializer(String.serializer()), built.meta.missing)
    )

    private fun entityFromMeta(
        meta: FavoriteMeta,
        favoriteId: String,
        remotePath: String,
        metaSha: String?,
        snapshotSha: String?,
        existing: FavoriteConversationEntity?
    ): FavoriteConversationEntity = FavoriteConversationEntity(
        favoriteId = favoriteId,
        sourceConversationId = existing?.sourceConversationId,
        bookKey = meta.book?.bookKey,
        bookTitle = meta.book?.title,
        title = meta.title,
        personaName = meta.personaName,
        conversationType = meta.conversationType,
        sourceUpdatedAt = meta.sourceUpdatedAt,
        createdAt = meta.createdAt,
        updatedAt = meta.updatedAt,
        remotePath = remotePath,
        metaSha = metaSha,
        snapshotSha = snapshotSha,
        syncState = FavoriteConversationEntity.STATE_SYNCED,
        lastError = null,
        source = meta.source,
        messageCount = meta.messageCount,
        assetCount = meta.assetCount,
        complete = meta.complete,
        missingJson = json.encodeToString(ListSerializer(String.serializer()), meta.missing)
    )

    private fun cacheDir(favoriteId: String): File = File(File(context.filesDir, "favorites"), favoriteId)

    private fun emit(text: String) {
        _events.tryEmit(FavoriteEvent.Message(text))
    }
}
