package dev.tavern.nativechat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun chatText(source: String, accent: Color = Pine, dark: Boolean = LocalDark.current): AnnotatedString {
    return remember(source, accent, dark) { formatChatText(source, accent, dark) }
}

@Composable
internal fun ChatMessage(source:String,modifier:Modifier) {
    val pictures=remember(source){markdownPictures(source)}
    if(pictures.isEmpty()) {
        MessageText(source,modifier)
        return
    }
    Column(modifier,verticalArrangement=Arrangement.spacedBy(8.dp)) {
        var offset=0
        for(pic in pictures) {
            val before=source.substring(offset,pic.start).trimEnd('\r','\n')
            if(before.isNotBlank())MessageText(before.trimStart('\r','\n'))
            CardPicture(pic.image)
            offset=pic.end
        }
        val after=source.substring(offset).trimStart('\r','\n')
        if(after.isNotBlank())MessageText(after)
    }
}

@Composable
internal fun MessageText(source: String, modifier: Modifier = Modifier, color: Color = Ink,
                         fontSize: TextUnit = 16.sp, lineHeight: TextUnit = 27.sp) {
    val text = chatText(source)
    val blocks = remember(text) { text.getStringAnnotations("quote-block", 0, text.length) }
    if (blocks.isEmpty()) {
        Text(text, modifier, color = color, fontSize = fontSize, lineHeight = lineHeight)
        return
    }
    val accent = Pine
    Column(modifier) {
        var cursor = 0
        for (block in blocks) {
            if (cursor < block.start - 1) {
                Text(text.subSequence(cursor, block.start - 1), color = color, fontSize = fontSize, lineHeight = lineHeight)
            }
            Text(text.subSequence(block.start, block.end), Modifier.fillMaxWidth().padding(vertical = 4.dp)
                .drawBehind {
                    drawRect(accent.copy(alpha = .08f))
                    drawRect(accent, size = Size(3.dp.toPx(), size.height))
                }.padding(horizontal = 12.dp, vertical = 6.dp),
                color = color, fontSize = fontSize, lineHeight = lineHeight)
            cursor = block.end + 1
        }
        if (cursor < text.length) {
            Text(text.subSequence(cursor, text.length), color = color, fontSize = fontSize, lineHeight = lineHeight)
        }
    }
}

private const val leftQuotes = "“\"«「『＂"
private const val rightQuotes = "”\"»」』＂"
private val literalPattern = Regex("""(`{3}|~{3})([\s\S]*?)\1|(`{1,2})([^`\n]+?)\3|(?<!!)\[([^\]\n]+)]\(https?://[^\s)]+\)|https?://[^\s<>"“”「」『』«»＂，。！？、`*]+""", RegexOption.IGNORE_CASE)

internal fun formatChatText(source: String, accent: Color, dark: Boolean = false): AnnotatedString = buildAnnotatedString {
    val emphasis = if (dark) Color(0xffbdc7c5) else Color(0xff536460)
    val underline = accent
    val dialogue = SpanStyle(color = accent)
    val code = SpanStyle(color = Color(0xffeef5f3), background = Color(0xff263432), fontFamily = FontFamily.Monospace)
    val quoteOpen = IntArray(leftQuotes.length) { -1 }
    val quotes = mutableListOf<IntRange>()
    val literals = mutableListOf<IntRange>()
    val links = mutableListOf<IntRange>()
    val blocks = mutableListOf<IntRange>()
    var blockStart = -1

    // Hide code and URLs from delimiter matching without changing input offsets.
    val tokens = literalPattern.findAll(source).associateBy { it.range.first }
    val masked = if (tokens.isEmpty()) source else source.toCharArray().apply {
        for (token in tokens.values) fill('x', token.range.first, token.range.last + 1)
    }.concatToString()
    val marks = pairedStars(masked)
    val other = otherMarkers(masked)
    val stars = IntArray(4)
    val underscores = IntArray(4)
    var strike = 0
    var i = 0
    while (i < source.length) {
        val token = tokens[i]
        if (token != null) {
            val start = length
            val fenced = token.groups[2]?.value
            val inline = token.groups[4]?.value
            if (fenced != null || inline != null) {
                val body = if (fenced == null) inline.orEmpty() else {
                    val first = fenced.substringBefore('\n')
                    val content = if ('\n' in fenced && first.all { it.isLetterOrDigit() || it in "_+-#\r" })
                        fenced.substringAfter('\n') else fenced
                    content.removeSuffix("\n").removeSuffix("\r")
                }
                append(body)
                literals.add(start until length)
            } else {
                append(token.groups[5]?.value ?: token.value)
                links.add(start until length)
            }
            i = token.range.last + 1
            continue
        }
        val ch = source[i]
        if (ch == '>' && (i == 0 || source[i-1] == '\n') && source.getOrNull(i+1) == ' ') {
            blockStart = length
            i += 2
            continue
        }
        if (ch == '\n' && blockStart >= 0) {
            blocks.add(blockStart until length)
            blockStart = -1
        }
        val marker = (marks?.get(i)?.toInt() ?: 0) + (other?.get(i)?.toInt() ?: 0)
        if (marker != 0) {
            val width = kotlin.math.abs(marker)
            when (ch) {
                '_' -> if (marker > 0) underscores[width] = length else {
                    val style = if (width == 1) SpanStyle(color = emphasis, fontStyle = FontStyle.Italic)
                        else SpanStyle(color = underline, textDecoration = TextDecoration.Underline)
                    addStyle(style, underscores[width], length)
                }
                '~' -> if (marker > 0) strike = length else {
                    addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), strike, length)
                }
                else -> if (marker > 0) stars[width] = length else {
                    val style = SpanStyle(color = if (width == 2) Color.Unspecified else emphasis,
                        fontWeight = FontWeight.Bold, fontStyle = if (width == 3) FontStyle.Italic else null)
                    addStyle(style, stars[width], length)
                }
            }
            i += width
            continue
        }
        val close = rightQuotes.indexOf(ch)
        val open = leftQuotes.indexOf(ch)
        if (close >= 0 && quoteOpen[close] >= 0) {
            quotes.add(quoteOpen[close]..length)
            quoteOpen[close] = -1
        } else if (open >= 0 && quoteOpen[open] < 0) quoteOpen[open] = length
        append(ch)
        i++
    }
    if (blockStart >= 0) blocks.add(blockStart until length)
    var index = 0
    while (index < blocks.size) {
        val start = blocks[index].first
        var end = blocks[index++].last + 1
        while (index < blocks.size && blocks[index].first == end + 1) end = blocks[index++].last + 1
        if (end > start) addStringAnnotation("quote-block", "", start, end)
    }
    // Quoted actions inherit the dialogue color. Literal code always wins.
    for (range in quotes) addStyle(dialogue, range.first, range.last + 1)
    for (range in links) addStyle(dialogue, range.first, range.last + 1)
    for (range in literals) addStyle(code, range.first, range.last + 1)
}

private fun otherMarkers(text: String): ByteArray? {
    var i = text.indexOfFirst { it == '_' || it == '~' }
    if (i < 0) return null
    val markers = ByteArray(text.length)
    val pending = IntArray(5) { -1 }
    fun Char?.word() = this != null && (this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9')
    while (i < text.length) {
        val ch = text[i]
        if (ch != '_' && ch != '~') { i++; continue }
        var end = i + 1
        while (end < text.length && text[end] == ch) end++
        val width = end - i
        if ((ch == '_' && width <= 3) || (ch == '~' && width == 2)) {
            val key = if (ch == '~') 4 else width
            val start = pending[key]
            if (start >= 0 && (ch != '_' || !text.getOrNull(end).word())) {
                markers[start] = width.toByte()
                markers[i] = (-width).toByte()
                pending[key] = -1
            } else if (start < 0 && (ch != '_' || !text.getOrNull(i-1).word()) &&
                text.getOrNull(end)?.isWhitespace() == false) pending[key] = i
        }
        i = end
    }
    return markers
}

// Mark only completed pairs. Positive widths open bold, negative widths close it.
// Keeping the two widths separate prevents a single star from consuming half of **.
private fun pairedStars(text: String): ByteArray? {
    var i = text.indexOfFirst { it == '*' || it == '＊' }
    if (i < 0) return null
    val marks = ByteArray(text.length)
    val open = IntArray(4) { -1 }
    while (i < text.length) {
        val ch = text[i]
        if (ch != '*' && ch != '＊') {
            i++
            continue
        }
        var end = i + 1
        while (end < text.length && text[end] == ch) end++
        val count = end - i
        // Runs like **a****b** and *a***b** close one phrase and open the next.
        val width = when {
            count in 3..4 && open[2] >= 0 -> 2
            count == 3 && open[1] >= 0 -> 1
            count in 1..3 -> count
            else -> { i = end; continue }
        }
        val start = open[width]
        if (start >= 0) {
            // A lone ** inside a pair of single stars can be the boundary in *a**b*.
            if (width == 1 && open[2] > start) {
                marks[open[2]] = -1
                marks[open[2] + 1] = 1
                open[2] = -1
            }
            marks[start] = width.toByte()
            marks[i] = (-width).toByte()
            open[width] = -1
            if (count > width) open[count - width] = i + width
        } else if (width > 1 || canOpenSingle(text, i)) {
            open[width] = i
        }
        i = end
    }
    return marks
}

private fun canOpenSingle(text: String, start: Int): Boolean {
    if (start + 1 == text.length) return false
    if (!text[start + 1].isWhitespace()) return true
    // Accept * action * but keep spaced multiplication and separate list items literal.
    if (start > 0 && text[start-1].isWhitespace() && text[start-1] != '\n') return false
    var content = false
    for (i in start + 1 until text.length) {
        when (text[i]) {
            '\n', '\r' -> return false
            '*', '＊' -> return content
            else -> if (!text[i].isWhitespace()) content = true
        }
    }
    return false
}
