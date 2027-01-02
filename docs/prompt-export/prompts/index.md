# 系统提示词索引

## 伴读对话

- `companion.system` — 伴读主提示词（可编辑）→ `prompts/01-companion.md`
- `companion.persona.default` — 默认伴读身份（可编辑）→ `prompts/01-companion.md`
- `companion.persona.roleplay` — 角色扮演身份块（可编辑）→ `prompts/01-companion.md`
- `companion.persona.assistant` — 助手身份块（可编辑）→ `prompts/01-companion.md`
- `companion.userProfile` — 用户画像块（可编辑）→ `prompts/01-companion.md`
- `companion.userMask` — 用户面具块（可编辑）→ `prompts/01-companion.md`
- `companion.progress` — 阅读进度块（可编辑）→ `prompts/01-companion.md`
- `companion.spoiler` — 防剧透规则（可编辑）→ `prompts/01-companion.md`
- `companion.coverage.partial` — 可检索范围（防剧透开启）（可编辑）→ `prompts/01-companion.md`
- `companion.coverage.whole` — 可检索范围（全书）（可编辑）→ `prompts/01-companion.md`
- `companion.conversationShape` — 对话形态说明（可编辑）→ `prompts/01-companion.md`
- `companion.memory` — 长期记忆块（可编辑）→ `prompts/01-companion.md`
- `companion.annotations` — 用户划线块（可编辑）→ `prompts/01-companion.md`
- `companion.scene` — 当前场景块（可编辑）→ `prompts/01-companion.md`
- `companion.toolPlanner` — 工具规划器提示词（可编辑）→ `prompts/01-companion.md`
- `companion.rollingSummary` — 会话前情提要（可编辑）→ `prompts/01-companion.md`
- `companion.memorySummary` — 长期记忆提炼（高级（JSON/格式敏感））→ `prompts/01-companion.md`
- `companion.memoryOperations` — 长期记忆整理与画像（高级（JSON/格式敏感））→ `prompts/01-companion.md`
- `companion.replySuggestion` — 回复建议（高级（JSON/格式敏感））→ `prompts/01-companion.md`
- `companion.discussion` — 段落讨论系统提示词（可编辑）→ `prompts/01-companion.md`
- `companion.discussionRequest` — 段落讨论请求语（可编辑）→ `prompts/01-companion.md`
- `companion.review` — 阅读回顾系统提示词（可编辑）→ `prompts/01-companion.md`

## 书库伴读

- `library.companion` — 书库伴读主提示词（可编辑）→ `prompts/02-library.md`

## 选区与翻译

- `selection.system` — 选区 AI 系统提示词（可编辑）→ `prompts/03-selection.md`
- `selection.translate` — 划词翻译指令（可编辑）→ `prompts/03-selection.md`
- `selection.analyze` — 划词解析指令（可编辑）→ `prompts/03-selection.md`
- `selection.ask` — 划词提问前缀（可编辑）→ `prompts/03-selection.md`
- `selection.imageFallback` — 选区生图提示词（可编辑）→ `prompts/03-selection.md`
- `translation.paragraph` — 段落对照翻译（可编辑）→ `prompts/03-selection.md`
- `dictionary.lookup` — 英语词典 AI 释义（高级（JSON/格式敏感））→ `prompts/03-selection.md`

## 主动段评

- `annotation.rules` — 随读段评规则（高级（JSON/格式敏感））→ `prompts/04-annotation.md`
- `annotation.interplay` — 段评接话规则（高级（JSON/格式敏感））→ `prompts/04-annotation.md`
- `annotation.reaction` — 共读弹幕提示词（可编辑）→ `prompts/04-annotation.md`

## 知识整理与人物

- `knowledge.chapter.style` — 章节梗概风格（可编辑）→ `prompts/05-knowledge.md`
- `knowledge.chapter.outline` — 章节梗概生成（高级（JSON/格式敏感））→ `prompts/05-knowledge.md`
- `knowledge.chapter.compose` — 长章梗概合成（高级（JSON/格式敏感））→ `prompts/05-knowledge.md`
- `knowledge.chapter.characters` — 全书人物资料抽取（高级（JSON/格式敏感））→ `prompts/05-knowledge.md`
- `knowledge.character.roster` — 人物名单整理（高级（JSON/格式敏感））→ `prompts/05-knowledge.md`
- `knowledge.character.dossier` — 人物档案整理（高级（JSON/格式敏感））→ `prompts/05-knowledge.md`
- `knowledge.character.biography` — 人物小传（高级（JSON/格式敏感））→ `prompts/05-knowledge.md`
- `knowledge.character.externalNotes` — 人物联网补充（可编辑）→ `prompts/05-knowledge.md`

## 有声书与音色

- `audiobook.roleRecognition` — 有声书角色识别（高级（JSON/格式敏感））→ `prompts/06-media.md`
- `audiobook.voiceAssign` — 有声书音色分配（高级（JSON/格式敏感））→ `prompts/06-media.md`
- `audiobook.scriptAttribution` — 有声书对白归因与表演标注（高级（JSON/格式敏感））→ `prompts/06-media.md`
- `voiceDesign.assistant` — 音色设计助手（可编辑）→ `prompts/06-media.md`

## 生图与封面

- `image.consistency.translateLook` — 外貌描述翻译为标签（可编辑）→ `prompts/07-image.md`
- `image.consistency.extractLook` — 人物外貌抽取（高级（JSON/格式敏感））→ `prompts/07-image.md`
- `image.consistency.plan` — 插图镜头规划（高级（JSON/格式敏感））→ `prompts/07-image.md`
- `cover.searchQueries` — 封面检索词生成（高级（JSON/格式敏感））→ `prompts/07-image.md`
- `cover.artDirector` — 封面美术指导（高级（JSON/格式敏感））→ `prompts/07-image.md`

## 导入与文本处理

- `import.chapterRule` — TXT 章节规则生成（高级（JSON/格式敏感））→ `prompts/08-import.md`
- `import.textReplacement` — 文本清洗规则生成（高级（JSON/格式敏感））→ `prompts/08-import.md`

## 演出

- `stage.director` — 小说演出场景导演（高级（JSON/格式敏感））→ `prompts/09-stage.md`

