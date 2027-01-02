package dev.tavern.nativechat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

internal sealed interface CardBlock {
    data class Words(val text:AnnotatedString,val heading:Boolean=false):CardBlock
    data class Boxed(val title:String,val blocks:List<CardBlock>,val background:Color?=null):CardBlock
    data class Fold(val title:String,val open:Boolean,val blocks:List<CardBlock>):CardBlock
    data class Status(val fields:Map<String,String>):CardBlock
    data class Table(val rows:List<List<String>>):CardBlock
    data class Bar(val fraction:Float,val label:String):CardBlock
    data class Picture(val url:String,val host:String,val label:String):CardBlock
    data class Choice(val label:String):CardBlock
    data object Rule:CardBlock
}

/** Static projection only. Neither a DOM nor a script context is retained by the UI. */
internal object NativeCards {
    const val LIMIT=131072
    private val thought=Regex("""(?i)<\s*(/?)\s*(?:think(?:ing)?|think_nya~?|report_nya~?|analysis|cot|reasoning)\b[^>]*>""")
    private val fence=Regex("""(?i)\x60{3}\s*(html|css|javascript|js)\b([\s\S]*?)\x60{3}""")
    private val supported=Regex("""(?i)<(?:html|div|section|article|span|h[1-6]|p|hr|pre|br|b|i|em|strong|font|details|table|button|img|progress|meter|ul|ol|ttl|正文|璃|论坛|网聊内容|朋友圈标题|状态栏|状态面板|角色状态面板|CG|JG|GF)(?=[\s/>])""")
    private val custom=Regex("""<(/?)([\u4e00-\u9fff]{1,20})\s*>""")
    private val media=Regex("""<(CG|JG|GF|图片)\s+([^<>\r\n]{1,120})>""")
    private val mediaId=Regex("""[a-zA-Z0-9]{6}$""")
    private val hidden=Regex("""(?i)(?:^|;)\s*(?:display\s*:\s*none|visibility\s*:\s*hidden)\b""")
    private val space=Regex("""\n{3,}""")
    private val speaker=Regex("""(?m)^\[([^\]\r\n]{1,48})]""")
    private val defaultStyle=SpanStyle()
    private val ignored=setOf("script","style","iframe","svg","canvas","template","noscript",
        "object","embed","video","audio","input","textarea","title","updatevariable","variablecheck")
    private val tone=Regex("""(?i)^#([0-9a-f]{3}|[0-9a-f]{6})$""")
    private val inline=setOf("span","b","i","em","strong","u","s","del","a","font","small","label","mark","code")
    private val status=setOf("ttl","x-状态栏","x-状态面板","x-角色状态面板")
    private val post=setOf("x-热贴","x-推荐帖子","x-帖子")
    private val headings=setOf("h1","h2","h3","h4","h5","h6","x-朋友圈标题","x-广场标题")

    fun withoutThoughts(raw:String):String {
        if('<' !in raw)return raw
        var pos=0
        var depth=0
        val out=StringBuilder()
        for(m in thought.findAll(raw)) {
            if(depth==0)out.append(raw,pos,m.range.first)
            if(m.groupValues[1].isEmpty())depth++ else if(depth>0)depth-- else out.clear()
            pos=m.range.last+1
        }
        if(depth==0)out.append(raw,pos,raw.length)
        return out.toString()
    }

    fun parse(raw:String,images:Map<String,String> = emptyMap()):List<CardBlock>? {
        if(raw.length>LIMIT || !supported.containsMatchIn(raw) || raw.count{it=='<'}>1400)return null
        val body=fence.replace(withoutThoughts(raw)) {
            if(it.groupValues[1].equals("html",true))it.groupValues[2] else ""
        }
        // HTML parsers treat non-ASCII start tags as text. Give those tags a valid prefix.
        val tagged=custom.replace(body) { "<"+it.groupValues[1]+"x-"+it.groupValues[2]+">" }
        val source=media.replace(tagged) {
            val value=it.groupValues[2].trim()
            val id=mediaId.find(value)?.value.orEmpty()
            val template=images[it.groupValues[1]]
            val label=value.removeSuffix(id).trim().filter { c -> c.isLetterOrDigit() }.ifBlank{"插图"}
            if(template!=null && id.isNotBlank())"""<img alt="$label" src="${template.replace("$1",id)}">"""
            else "〔$label〕"
        }
        if(source.length>LIMIT)return null
        val root=Jsoup.parseBodyFragment(source).body()
        val elements=root.allElements
        if(elements.size>800 || elements.any { it.parents().size>24 })return null
        elements.filter { it.normalName() in ignored ||
            it.hasAttr("hidden") || it.attr("aria-hidden")=="true" || hidden.containsMatchIn(it.attr("style"))
        }.forEach { it.remove() }
        val parser=Builder()
        return parser.read(root).takeIf { parser.count<=220 && it.isNotEmpty() }
    }

    private fun color(raw:String?):Color? {
        val hex=raw?.let{tone.matchEntire(it)}?.groupValues?.get(1) ?: return null
        val rgb=if(hex.length==3)hex.map{"$it$it"}.joinToString("") else hex
        return Color(0xff000000L+rgb.toLong(16))
    }

    private class Builder {
        var count=0
        fun read(root:Element,base:SpanStyle=SpanStyle()):List<CardBlock> {
            val blocks=mutableListOf<CardBlock>()
            var line=AnnotatedString.Builder()
            fun add(block:CardBlock) {
                count++
                blocks.add(block)
            }
            fun flush(heading:Boolean=false) {
                val text=line.toAnnotatedString()
                line=AnnotatedString.Builder()
                if(text.isNotBlank())add(CardBlock.Words(text.subSequence(text.indexOfFirst{!it.isWhitespace()},
                    text.indexOfLast{!it.isWhitespace()}+1),heading))
            }
            fun visit(parent:Element,style:SpanStyle) {
                fun appendText(content:String) {
                    if(content.isEmpty())return
                    if(style!=defaultStyle)line.pushStyle(style)
                    if(parent.normalName()=="x-网聊内容") {
                        var cursor=0
                        for(match in speaker.findAll(content)) {
                            line.append(content.substring(cursor,match.range.first))
                            line.pushStyle(SpanStyle(fontWeight=FontWeight.Bold))
                            line.append(match.groupValues[1]+"  ")
                            line.pop()
                            cursor=match.range.last+1
                        }
                        line.append(content.substring(cursor))
                    } else line.append(content)
                    if(style!=defaultStyle)line.pop()
                }
                for(node in parent.childNodes()) {
                    if(count>220)return
                    if(node is TextNode) {
                        val content=node.wholeText.replace("\r","").replace(space,"\n\n")
                        var offset=0
                        if("![" in content && parent.closest("pre, code")==null) {
                            for(pic in markdownPictures(content)) {
                                appendText(content.substring(offset,pic.start))
                                flush()
                                add(pic.image)
                                offset=pic.end
                            }
                        }
                        appendText(content.substring(offset))
                        continue
                    }
                    if(node !is Element)continue
                    val tag=node.normalName()
                    val css=node.attr("style").split(';').associate {
                        it.substringBefore(':').trim().lowercase() to it.substringAfter(':',"").trim()
                    }
                    val next=style.merge(SpanStyle(
                        color=color(css["color"] ?: node.attr("color")) ?: Color.Unspecified,
                        fontWeight=if(tag in setOf("b","strong") || css["font-weight"] in setOf("bold","600","700","800","900")) FontWeight.Bold else null,
                        fontStyle=if(tag=="i" || tag=="em" || css["font-style"]=="italic") FontStyle.Italic else null,
                        textDecoration=when(tag){"u"->TextDecoration.Underline;"s","del"->TextDecoration.LineThrough;else->null}
                    ))
                    if(tag=="br"){line.append("\n");continue}
                    if(tag in inline){visit(node,next);continue}
                    flush()
                    when(tag) {
                        in headings -> { visit(node,next);flush(true) }
                        "hr" -> add(CardBlock.Rule)
                        "details" -> {
                            val summary=node.children().firstOrNull{it.normalName()=="summary"}
                            val label=summary?.text().orEmpty().ifBlank{"展开详情"}
                            summary?.remove()
                            add(CardBlock.Fold(label,node.hasAttr("open"),read(node,next)))
                        }
                        "progress","meter" -> {
                            val min=if(tag=="meter")node.attr("min").toFloatOrNull() ?: 0f else 0f
                            val max=node.attr("max").toFloatOrNull() ?: 1f
                            val value=node.attr("value").toFloatOrNull() ?: 0f
                            val ratio=(value-min)/(max-min)
                            if(max>min && ratio.isFinite())add(CardBlock.Bar(ratio.coerceIn(0f,1f),node.text()))
                        }
                        "table" -> {
                            val rows=node.select("tr").map { tr->tr.children().filter{it.normalName() in setOf("td","th")}.map{it.text()} }.filter{it.isNotEmpty()}
                            if(rows.isNotEmpty() && rows.size<=32 && rows.all{it.size<=8})add(CardBlock.Table(rows))
                            else { line.append(node.text());flush() }
                        }
                        "img" -> {
                            val alt=node.attr("alt").take(80)
                            val image=chatPicture(node.attr("src"),alt)
                            if(image!=null)add(image)
                            else if(alt.isNotEmpty()){line.append(alt);flush()}
                        }
                        "button" -> if(!node.hasAttr("disabled") && node.text().length in 1..180)add(CardBlock.Choice(node.text()))
                        in status -> {
                            val fields=node.children().associate { it.normalName().removePrefix("x-") to it.text() }
                            if(fields.isNotEmpty() && fields.size<=40 && node.children().all{it.normalName().startsWith("x-") || it.normalName()=="bgm"}) {
                                if(fields.any{it.key!="bgm" && it.value.isNotBlank()}) add(CardBlock.Status(fields))
                            } else visit(node,next)
                        }
                        in post -> {
                            val title=node.children().firstOrNull{it.normalName().endsWith("标题")}
                            val label=title?.text().orEmpty().ifBlank{"帖子"}
                            title?.remove()
                            add(CardBlock.Fold(label,false,read(node,next)))
                        }
                        "x-论坛","x-网聊内容","x-朋友圈内容","x-璃","x-广场" -> {
                            val title=when(tag){"x-论坛"->"论坛";"x-网聊内容"->"群聊";"x-朋友圈内容"->"";"x-璃"->"月见璃";else->"广场"}
                            add(CardBlock.Boxed(title,read(node,next)))
                        }
                        else -> {
                            val bg=color(css["background-color"] ?: css["background"])
                            if(bg!=null || tag=="blockquote")add(CardBlock.Boxed("",read(node,next),bg))
                            else {
                                when(tag) {
                                    "li"->line.append("•  ")
                                    "x-评论"->line.append("评论  ")
                                    "x-回复"->line.append("回复  ")
                                    "x-点赞"->line.append("赞  ")
                                }
                                visit(node,next)
                                flush()
                            }
                        }
                    }
                }
            }
            visit(root,base)
            flush()
            return blocks
        }
    }
}
