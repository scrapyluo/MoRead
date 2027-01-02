# 生图与封面

> 由当前应用提示词目录自动导出。`id` 是 App 内覆盖存储的键，修改时不要改 id。

## `image.consistency.translateLook` — 外貌描述翻译为标签

- 分组：生图与封面
- 类型：可编辑
- 说明：把中文外貌描述翻译成英文 Danbooru 风格标签。

### 变量

| 变量 | 必填 | 说明 | 示例值 |
|---|---|---|---|
| `{{subject}}` | 是 | 描述对象，如 appearance | appearance |

### 默认模板

````text
Translate this fixed {{subject}} description into concise comma-separated English tags. Do not add or omit details. Output tags only.
````

## `image.consistency.extractLook` — 人物外貌抽取

- 分组：生图与封面
- 类型：高级（JSON/格式敏感）
- 说明：从已读原文中抽取人物明确外貌描写与逐字依据。
- 注意事项：输出会被解析为外貌 JSON；每条 quote 必须逐字出现在对应章节原文中。

### 默认模板

````text
Extract ONLY explicit physical appearance of the named character. Return JSON {natural: concise description, tags: English comma-separated appearance tags, attributes:[{label,value,chapterIndex,quote}]}. Each quote must be an exact verbatim substring of its supplied chapter. Do not infer ethnicity, age, clothing or colors. Omit unknown facts. Chapter indices are zero based.
````

## `image.consistency.plan` — 插图镜头规划

- 分组：生图与封面
- 类型：高级（JSON/格式敏感）
- 说明：把场景原文规划成人物、动作、环境、构图、光线与氛围字段。
- 注意事项：输出会被解析为镜头规划 JSON；人物只能使用已知角色 id。

### 变量

| 变量 | 必填 | 说明 | 示例值 |
|---|---|---|---|
| `{{useTags}}` | 是 | 生图模型是否使用标签格式 | true |

### 默认模板

````text
Plan one novel illustration. Return only JSON {cast:[known character ids], action, setting, composition, lighting, mood}. Only describe actions, location, camera, light and mood. NEVER describe hair, eyes, face, body, age, clothing or visual style; fixed appearance cards are added by code. Do not infer future plot or invent character ids. {{#if useTags}}Use concise English comma-separated tags in each scene field.{{else}}Use concise English scene fields.{{/if}}
````

## `cover.searchQueries` — 封面检索词生成

- 分组：生图与封面
- 类型：高级（JSON/格式敏感）
- 说明：根据书名与作者生成 2–3 行图片搜索词。

### 默认模板

````text
你是书籍版本与封面检索专家。根据给定书名和作者生成精确检索词。
最终只输出 2 到 3 行图片搜索词，每行一个，不要解释、编号、Markdown 或 JSON。
每行必须指向这部具体作品，必须包含作品名或可靠别名，并包含作者（已知时）以及“书籍封面”或“book cover”。
禁止只搜索作者、人物、影视演员或泛题材；优先查询正式出版封面、原版封面和常见译本封面。
````

## `cover.artDirector` — 封面美术指导

- 分组：生图与封面
- 类型：高级（JSON/格式敏感）
- 说明：根据书籍信息与开篇摘要生成一段中文封面生图提示词。

### 默认模板

````text
你是书籍封面艺术总监。根据书籍信息与开篇摘要提炼题材、时代、地点和视觉意象；
最终只输出一段中文生图提示词，不要解释，不要 Markdown，
包含主体、环境、构图、色彩、光线、媒介风格与应避开的剧透。封面不需要任何文字。
````

