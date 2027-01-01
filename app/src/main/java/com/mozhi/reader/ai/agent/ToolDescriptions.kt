package com.mozhi.reader.ai.agent

/** 工具说明的只读展示清单；实际 ToolSpec 仍是工具调用契约的唯一来源。 */
object ToolDescriptions {
    data class Entry(val name: String, val description: String)

    val entries: List<Entry> = listOf(
        Entry("get_reading_progress", "获取当前书籍信息、阅读统计（总字数、阅读天数与时长、全书进度）及已有笔记/批注/书签/剧情梗概概况；仅当用户询问阅读统计、书籍信息或已保存素材时调用。当前章节与可检索范围已在系统提示词中给出，为解释引文、概括章节或检索原文而确认范围时无需调用本工具。"),
        Entry("list_chapters", "列出书籍目录、卷部层级与章节号；不确定章节号或要按卷概括时先调用，防剧透开启时不会显示未读章节标题。"),
        Entry("list_annotations", "读取用户和 AI 伴读已有的划线批注；用户说‘我的划线’时 author=user，查看 AI 批注时 author=companion，不得把 AI 批注当作用户观点。讨论划线或新增批注前先调用，避免重复标注。"),
        Entry("list_notes", "列出本书已有笔记与剧情梗概，或按 note_id 分段读取全文；更新内容前先读取原文，用户手写内容只读。"),
        Entry("read_book_section", "读取用户指定的已读章节或章节范围原文。概括某章或某部分时使用；不确定章节号时先调用 list_chapters 核对，不要猜测。章节号从 1 开始，防剧透开启时当前章内容只返回到实际阅读位置。"),
        Entry("search_book", "在允许的阅读范围内用向量与 BM25 混合检索人物、场景、情节；支持自然语言、错名和同义改述。返回待核验的相关证据，不验证问题前提、不承诺穷举。纯数字、已知引文的精确定位和字面计数优先用 grep_book；明确章节概括用 read_book_section。省略章节参数即覆盖全部可检索范围，无需先调用 get_reading_progress。无候选不证明事实不存在，排名不是事实成立概率。"),
        Entry("grep_book", "在应用给定的阅读水位内逐章穷举字面串（非重叠、区分大小写、不跨章，章内保留换行）。用于出现几次、定位原文、列出匹配；不做错字/同义/语义匹配。完整扫描计数不受 max_samples 限制；partial 只提供下界。零命中不证明事件不存在，字面次数不等于人物出场或事件数量。翻页只使用最近一次成功结果返回的 next_cursor。"),
        Entry("count_mentions", "按章统计 1-6 个名字或关键词在已读正文中的出现次数（逐字、区分大小写、可给别名合并），用于画出场趋势等图表。只计字面出现，别名请放进同一项的 aliases；结果不等于出场次数或戏份。"),
        Entry("recall_memory", "检索你与用户过往交流沉淀下来的长期记忆。用户提到之前说过的话、个人偏好或约定时使用。"),
        Entry("create_chart", "把整理好的数据画成图表，显示在你的回复上方。适合出场趋势、情绪变化、阵营占比、人物关系、事件时间线等。数据必须来自工具结果或已读内容，不要编造数字。bar/line/radar/pie 用 labels + series；relation 用 nodes + edges；timeline 用 events。调用成功后用一两句话说明要点，不要再用文字表格重复数据。"),
        Entry("create_document", "把读书报告、章节总结、人物档案、金句摘录等成篇内容做成一份 Markdown 文件交给用户，聊天里显示为可预览、分享、保存的文件卡。用户要求「整理成文档/报告/导出/发我一份」时使用。写之前先用 get_reading_progress、list_annotations、list_notes、search_book 等取素材，只写用户已读范围内的内容，不要编造。"),
        Entry("add_annotation", "对用户已读原文添加一条可在正文段落讨论区看到的角色批注（划线样式承载语义）。quote 必须逐字复制自 read_book_section/search_book 或 grep_book 的 matched_text；grep 样本请同时传 source_ref 以唯一定位重复引文；用户未要求或没有值得补充的观点时不要擅自调用。"),
        Entry("write_note", "把用户明确要求保存的读书笔记写入本书笔记库。给出 note_id 时更新该条，否则新建；用户手写和其他角色的笔记不可改写。内容使用 Markdown；不要在用户没有要求保存时擅自调用。"),
        Entry("save_plot_summary", "保存或更新截至当前阅读进度的剧情梗概。梗概是滚动文档，默认覆盖当前角色最新一条；先用 list_notes 读回旧稿，只有 as_new=true 才新建。严禁写入未读剧情或改写用户手写内容。"),
        Entry("web_search", "搜索互联网以获取书外知识、近期事实和可引用来源。不要用它查询尚未阅读的书中后续剧情；需要核对本书已读内容时应使用 search_book。"),
        Entry("web_scrape", "抓取一个已知网址的网页正文。当搜索结果摘要不足以回答，或用户直接给出网址时使用；不要用它绕过书籍防剧透范围。"),
        Entry("generate_image", "调用用户分配的生图模型生成小说插图，并永久保存到本书插图廊。提示词必须遵守本轮阅读范围；系统会按当前后端自动改写提示词，NovelAI 使用 Danbooru tags。用户要求画面、插图或角色形象时调用；系统明确已开启自主生图时，也可根据对话主动为有画面感的场景或人物配图。"),
        Entry("synthesize_speech", "使用用户分配的 OpenAI 或 MiniMax TTS 模型合成语音。相同文本、模型、音色和参数会直接复用缓存。用户要求朗读、配音或有声片段时调用。"),
        Entry("find_books", "按书名、作者、标签或分组查找书库中的书。query 留空可分页浏览；先查真实 book_id 再读正文，不要猜编号。不会上传正文。"),
        Entry("propose_library_organization", "为用户准备书架标签/分组整理方案。先 find_books 查真实编号与现有标签。只生成预览，不实际修改；必须由用户在界面确认，不能宣称已整理完成。禁止删除书籍或改正文。每份最多20本。")
    )
}
