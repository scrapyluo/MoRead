# 云端书籍（书籍上云 + 书架本地/云端区分）实现指南

> 本文是给后续会话的实现参考。当前版本只实现了「伴读对话收藏」，尚未实现书籍上传/下载；
> 但仓库结构、配置、客户端和书籍标识已经为此预留，不需要推翻已有收藏格式。

## 目标

- 把书籍本身存进和收藏对话相同的 GitHub 私有仓库，与收藏共享同一套仓库配置和 Token。
- 书架能区分「本地书」和「云端书」，支持：
  - 上传本机书籍到云端；
  - 浏览云端书籍目录；
  - 下载/导入云端书籍到本机（下载后就是普通本地书，可阅读、可继续收藏对话）；
  - 本地书与云端书的关联/更新（同一本书不重复占目录）。
- 不破坏现有 `favorites/` 目录、收藏快照和官方 Markdown 导入脚本。

## 当前已经准备好的东西

实现时直接复用，不要另建一套：

| 位置 | 作用 |
|---|---|
| `core/cloud/CloudRepoSettingsStore.kt` | 独立的 GitHub 私有仓库配置：owner/repo/branch/根目录（默认 `moread`）/Token；已提供 `favoritesRoot`、`booksRoot`、`favoriteDir()` 等路径助手 |
| `core/cloud/GitHubRepoClient.kt` | Contents API 通用客户端：`listDirectory`、`getSha`、`download`、`putFile`、`deleteFile`、`testConnection`；私有仓库校验、`SkipApiCallLogging` 已处理 |
| `core/cloud/BookDescriptor.kt` | 收藏与云端书籍共用的书籍描述：`bookKey`、书名、作者、`sourceSha256`、`sourceRevision`、来源类型/大小、封面资源；`BookKeys.forTitle()` 与导入脚本使用同一 bookKey 规则 |
| `core/favorites/` | 收藏快照格式；`FavoriteMeta.book` 已存 `BookDescriptor`，收藏目录为 `<root>/favorites/books/<bookKey>/` |
| `tools/favorites/import_official_exports.py` | 官方 Markdown 导入脚本，已按 `<root>/favorites/...` 写入 |
| `docs/FAVORITE_CONVERSATIONS.md` | 收藏机制说明，含仓库布局与未来书籍预留说明 |

配置页是「设置 → 云端仓库」（`feature/settings/CloudRepoSettingsScreen.kt`）。未来书籍同步直接挂在这同一页，
不要再新增仓库配置。

## 建议的仓库布局

```text
<root>/
  favorites/                         # 已有，不要改
    books/<bookKey>/<favoriteId>/...
    library/<favoriteId>/...
  books/
    <bookKey>/
      book.json                      # 清单，最后上传
      cover.jpg                      # 可选，封面（或写进 assets/）
      versions/
        <sourceSha256>/
          source.epub                # 或 source.txt；保留用户导入的原始文件
```

### `book.json` 建议结构

```json
{
  "schema": 1,
  "book": {
    "bookKey": "示例书-43a72c22",
    "title": "示例书",
    "author": "作者",
    "sourceSha256": "小写 sha256，源文件内容",
    "sourceRevision": "可选，和书内 LibraryBookScope.sourceRevision 对齐",
    "sourceType": "EPUB",
    "sourceByteSize": 123456,
    "coverAsset": "cover.jpg"
  },
  "currentVersion": "sourceSha256",
  "versions": [
    {
      "id": "sourceSha256",
      "sourceFile": "versions/<sha>/source.epub",
      "sourceType": "EPUB",
      "sourceByteSize": 123456,
      "sourceSha256": "小写 sha256",
      "createdAt": 1767225600000
    }
  ],
  "createdAt": 1767225600000,
  "updatedAt": 1767225600000
}
```

- `bookKey` 是跨目录（收藏 / 书籍）关联的主键，写入 `book.json` 后**固定不变**；改书名不移动目录。
- 版本用 `sourceSha256` 区分；同一本书重新导入不同版本时保留旧版本目录，`currentVersion` 指向当前版本。
- 封面、原始源文件都按内容哈希/版本定位；不要只存本机绝对路径。
- `book.json` 最后上传：与收藏的 `meta.json` 同样思路，列表只读 `book.json`，中途失败不会在云端目录露出半成品。

### 上传/更新/删除顺序

1. 上传封面和 `versions/<sha>/source.*`（同内容已存在则跳过）；
2. 上传新版本；
3. 最后更新 `book.json`（带已有 sha）。
4. 删除云端书：先删 `book.json`（列表不可见），再 best-effort 删除版本文件。

未来书籍文件可能较大（EPUB 几十 MB）。`GitHubRepoClient` 的 Contents API 适合中小文件；实现前先确认目标文件大小，
必要时为书籍单独设计大文件传输（例如 Git Data API / LFS / 桌面脚本），不要把大文件逻辑塞进收藏路径。

## 书籍标识与本地映射

当前收藏已经按 `bookKey` 分组，但本机 `BookEntity` 没有持久化 `bookKey`。实现书籍上云时建议：

1. 新增 Room 表 `cloud_books`（云端目录缓存）：`bookKey`、`title`、`author`、`sourceSha256`、`currentVersion`、`manifestJson`、`manifestSha`、`remotePath`、`updatedAt`、`syncState` 等。
2. 新增本机映射表 `cloud_book_links`（或给 `BookEntity` 加列，二选一；优先独立表，避免动现有书架迁移）：
   - `bookKey` 主键、`localBookId`、`lastSyncedSourceSha256`、`lastSyncedAt`。
3. 首次上传本机书时：
   - 若已有映射，沿用映射的 `bookKey`；
   - 否则用 `BookKeys.forTitle(book.title)` 作为初始 `bookKey` 并写入映射（后续改书名不换 key）；
   - `sourceSha256` 优先用 `BookEntity.sourceSha256`；旧书为 null 时在读取源文件时补算并回填。
4. 匹配本机书与云端书：优先 `sourceSha256`，其次 `bookKey`，最后规范化书名+作者。
5. 收藏快照里已有 `FavoriteMeta.book`（含 `bookKey` / 强标识），未来可以直接据此把收藏和云端书关联起来，
   不需要改收藏快照格式。

## 本地书籍数据参考

实现前先读这些入口，不要假设只有源文件：

- `core/database/entity/LibraryEntities.kt`：`BookEntity`（`title`、`author`、`coverPath`、`epubPath`、`sourceType`、`sourceSha256`、`sourceByteSize`、`textVersion` 等）、`ChapterEntity`、阅读进度字段。
- `core/library/LibraryRepository.kt`：书籍查询、导入/删除/封面更新；`getBook`、`getBooks`。
- `feature/importer/ImportCoordinator.kt`：导入流程（EPUB/TXT 解析、章节落库、封面、`sourceSha256` 回填）。
- 书籍本地文件（源文件、封面、章节文本）的路径由导入流程生成；不要直接把 DB 行序列化上云，
  云端只存「可重新导入的源文件 + 元数据 + 封面」，下载后走现有导入/落库流程或复制源文件后重建本地数据。

## 书架区分本地/云端

建议实现方式（按改动从小到大）：

1. **数据层**：`CloudBookRepository`（新，放 `core/cloud/` 或 `core/books/`）负责：
   - `refreshCatalog()`：列 `<root>/books/`，只下载 sha 变化的 `book.json`，写入 `cloud_books`；
   - `uploadBook(localBookId)`：按上面的顺序上传，写 `book.json`；
   - `downloadBook(bookKey)`：下载 manifest + 当前版本源文件 + 封面，导入本地，建立/更新映射；
   - `deleteCloudBook(bookKey)` / `removeLocalCopy(bookKey)`；
   - `observeCloudBooks()` / `observeLinks()`。
2. **书架 UI**：
   - `BookshelfViewModel` 合并本地 `BookEntity` 列表与 `cloud_books`；
   - 本地书有映射且已同步 → 显示「云端」标记/同步状态；只有云端条目 → 显示云端占位卡（可下载）；
   - 筛选/分组可加「全部 / 本地 / 云端」，不要改变现有本地书排序规则太多；
   - 书籍详情/长按菜单增加：上传到云端、下载到本地、从云端移除、更新云端版本。
3. **与收藏联动**（可选，后续）：
   - 收藏查看页显示的书名/书籍描述可直接用 `FavoriteMeta.book`；
   - 若云端书已下载到本地，收藏里的 `bookKey` 可以指向本地书，用于展示「同一本书」的收藏数量；
   - 不需要为了收藏重新上传书籍内容。

## 需要新增/修改的文件（建议）

新增：

- `app/src/main/java/com/mozhi/reader/core/cloud/CloudBookModels.kt`：`CloudBookManifest`、`CloudBookVersion`、目录/同步状态模型。
- `app/src/main/java/com/mozhi/reader/core/cloud/CloudBookRepository.kt`：云端书籍目录、上传/下载/删除、映射。
- `app/src/main/java/com/mozhi/reader/core/database/entity/CloudBookEntities.kt`、`dao/CloudBookDao.kt`、数据库迁移（当前版本 38，新增表需继续升版本并生成 schema）。
- `feature/bookshelf` 下的云端筛选/徽标/操作入口（尽量复用现有书架卡片和详情页）。

修改：

- `CloudRepoSettingsScreen.kt`：在仓库配置下增加书籍同步状态/说明；不要另建配置页。
- `feature/settings` 的书架/数据设置：可放「同步云端书籍」开关或手动刷新入口。
- `BookshelfViewModel.kt` / 书架屏幕：合并云端目录与本地书，增加本地/云端区分。
- `LibraryRepository.kt` / `ImportCoordinator.kt`：抽出可复用的「从本地源文件导入并落库」入口，避免下载流程复制导入逻辑。
- `docs/FAVORITE_CONVERSATIONS.md` 的「未来」一节可改为指向本文。

## 边界与注意事项

- 只写私有仓库；`GitHubRepoClient.testConnection` 已校验私有、分支、写权限，上传前继续调用。
- Token 复用 `cloud_repo_token`，不要读取「API 追踪」的 Token。
- 请求继续带 `SkipApiCallLogging`；书名、正文、封面都算私有数据。
- 删除本地书不能自动删除云端书；删除云端书也不能自动删本地书，两个方向都要明确确认。
- 下载后导入要保留 `bookKey` 映射；重新导入同一本书时按 `sourceSha256` 去重，不生成重复书架条目。
- 收藏的 `<root>/favorites/` 布局、`meta.json` / `conversation.json` 格式和 `md-` 导入脚本不要改动；
  书籍只新增 `<root>/books/`，与收藏同级。
- 大文件先设上限并给出明确失败提示；不要让一次上传卡住整个同步队列。

## 验证清单

1. 上传一本本机 EPUB/TXT：检查 `<root>/books/<bookKey>/book.json`、封面、`versions/<sha>/source.*`；
   重复上传同内容不新增版本；改书名不移动目录。
2. 另一台设备（或清缓存）刷新云端目录，能看到云端书；下载后进入书架，阅读进度/章节/封面正常。
3. 书架能区分本地/云端；下载后标记为本地且仍保留云端关联；删除本地副本不影响云端。
4. 同一本书上传新版本：旧版本保留，`currentVersion` 更新；本机映射同步更新。
5. 收藏仍按原 `bookKey` 分组；未来云端书与已有收藏指向同一 `bookKey`，互不影响。
6. 非私有仓库、错误 Token、网络中断、超大文件：给出明确错误，不留下列表可见的半成品。
