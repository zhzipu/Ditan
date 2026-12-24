package dev.tavern.nativechat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.*
import org.junit.Test

class ChatTextTest {
    @Test fun sixDialoguePairsAndNestedAction() {
        val source = "“*出发*” \"go\" «走» 「好」 『嗯』 ＂再见＂"
        val result = formatChatText(source,Color.Green)
        assertEquals(listOf("“出发”","\"go\"","«走»","「好」","『嗯』","＂再见＂"),
            result.spanStyles.filter { it.item.color == Color.Green }.map { result.text.substring(it.start,it.end) })
        assertEquals(Color.Green,result.spanStyles.last { 1 in it.start until it.end }.item.color)
        assertTrue(result.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
    }

    @Test fun markdownStylesInBothThemes() {
        val raw = "*动作* _叙述_ __重音__ ~~更正~~ user_id_key"
        val light = formatChatText(raw,Color.Green)
        val dark = formatChatText(raw,Color.Green,dark=true)
        for (render in listOf(light,dark)) {
            assertEquals("动作 叙述 重音 更正 user_id_key",render.text)
            val styles = render.spanStyles.map { it.item }
            assertEquals(FontWeight.Bold,styles[0].fontWeight)
            assertEquals(FontStyle.Italic,styles[1].fontStyle)
            assertEquals(styles[0].color,styles[1].color)
            assertNotEquals(styles[0].color,styles[2].color)
            assertEquals(TextDecoration.Underline,styles[2].textDecoration)
            assertEquals(TextDecoration.LineThrough,styles[3].textDecoration)
        }
        assertNotEquals(light.spanStyles.first().item.color,dark.spanStyles.first().item.color)
    }

    @Test fun literalCodeLinksAndQuotes() {
        val result = formatChatText("> **海**\n[资料](https://example.org/a_b) `*示例*「原样」`\n```text\n__标记__\n```",Color.Green)
        assertEquals("海\n资料 *示例*「原样」\n__标记__",result.text)
        val link = result.spanStyles.single { it.item.color == Color.Green }
        assertEquals("资料",result.text.substring(link.start,link.end))
        val mono = result.spanStyles.filter { it.item.fontFamily == FontFamily.Monospace }
        assertEquals(listOf("*示例*「原样」","__标记__"),mono.map { result.text.substring(it.start,it.end) })
        assertEquals(1,result.getStringAnnotations("quote-block",0,result.length).size)
    }

    @Test fun boldAndQuotesOverlap() {
        val accent = Color(0xff14685b)
        val message = formatChatText("🌊**海边**“**快看**，有船！” **\"真的？\"**", accent)
        assertEquals("🌊海边“快看，有船！” \"真的？\"", message.text)
        val bold = message.spanStyles.filter { it.item.fontWeight == FontWeight.Bold }
        val green = message.spanStyles.filter { it.item.color == accent }
        assertEquals(listOf("海边", "快看", "\"真的？\""), bold.map { message.text.substring(it.start,it.end) })
        assertEquals(listOf("“快看，有船！”", "\"真的？\""), green.map { message.text.substring(it.start,it.end) })
    }

    @Test fun incompleteMarkupRemainsReadable() {
        val raw = "*星 **** 她说：“**下次"
        val message = formatChatText(raw, Color.Green)
        assertEquals(raw, message.text)
        assertTrue(message.spanStyles.isEmpty())
    }

    @Test fun singleDoubleAndFullWidthStars() {
        val source = "*他抬头*，说：“**快看**，＊是灯塔＊！” ＊＊到了＊＊"
        val result = formatChatText(source, Color.Green)
        assertEquals("他抬头，说：“快看，是灯塔！” 到了", result.text)
        val bold = result.spanStyles.filter { it.item.fontWeight == FontWeight.Bold }
        assertEquals(listOf("他抬头","快看","是灯塔","到了"), bold.map { result.text.substring(it.start,it.end) })
        val quote = result.spanStyles.single { it.item.color == Color.Green }
        assertEquals("“快看，是灯塔！”", result.text.substring(quote.start, quote.end))
    }

    @Test fun mixedAndStreaming() {
        assertEquals("他起身走开", formatChatText("*他起身**走开*",Color.Green).text)
        assertEquals(" 他起身 ", formatChatText("* 他起身 *", Color.Green).text)
        assertEquals("一二三",formatChatText("*一***二***三*",Color.Green).text)
        assertEquals("一**二", formatChatText("*一***二",Color.Green).text)
        assertEquals("一二", formatChatText("*一***二**",Color.Green).text)
        assertEquals("他转过身来", formatChatText("*他**转过身**来*",Color.Green).text)
        assertEquals("2 * 3 * 4", formatChatText("2 * 3 * 4",Color.Green).text)
        assertEquals("* 一\n* 二", formatChatText("* 一\n* 二", Color.Green).text)
    }

    @Test fun multilineAndAdjacentMessages() {
        val result = formatChatText("**“一\n二”****三**\"四\"“五”", Color.Green)
        assertEquals("“一\n二”三\"四\"“五”", result.text)
        assertEquals(3, result.spanStyles.count { it.item.color == Color.Green })
        assertEquals(2, result.spanStyles.count { it.item.fontWeight == FontWeight.Bold })
    }
}
