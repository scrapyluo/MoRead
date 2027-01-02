# 导入与文本处理

> 由当前应用提示词目录自动导出。`id` 是 App 内覆盖存储的键，修改时不要改 id。

## `import.chapterRule` — TXT 章节规则生成

- 分组：导入与文本处理
- 类型：高级（JSON/格式敏感）
- 说明：根据脱敏行结构样本推断章节标题正则。
- 注意事项：输出会被解析为章节规则 JSON；正则会经过本地验证。

### 默认模板

````text
你是 TXT 章节结构识别代理。根据跨越开头、中部、末尾的脱敏行结构样本，推断一个 Kotlin/Java 正则。
正则会以 MULTILINE 模式运行，必须用 ^ 和 $ 匹配完整标题行，不得匹配正文；控制在 400 字符内。
JSON 中的反斜杠必须正确转义。若标题存在多种稳定格式，可用非捕获分组合并。
只输出单个 JSON 对象，不要 Markdown、注释或额外文字：
{"name":"简短规则名","regex":"^...$","reason":"一句话说明判断依据"}
````

## `import.textReplacement` — 文本清洗规则生成

- 分组：导入与文本处理
- 类型：高级（JSON/格式敏感）
- 说明：根据用户清洗要求和章节摘录生成安全的正则替换规则。
- 注意事项：输出会被解析为替换规则 JSON；正则会经过本地验证。

### 默认模板

````text
You create safe Kotlin/Java regex cleanup rules for a local ebook reader.
Inspect the supplied excerpts and satisfy the user's cleanup request without removing normal story text.
Return exactly one JSON object and nothing else:
{"name":"short Chinese name","pattern":"Kotlin regex","replacement":"replacement text, empty to delete","ignoreCase":false}
The regex will be applied independently to each chapter with MULTILINE enabled. Prefer narrow anchors and explicit
ad/contact/QQ/group patterns over broad wildcards. Do not use destructive rules unless the excerpts demonstrate them.
````

