# 本地变更跟踪（官方版本之外的修改）

本文件记录本地仓库相对官方 `ovo066/MoRead` 的修改，按 Claude Code 会话组织。供维护者回顾，也供后续会话在改动前了解已有修改、避免重复实现或冲突。

## 记录规范

- 本文件按需查阅即可，不必每次会话通读；需要让其它会话自动发现的机制用法，请登记到 `CLAUDE.md` 的“本地机制参考文档索引”。
- 最新会话记录放在最上方；同一会话的后续修改追加到该会话小节内，不重复新建。
- 每个会话小节包含：会话标识符（Claude Code session ID）、日期范围、本地会话记录路径、相关提交，以及分点列出的修改内容。
- 每条修改注明类型：`[功能]`、`[BUG修复]`、`[工程]`、`[文档]` 等；只有一项时只列一项。
- 只记录本地相对官方版本的修改，不记录上游已有改动。
- 若新增了其它会话需要参考文档才能使用的机制（新的设置项、数据格式、工具/脚本用法、构建或发布流程等），除在条目中注明参考文档路径外，还必须在 `CLAUDE.md` 的“本地机制参考文档索引”登记（路径 + 一句话用途）；`CLAUDE.md` 会被新会话自动加载，只在 `LOCAL_CHANGES.md` 写路径不足以保证其它会话能找到。
- 会话标识符可用环境变量 `CLAUDE_CODE_SESSION_ID` 获取；本地会话记录通常位于 `C:\Users\79260\.claude\projects\d--Projects-MoRead-main\<session-id>.jsonl`（若会话从 `MoRead-main` 子目录启动，目录名可能为 `d--Projects-MoRead-main-MoRead-main`，以实际路径为准）。

## 2027-01-01 · 会话 `bd4af7d7-c7df-46ac-8a80-35d0fcd18aa8`

- 会话记录：`C:\Users\79260\.claude\projects\d--Projects-MoRead-main\bd4af7d7-c7df-46ac-8a80-35d0fcd18aa8.jsonl`
- 相关提交：`725ccf0`、`3103d9e`（`feat/companion-tool-model`，已推送至 `origin/feat/companion-tool-model`）；本文件更新见 `bb1d395` 及后续 docs 提交
- [功能] 查词弹层词典选择改为下拉菜单（`DictionaryLookupDialog.kt`）：原横向滚动 `FilterChip` 行改为「当前词典 ▾」按钮 + 并排独立「AI 词典」按钮；菜单内长词典名最多两行换行显示，当前项打勾，默认词典标「默认」，未收录当前词的标「未收录」；新增纯函数 `resolveDictionarySelection`（本次显式选择 → 默认词典且已收录 → 首本已收录 → 默认词典 → 首本可用）。
- [功能] 默认词典设置：`ReaderSettings.defaultDictionaryId`（DataStore 键 `reader_default_dictionary_id`）与 `ReaderSettingsRepository.setDefaultDictionary`；词典管理页顶部「默认词典」选择行（自动 / 指定词典）与每本词典的「设为默认词典」；删除默认词典时清空偏好，停用的默认词典查词时跳过；弹层内临时切换仅对当前词生效。
- [功能] 本地已启用词典全部未收录时自动使用 AI 词典：`EnglishLearningState.autoAi`，`EnglishLearningViewModel.lookup` 在 `definitions` 为空且有已启用词典时自动调用 `aiLookup()`；没有任何已启用词典时保持导入提示、不自动消耗模型额度；AI 视图与手动点击 AI 词典的行为不变。
- [功能] 词典重命名：`LocalDictionaryRepository.rename` 校验空名/占位名（Title、Untitled 等）/40 字上限后写回词典目录 `title.txt`，管理页新增「重命名」底部编辑面板；默认词典按 id 关联，重命名不影响默认关系。
- [BUG修复] `MoReadChoiceDialog` 的 `LazyColumn` 改用 `itemsIndexed` 按位置作 key，避免两本同名词典（不同版本）触发重复 key 崩溃。
- [工程] 补充/更新测试：`DictionarySelectionTest`、`DictionaryManagerVisualTest`、`DictionaryLookupViewModelTest`（自动 AI、删除清默认、重命名）、`DictionaryManagementTest`（重命名校验）、`DictionaryLookupVisualTest`（下拉切换、默认优先、未收录回退、自动 AI）；新增中英文文案与 `docs/CODE_MAP.md` 说明。本机单测需 JDK 21（`%TEMP%\moread-jdk21`）并用 `.isolated-build/robolectric-init.gradle` 把 Robolectric 的 `android-all` jar 指向无空格目录（本机 Maven 仓库路径含空格），该 init 脚本在忽略目录中、未提交。
- [BUG修复] `scripts/qa-release.ps1` 写入 Gitee 更新源 `releases.json` 时，Windows PowerShell 5.1 的 `@($text | ConvertFrom-Json)` 会把旧条目包成嵌套数组（`[新条目, [旧条目...]]`），应用端按列表反序列化会失败；改用 `ConvertFrom-Json -InputObject` 并展平一层，旧 feed 在下次发布时自动修复，脚本内注释保持 ASCII（PS 5.1 按 ANSI 读取无 BOM UTF-8 会吞换行）。

## 2026-12-29 ~ 2027-01-01 · 会话 `cee25c5f-c02c-4e55-a8dd-4fc2643a3b52`

- 会话记录：`C:\Users\79260\.claude\projects\d--Projects-MoRead-main\cee25c5f-c02c-4e55-a8dd-4fc2643a3b52.jsonl`
- 相关提交：`b4f43d7`（`main`，已推送至 `origin/main`）
- [BUG修复] 修复 `grep_book` 游标频繁失效（“游标无效或已过期”）：用自包含、无状态的 `g2.` 游标（`GrepCursor.kt`，绑定书籍、正文版本、阅读范围、查询参数和扫描覆盖率哈希）替代进程内 64 条 FIFO 注册表；`BookSourceRegistry` 只保留 `source_ref` 表；空白/`null`/带首尾空白的游标归一化处理；错误 JSON 精简并附带 `retry_without_cursor` 提示；补充/更新 `GrepBookToolTest` 等测试。
- [功能] 伴读失败处理与降本（`AgentLoop.kt`）：对临时性工具失败本地重试 1 次（不请求模型）；同一轮重复的相同失败调用不再执行并返回 `DUPLICATE_FAILED_CALL`；压缩 `grep_book` 错误返回；只折叠“倒数第二次 USER 消息之前”的旧工具结果（当前和上一次提问的工具结果保持完整，只影响发给模型的请求副本，数据库和界面不变）；支持配置单次提问最大轮数与 token 预算，达到上限时最后一轮不带工具让模型基于已有资料作答（不修改 `max_tokens`，不截断最终回答）。
- [功能] 设置页新增“聊天显示 → 成本控制”：新增 `CompanionCostSettings`、DataStore 持久化、`SettingsViewModel` 接入、`CompanionSettingsPages` 界面及中英文文案；可设置单次提问最多轮数（3/4/6/8）、Token 预算（不限/2万/4万/8万）、是否折叠较早提问的工具结果。
- [工程] 初始化本地 Git 仓库（基于官方 `v1.6.0` `c95ee3d`），配置 `upstream`（`ovo066/MoRead`）与 `origin`（`scrapyluo/MoRead`），提交 `b4f43d7` 并推送；构建 debug / performance / QA APK 到 `dist/`（已被 `.gitignore` 忽略）。
- [文档] 新增本文件 `LOCAL_CHANGES.md`，并在 `CLAUDE.md` 增加“变更跟踪”规范，要求后续会话完成后更新本文件。

## 模板（新会话请复制到最上方并替换）

```markdown
## YYYY-MM-DD · 会话 `<session-id>`

- 会话记录：`C:\Users\79260\.claude\projects\d--Projects-MoRead-main\<session-id>.jsonl`
- 相关提交：`<hash>`（`<branch>`，状态）
- [功能/BUG修复/工程/文档] 修改内容；涉及关键文件或机制；如有参考文档写路径。
```
