# 系统提示词浏览与编辑

## 入口

设置 → AI 与伴读 → 系统提示词。

页面按功能分组列出所有内置提示词：

- 普通提示词可直接编辑；
- 输出会被 JSON/枚举解析的提示词标为「高级」，编辑页显示警告；
- GenUI 规范与工具说明由程序生成，只读展示；
- 现有的「全局预设」「主动段评提示词」仍在原页面管理，新页面提供入口链接；它们继续在内置提示词之后追加，不迁移已有数据。

修改只影响之后发出的请求，不改写已有聊天记录；已有选区会话在下次发送时按新提示词重建系统消息。知识/人物/演出等缓存会随生效模板哈希失效；已有记忆、前情提要、段评不会追溯重算。

## 模板语法

`ai/prompt/PromptTemplate.kt` 支持：

- `{{name}}`：插入字符串变量；空值/空字符串替换为空。
- `{{#if name}}...{{else}}...{{/if}}`：条件块；支持嵌套。Boolean 取自身，字符串取非空白，其他非 null 值视为真。
- 不支持循环；列表、示例对话、字段清单由代码先格式化成字符串变量。
- 只包含块标签的行不保留换行；连续三个及以上换行合并成一个空行。

每个提示词在 `SystemPromptSpec` 中声明变量、必填变量、示例值、只读后缀（`fixedSuffix`）。保存时校验：

- 模板非空且不超过 `PromptTemplate.MAX_TEMPLATE_CHARS`（20,000）；
- 标签语法完整；
- 不出现未声明变量；
- 必填变量仍出现在模板中。

覆盖值损坏、含未知变量或升级后变量变化时，`SystemPromptResolver` 自动回落默认模板，不影响请求。

## 目录与存储

- 默认模板：`ai/prompt/catalog/` 下按领域拆分的 `*PromptCatalog.kt`，由 `SystemPromptCatalog` 聚合。
- 覆盖值：`core/datastore/SystemPromptStore.kt`，保存在现有 `reader_settings` DataStore 的 `system_prompt_overrides_v1` key（JSON `Map<提示词ID, 模板>`）。因此自动包含在完整/轻量备份与恢复中，无需数据库迁移。
- 解析：`ai/prompt/SystemPromptResolver.kt`。`snapshot(ids)` 一次读取覆盖值并生成 `PromptTemplates`；`PromptTemplates.DEFAULT` 使用目录默认值，供纯函数测试使用。
- 现有全局预设、段评预设通过 `GlobalPromptInjector` 继续在请求副本上追加；优先级为：内置模板（默认或覆盖）→ 代码生成的动态块 → 附加预设。

## 新增一个可编辑提示词

1. 在对应 `catalog/*PromptCatalog.kt` 中新增 `SystemPromptSpec`，写清 `id`、`group`、`title`、`description`、默认 `template`、变量（含必填标记与示例值）和 `kind`。
2. 把调用点的硬编码字符串改为：
   - 有 DI 的调用方注入 `SystemPromptResolver`，每轮请求取 `snapshot(...)` 或 `render(...)`；
   - 纯函数/object 构造器增加 `prompts: PromptTemplates = PromptTemplates.DEFAULT` 参数，现有测试默认行为不变。
3. 动态内容用变量传入，不要把用户/书籍数据写进默认模板；必要占位符标 `required = true`。
4. 若提示词参与缓存或调度（知识、人物、演出、主动段评），把 `promptResolver.revision(...)` 纳入缓存键或策略身份。
5. 补充目录测试（默认模板可渲染、必填变量存在）和调用点覆盖生效测试。

## 只读内容

- `companion.genUi`：调用 `GenUiPrompt.section(...)` 生成（示例能力全开），随组件目录更新。
- `tool.*`：来自 `ai/agent/ToolDescriptions.kt` 的只读清单；实际工具契约仍由各 `ToolSpec` 决定。

## 导出给外部模型审阅

`docs/prompt-export/` 是当前内置提示词、GenUI 规范与工具说明的只读快照，供外部模型（如 GPT-6.3 Astra）审阅和给改写建议：

- `README.md`：机制、模板语法、可编辑/只读边界、如何把建议拿回 App；
- `reading-profile.md`：阅读画像模板（使用前先补全）；
- `task.md`：给外部模型的分阶段任务说明；
- `prompts/index.md` 与 `prompts/*.md`：按分组导出的全部可编辑/高级提示词；
- `genui.md`、`tools.md`：只读的 GenUI 规范与工具说明；
- `all-in-one.md`：以上内容的单文件合集，便于一次性上传。

导出内容是快照；默认模板或目录变更后需要重新导出。GenUI 与工具说明当前在 App 内只读，外部模型的修改建议需要改代码才能落地。

## 测试入口

- `app/src/test/java/com/mozhi/reader/ai/prompt/PromptTemplateTest.kt`
- `SystemPromptCatalogTest.kt`
- `SystemPromptResolverTest.kt`
- `app/src/test/java/com/mozhi/reader/core/datastore/SystemPromptStoreTest.kt`
- `app/src/test/java/com/mozhi/reader/feature/settings/SystemPromptViewModelsTest.kt`
- 相关提示词调用点测试：`CompanionContextBuilderTest`、`ProactiveAnnotationServiceTest`、`AnnotationDiscussionContextTest`、`StageDirectorParseTest`、知识/人物/媒体相关测试。
