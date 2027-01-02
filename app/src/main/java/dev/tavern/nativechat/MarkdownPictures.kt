package dev.tavern.nativechat

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun chatPicture(source:String,label:String):CardBlock.Picture? {
    val url=source.takeIf { it.length<=2048 }?.toHttpUrlOrNull() ?: return null
    if(!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty())return null
    return CardBlock.Picture(url.toString(),url.host,label.take(80).ifBlank{"插图"})
}

internal data class MarkdownPicture(val start:Int,val end:Int,val image:CardBlock.Picture)

// Some clients escape the opening parenthesis and turn the URL into a second link.
private val pictureStart=Regex("""(?<!\\)!\[([^\]\r\n]{0,512})]\\?\([ \t]*(?:\[([^\]\r\n]{0,2048})]\([ \t]*)?""")
private val pictureEnd=Regex("""(?:[ \t]+(?:"[^"\r\n]*"|'[^'\r\n]*'))?[ \t]*\)""")
private val outerEnd=Regex("""[ \t]*\\?\)""")
private val marker=Regex("""\x60+|~{3,}|!\[""")

internal fun markdownPictures(text:String):List<MarkdownPicture> {
    if(text.length>NativeCards.LIMIT || "![" !in text)return emptyList()
    val result=mutableListOf<MarkdownPicture>()
    var cursor=0
    while(cursor<text.length) {
        val token=marker.find(text,cursor) ?: break
        cursor=token.range.last+1
        if(token.value!="![") {
            val close=text.indexOf(token.value,cursor)
            if(close<0)break
            cursor=close+token.value.length
            continue
        }
        val start=pictureStart.matchAt(text,token.range.first) ?: continue
        val from=start.range.last+1
        val angled=text.getOrNull(from)=='<'
        val urlStart=if(angled)from+1 else from
        if(!text.startsWith("https://",urlStart,ignoreCase=true))continue
        var pos=urlStart
        var depth=0
        while(pos<text.length && pos-urlStart<=2048) {
            val c=text[pos]
            if(c.isWhitespace() || c in "<>\"")break
            if(c=='(')depth++
            if(c==')') {
                if(depth==0)break
                depth--
            }
            pos++
        }
        if(angled && text.getOrNull(pos)!='>')continue
        val end=pictureEnd.matchAt(text,if(angled)pos+1 else pos) ?: continue
        var after=end.range.last+1
        if(start.groups[2]!=null) {
            val outer=outerEnd.matchAt(text,after) ?: continue
            after=outer.range.last+1
        }
        val image=chatPicture(text.substring(urlStart,pos),start.groupValues[1]) ?: continue
        result.add(MarkdownPicture(token.range.first,after,image))
        cursor=after
        if(result.size>=32)break
    }
    return result
}
