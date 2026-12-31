package com.mozhi.reader.feature.reader

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.printToString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mozhi.reader.core.datastore.ReaderSettings
import com.mozhi.reader.ui.theme.MoReadTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 伴读回答里的 Markdown 表格不能把单元格截成「谨慎、理性、服…」，也不能在窄屏上
 * 靠横向滚动把整列藏起来：长单元格与长表头都要在列宽内换行，常见两列表格完整落在
 * 正文列内。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AiRichTextTableTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var root: View
    private var density: Density? = null

    private val longCell = "谨慎、理性、服从规则，习惯把风险降到最低"
    private val longHeader = "心理层次与具体表现方式说明"
    private val secondHeader = "典型表现与背后原因"

    private val twoColumnTable = """
        | $longHeader | $secondHeader |
        | --- | --- |
        | 意识人格 | $longCell |
        | 潜意识内容 | 被压抑的自由、创造力和冒险精神 |
        | 投射对象 | 那个自由奔放的人 |
        | 投射的结果 | 认为对方拥有使自己变得完整的神奇魅力 |
    """.trimIndent()

    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi")
    fun narrowCompanionTableWrapsInsteadOfScrollingOrEllipsizing() {
        show { AiRichText(twoColumnTable, readerPalette(ReaderSettings(), false)) }

        // 360dp 手机书内伴读的正文列宽只有 288dp：旧默认 2×160dp 会横向滚动、整列被裁；
        // 旧单元格 maxLines = 1 会把长句变成「…」。现在整张表落在正文列内，没有横向滚动。
        compose.onNode(hasScrollAction(), useUnmergedTree = true).assertDoesNotExist()

        val header = textLayout(longHeader)
        assertEquals(longHeader, header.layoutInput.text.text.trim())
        assertFalse("换行表头被裁掉", header.hasVisualOverflow)
        assertTrue("长表头应在列宽内换行", header.lineCount > 1)

        val cell = textLayout(longCell)
        assertEquals(longCell, cell.layoutInput.text.text.trim())
        assertFalse("长单元格被省略号截断", cell.hasVisualOverflow)
        assertTrue("长单元格应在列宽内换行", cell.lineCount > 1)

        assertInsideContentColumn(longHeader)
        assertInsideContentColumn(longCell)
        assertInsideContentColumn("被压抑的自由、创造力和冒险精神")
        capture("companion-table-wrap.png")
    }

    @Test
    fun oddWidthHeaderWrapsWithoutClipping() {
        // 347dp 奇数宽度 + 恰好卡在换行边界的表头：库的 MarkdownTableHeader 用
        // height(IntrinsicSize.Max)，权重列固有宽度取整（174 vs 实际 173px）会少算一行，
        // 表头最后一行被裁掉。表头必须走普通 Row 才能按实际测量长高。
        val header = "谨慎、理性、服从规则、习惯把风险降到最低"
        val table = """
            | $header | 具体表现 |
            | --- | --- |
            | 意识人格 | $longCell |
        """.trimIndent()
        show(contentWidth = 347.dp) { AiRichText(table, readerPalette(ReaderSettings(), false)) }

        val layout = textLayout(header)
        assertFalse("换行表头被裁掉", layout.hasVisualOverflow)
        assertTrue("长表头应在列宽内换行", layout.lineCount > 1)
        capture("companion-table-header-wrap.png")
    }

    @Test
    fun manyColumnTableKeepsReadableColumnWidthAndStillWraps() {
        val wide = """
            | 层面 | 含义 | 具体表现 | 备注 | 补充 |
            | --- | --- | --- | --- | --- |
            | 人格 | 日常意识 | $longCell | 甲 | 丙 |
            | 阴影 | 被压抑的部分 | 被压抑的自由、创造力和冒险精神 | 乙 | 丁 |
        """.trimIndent()
        show { AiRichText(wide, readerPalette(ReaderSettings(), false)) }

        // 列多到放不下时保留横向滚动，但每列仍有最小可读宽度（80dp 列宽 − 两侧 10dp 内边距）。
        compose.onNode(hasScrollAction(), useUnmergedTree = true).assertExists()

        val cell = textLayout(longCell)
        assertFalse("宽表单元格同样不能截断", cell.hasVisualOverflow)
        assertTrue("宽表单元格应在列宽内换行", cell.lineCount > 1)

        val width = compose.onNodeWithText(longCell, substring = true, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.width
        assertTrue("单元格被挤得过窄: ${width}px", width >= with(density!!) { 60.dp.toPx() })
        capture("companion-table-wide.png")
    }

    @Test
    fun noteDialogMarkdownUsesTheSameWrappingTable() {
        // 读书笔记弹窗（BookDetailScreen）走 AiMarkdown：默认 M3 配色，但表格同样是换行配置。
        show { AiMarkdown(twoColumnTable) }

        compose.onNode(hasScrollAction(), useUnmergedTree = true).assertDoesNotExist()
        val cell = textLayout(longCell)
        assertFalse("笔记弹窗的表格单元格被截断", cell.hasVisualOverflow)
        assertTrue("笔记弹窗的表格单元格应在列宽内换行", cell.lineCount > 1)

        val header = textLayout(longHeader)
        assertFalse("笔记弹窗的表头被截断", header.hasVisualOverflow)
        assertTrue("笔记弹窗的长表头应在列宽内换行", header.lineCount > 1)
        capture("note-table-wrap.png")
    }

    @Test
    fun unbreakableTokenAndInlineCodeStillWrap() {
        val token = "https://example.com/" + "a".repeat(64)
        val identifier = "very_long_identifier_without_any_break_opportunity_" + "x".repeat(30)
        val table = """
            | 项目 | 内容 |
            | --- | --- |
            | 链接 | $token |
            | 代码 | `$identifier` |
        """.trimIndent()
        show { AiRichText(table, readerPalette(ReaderSettings(), false)) }

        listOf(token, identifier).forEach { text ->
            val layout = textLayout(text)
            assertFalse("长串被裁掉", layout.hasVisualOverflow)
        }
        capture("companion-table-long-token.png")
    }

    private fun textLayout(text: String): TextLayoutResult {
        compose.waitForIdle()
        val layouts = mutableListOf<TextLayoutResult>()
        runCatching {
            compose.onNodeWithText(text, substring = true, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        }.onFailure {
            throw AssertionError(
                "找不到文本节点「$text」，语义树：\n" + compose.onRoot(useUnmergedTree = true).printToString(),
                it
            )
        }
        return layouts.single()
    }

    /** 正文列 = 屏幕两侧 16dp + 头像栏 40dp，与书内伴读手机端一致（ReaderCompanion / CompanionChatScreen）。 */
    private fun assertInsideContentColumn(text: String) {
        val bounds = compose.onNodeWithText(text, substring = true, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val d = density!!
        val left = with(d) { 56.dp.toPx() }
        val right = root.width - with(d) { 16.dp.toPx() }
        assertTrue("「$text」左侧超出正文列: ${bounds.left}", bounds.left >= left - 1f)
        assertTrue("「$text」右侧超出正文列: ${bounds.right}", bounds.right <= right + 1f)
    }

    private fun show(contentWidth: Dp? = null, content: @Composable () -> Unit) {
        compose.setContent {
            val view = LocalView.current
            val d = LocalDensity.current
            SideEffect {
                root = view.rootView
                density = d
            }
            MoReadTheme {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                    if (contentWidth != null) {
                        Column(Modifier.width(contentWidth)) { content() }
                    } else {
                        Column(Modifier.fillMaxWidth().padding(start = 40.dp)) { content() }
                    }
                }
            }
        }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        compose.runOnIdle {
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            root.draw(canvas)
            val file = File("build/reports/ui-qa/$name").apply { parentFile.mkdirs() }
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
