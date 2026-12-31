package dev.tavern.nativechat

// A blank label is used only for the browser's short, plain-text preview fragments.
// Keep sections separate even when two speakers or fields have identical source text.
internal data class TranslationBlock(val label:String,val source:String,val insideHtmlFence:Boolean=false,
    val partOfLongSection:Boolean=false,val previewTitle:Boolean=false) {
    val isName get()=previewTitle || label.startsWith(CardPart.NAME.label)
}

// Card titles can contain edition numbers, perspective labels and protected markup.
// Check the visible name only, including mixed results like "Alice（爱丽丝）".
private val titleMetadata by lazy {
    Regex("""(?i)(?<![a-z0-9])(?:v\d+(?:\.\d+)*|(?:any|male|female|fem)?pov|rpg|nsfw|sfw)(?![a-z0-9])""")
}
internal const val CHINESE_NAME_REQUIRED="角色姓名须使用中文汉字，请采用通行译名或音译，不附外文原名"
internal fun validCharacterName(target:String,source:String,value:String):Boolean {
    if(!target.startsWith("zh",true))return true
    fun visible(text:String)=TranslationBlock("",text).safeContext().replace(titleMetadata,"")
    val name=visible(value)
    var han=false
    var index=0
    while(index<name.length) {
        val cp=name.codePointAt(index)
        if(Character.isIdeographic(cp))han=true
        else if(Character.isLetter(cp))return false
        index+=Character.charCount(cp)
    }
    return han || visible(source).none(Char::isLetter)
}

internal const val BLOCK_LIMIT=2600
internal const val AGENT_LIMIT=1050
private val lineBreak by lazy { Regex("""\r\n?|\n""") }
private val listMarker by lazy { Regex("""(?m)^[ \t]*(?:[-+]|\d+[.)])(?=[ \t])""") }

// Inspect the original and the model output with the same scanner. It never substitutes
// names or removes markup from a block sent for translation.
private fun protectedRanges(text:String,insideHtmlFence:Boolean=false):List<IntRange> = buildList {
    var offset=0
    var htmlEnd=if(insideHtmlFence)text.indexOf("```") else -1
    while(offset<text.length) {
        val match=structure.find(text,offset) ?: break
        val start=match.range.first
        offset=match.range.last+1
        when {
            start==htmlEnd -> { offset=start+3;htmlEnd=-1 }
            match.value=="{{" -> offset=endMacro(text,offset)
            match.value.startsWith("```html",true) -> {
                htmlEnd=if(match.value.endsWith("```"))offset-3 else -1
                offset=start+7
            }
        }
        add(start until offset)
    }
}

// Only these source ranges are editable by the card-filling tool. Keep even the
// indentation and list prefixes outside the model's output.
internal fun TranslationBlock.editableRanges():List<IntRange> = buildList {
    val fixed=protectedRanges(source,insideHtmlFence)+listMarker.findAll(source).map { it.range }
    var start=0
    fun prose(end:Int) {
        if(start>=end)return
        val raw=source.substring(start,end)
        val text=raw.trim()
        if(text.any(Char::isLetter)) {
            val from=start+raw.indexOf(text)
            add(from until from+text.length)
        }
    }
    for(span in fixed.sortedBy { it.first }) {
        prose(span.first)
        start=maxOf(start,span.last+1)
    }
    prose(source.length)
}

private fun visibleText(text:String,ranges:List<IntRange>)=buildString {
    var offset=0
    for(span in ranges) {
        append(text,offset,span.first)
        append(' ')
        offset=span.last+1
    }
    append(text,offset,text.length)
}

internal data class PassagePrefix(val offset:Int,val text:String)

// Only a complete source line whose translated layout and markup agree can become a
// checkpoint. Never infer an offset from the relative lengths of two languages.
internal fun TranslationBlock.completedPrefix(streamed:String,names:Map<String,String>):PassagePrefix? {
    if(insideHtmlFence || "```" in source || "---NAMES---" in streamed)return null
    val reply=streamed.trimStart()
    val start=source.indexOfFirst { !it.isWhitespace() }
    if(start<0 || reply.startsWith("<think>"))return null
    val ends=lineBreak.findAll(source,start).toList()
    val lines=lineBreak.findAll(reply).toList()
    val count=minOf(ends.size,lines.size)
    if(count==0)return null
    val spans=protectedRanges(source)
    for(i in count-1 downTo maxOf(0,count-4)) {
        val end=ends[i].range.last+1
        if(source.substring(end).isBlank() || spans.any { it.first<end && it.last>=end })continue
        val block=copy(source=source.take(end))
        val text=block.restoreLayout(reply.take(lines[i].range.last+1)) ?: continue
        if(block.problem(text,names)==null)return PassagePrefix(end,text)
    }
    return null
}

// Prefer whole sections. Only an oversized section needs a paragraph/line/word boundary.
// Never split a nested macro, HTML tag, surrogate pair or an executable code block.
internal fun cardBlocks(label:String,text:String,limit:Int=BLOCK_LIMIT,insideHtml:Boolean=false):List<TranslationBlock> {
    if(text.length<=limit)return listOf(TranslationBlock(label,text,insideHtml))
    val ranges=protectedRanges(text,insideHtml)
    val chunks=mutableListOf<TranslationBlock>()
    var start=0
    var span=0
    var inHtml=insideHtml
    while(start<text.length) {
        val insideHtmlFence=inHtml
        var end=minOf(start+limit,text.length)
        if(end<text.length) {
            val part=text.substring(start,end)
            val boundary=listOf("\r\n\r\n","\n\n","\n","。",". "," ").firstNotNullOfOrNull { separator->
                part.lastIndexOf(separator).takeIf { it>=limit/2 }?.plus(separator.length)
            }
            if(boundary!=null)end=start+boundary
            if(text[end-1].isHighSurrogate() || text[end-1]=='\r' && text[end]=='\n')end--
            while(span<ranges.size && ranges[span].last<end) {
                // A closing HTML fence in the next chunk must not consume the prose after it.
                val range=ranges[span++]
                if(text.startsWith("```",range.first))
                    inHtml=text.startsWith("```html",range.first,true)
            }
            val crossing=ranges.getOrNull(span)
            if(crossing!=null && crossing.first<end)end=if(crossing.first>start)crossing.first else crossing.last+1
        }
        chunks.add(TranslationBlock("$label · 第 ${chunks.size+1} 段",text.substring(start,end),insideHtmlFence,true))
        start=end
    }
    return chunks
}

// Keep the original keys for existing drafts. Subdivide only the work still owed
// on a block, with a tighter budget for fields containing many editable spans.
internal fun TranslationBlock.agentPieces():List<TranslationBlock> {
    if(source.length<=600)return listOf(this)
    val limit=if(editableRanges().size>10)600 else AGENT_LIMIT
    if(source.length<=limit)return listOf(this)
    val pieces=cardBlocks("$label · 小段",source,limit,insideHtmlFence)
    return if(pieces.size>1)pieces else listOf(this)
}

internal fun TranslationBlock.needsTranslation()=label.isEmpty() ||
    visibleText(source,protectedRanges(source,insideHtmlFence)).any(Char::isLetter)

// Restore indentation and original line endings, even if the model normalized CRLF.
// Changes to the actual number of lines or empty paragraphs require a new translation.
internal fun TranslationBlock.restoreLayout(value:String):String? {
    val lines=value.trim().lines()
    val original=source.trim()
    if(lines.size!=lineBreak.findAll(original).count()+1)return null
    val breaks=lineBreak.findAll(original).iterator()
    return buildString {
        append(source.takeWhile(Char::isWhitespace))
        original.lines().forEachIndexed { index,line->
            val translated=lines[index].trim()
            if(line.isBlank()!=translated.isEmpty())return null
            append(line.takeWhile(Char::isWhitespace))
            if(translated.isNotEmpty()) {
                append(translated)
                append(line.takeLastWhile(Char::isWhitespace))
            }
            if(breaks.hasNext())append(breaks.next().value)
        }
        append(source.takeLastWhile(Char::isWhitespace))
    }
}

internal fun TranslationBlock.problem(value:String,glossary:Map<String,String>):String? {
    if(value.any { it.isISOControl() && it !in "\t\r\n" })return "译文包含异常控制字符"
    val before=protectedRanges(source,insideHtmlFence)
    val after=protectedRanges(value,insideHtmlFence)
    fun tokens(s:String,ranges:List<IntRange>)=ranges.map { s.substring(it) }
    val expected=tokens(source,before)
    val actual=tokens(value,after)
    // Added localized quotation marks are allowed. Existing decorative brackets stay intact.
    fun isQuote(s:String)=s.length==1 && s[0] in "「」『』《》〈〉【】〔〕"
    val required=expected.filterNot(::isQuote)
    val returned=actual.filterNot(::isQuote)
    if(required!=returned) {
        val index=required.indices.firstOrNull { required[it]!=returned.getOrNull(it) } ?: required.size
        val token=required.getOrNull(index) ?: returned[index]
        return when {
            token.startsWith("{") || token.startsWith("\${")->"变量或宏命令被改动，请逐字保留原有变量和嵌套宏"
            token.startsWith("<") || token.startsWith("`")->"HTML 或代码被改动，请保留标签、属性和代码"
            else->"排版、链接或特殊符号与原文不一致，请按原顺序保留"
        }
    }
    var next=0
    for(token in actual)if(token==expected.getOrNull(next))next++
    if(next<expected.size)return "原有装饰括号丢失或位置不符"
    fun markers(s:String)=listMarker.findAll(s).map { it.value }.toList()
    if(markers(source)!=markers(value))return "列表标记被改动"
    val prose=visibleText(source,before)
    val output=visibleText(value,after)
    if(prose.any(Char::isLetter) && !output.any(Char::isLetter))return "译文缺少正文"
    return missingTerm(prose,output,glossary)?.let { "角色名与术语表不一致，请使用 ${glossary[it]}" }
}

internal fun TranslationBlock.missingTermIn(value:String,glossary:Map<String,String>)=
    missingTerm(visibleText(source,protectedRanges(source,insideHtmlFence)),
        visibleText(value,protectedRanges(value,insideHtmlFence)),glossary)

private fun missingTerm(prose:String,output:String,glossary:Map<String,String>):String? {
    for((name,translation) in glossary) {
        if(name==translation || translation in output || name !in prose)continue
        // Check unambiguous proper names, excluding occurrences inside URLs, macros or code.
        if(name.length>=3 && name.first().isUpperCase() &&
            Regex("(?<![A-Za-z0-9])"+Regex.escape(name)+"(?![A-Za-z0-9])").containsMatchIn(prose))
            return name
    }
    return null
}
