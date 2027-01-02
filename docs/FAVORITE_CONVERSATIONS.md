# 伴读对话收藏（云端私有仓库）

## 概述

会话历史里的星标会把伴读对话的完整快照上传到单独配置的 GitHub 私有仓库；App 内的
「收藏」页签 / 伴读页顶部「本地 / 收藏」切换的收藏页可以浏览远程收藏，并用与本地聊天相同的渲染组件
只读查看。官方版 App 导出的 Markdown 对话可通过桌面脚本转换后放入同一仓库。

本次只实现收藏对话；本地继续对话、书籍上云不在当前范围内。仓库结构和配置已为未来的
云端书籍预留。

## 配置

「设置 → 云端仓库」填写：

- `owner` / `repo`：专用 GitHub 私有仓库（不要放项目代码）；
- `branch`：留空使用 `main`；
- `仓库数据根目录`：默认 `moread`，收藏写入 `<root>/favorites/`，未来书籍写入 `<root>/books/`；
- `Token`：Fine-grained PAT，只需该仓库 Contents 读写。

仓库需要已有初始提交和目标分支。保存并测试会校验：仓库是私有的、分支存在、Token 有写权限。
Token 存在 `ApiKeyStore`（别名 `cloud_repo_token`），与「API 追踪」的 GitHub 配置完全独立；
所有请求带 `SkipApiCallLogging`，Token 和快照内容不会进入诊断日志。

## 仓库布局

```text
<root>/
  favorites/
    books/<bookKey>/<favoriteId>/
      meta.json
      conversation.json
      assets/<assetId>.<ext>
    library/<favoriteId>/
      meta.json
      conversation.json
      assets/...
  books/                         # 未来云端书籍预留，本次不写入
    <bookKey>/book.json
```

- `bookKey`：规范化书名 → slug + 书名 SHA-256 前 8 位（`BookKeys.forTitle`）。作者、
  `sourceSha256`、`sourceRevision`、格式、大小存进共享的 `BookDescriptor`，不参与目录名。
  官方 Markdown 只有书名也能落到同一本书目录。
- `meta.json`：列表用的轻量元数据（标题、类型、书籍描述、伴读名、时间、消息数、资源数、来源、
  完整性/缺失项）。App 刷新列表只下载 meta。
- `conversation.json`：完整快照。按顺序保存 user / assistant / tool 消息（不保存 system），
  字段与 `MessageEntity` 渲染所需一致；本地文件路径统一改写成 `asset:<assetId>`。
- `assets/`：附件、媒体结果、内容里引用的本地文件、伴读头像；按内容 SHA-256 去重，
  单文件超过 30 MB 或找不到时记入 `missingAssets`，不阻断收藏。
- 书库伴读不属于单一书籍，放 `favorites/library/`，书籍范围记录在快照的 `bookScopes`。

### 上传与删除语义

- 首次收藏生成 UUID 作为 `favoriteId`，更新沿用同一个 id。
- 上传顺序：`assets/*` → `conversation.json` → `meta.json`。meta 最后写，中途失败不会在
  列表里露出残缺收藏；重试会补齐。
- 取消收藏：先删除 `meta.json`，列表立即不可见；再 best-effort 删除快照和资源。失败时记录
  为 `PENDING_DELETE`，下次刷新会重试。
- 刷新：列远程目录，只下载 blob sha 变化的 meta；网络失败、空列表或根目录变化时不清理本地
  记录，避免误删。

## App 内行为

- **会话历史**：本地会话行主图标是收藏星标；「更多」菜单保留导出、重命名、删除。弹窗顶部有
  「本地 / 收藏」切换；收藏按书籍分组。星标弹窗提供收藏、更新收藏、取消收藏、查看。
- **伴读页**：顶部「本地 / 收藏」切换，默认本地；两边都按书籍分组、可收起/展开（本地默认展开最近
  有对话的书籍，收藏只有一组时默认展开，用户手动展开/收起后记住选择）。旧的独立 `FavoritesScreen`
  路由保留但不再有界面入口；角色配置入口移到「设置 → AI 与伴读 → 伴读角色」。
- **只读查看**：快照还原为 `MessageEntity`，复用 `buildCompanionTimeline` →
  `buildCompanionChatEntries` → `CompanionChatMessageList` / `CompanionChatBubble` 等本地
  渲染组件，气泡、过程卡、图表、文档、媒体卡片与本地一致。气泡只读模式保留复制/展开，
  隐藏编辑、删除、重生成、分支、语音生成；互动界面静态回放，缺少宿主数据时退回文本投影。
- **不保留**：TTS 语音缓存（语音气泡样式保留但不可播放）、原文引用跳转、依赖当前书籍实时
  数据的互动界面宿主查询。

## 官方 Markdown 导入

见 [tools/favorites/README.md](../tools/favorites/README.md)。脚本只用 Python 3 标准库，
支持 `--dry-run`、`--out DIR` 和直接上传。导入的收藏 `source = official-markdown`、
`complete = false`，缺少工具卡片、图片、GenUI 和逐条消息边界。

## 未来：书籍上云与书架本地/云端区分

当前只预留，不实现；详细实现指南见 [CLOUD_BOOKS_PLAN.md](CLOUD_BOOKS_PLAN.md)。

- `<root>/books/<bookKey>/` 与收藏同级；`book.json` 复用 `BookDescriptor`；
- 同一套 `CloudRepoSettingsStore` + `GitHubRepoClient` 可被未来的 `CloudBookRepository` 复用；
- 收藏快照不依赖本机 `bookId`，匹配本机书优先用 `sourceSha256` / `sourceRevision`，其次
  `bookKey`，最后书名+作者；
- 上云后应把分配的 `bookKey` 固定保存到 `book.json` 和本机映射，改书名不移动目录；
- 本次不改 `BookEntity` / 书架查询；未来新增云端目录、本地映射与「本地/云端」展示。

## 已知限制与验证

- 完整快照包含书名、原文摘录、工具结果、图片，仓库必须私有。
- 仓库会随图片和收藏增长；GitHub API 有速率和单文件限制。
- 单元测试：`FavoriteCodecTest`（快照路径/资源还原、bookKey、路径助手）；
  `tools/favorites/test_import_official_exports.py`（官方导出解析）。
- 真机端到端：配置测试私有仓库 → 收藏带图片/工具/互动界面的对话 → 另一设备刷新查看 →
  更新/取消收藏 → 用脚本导入官方 Markdown。
