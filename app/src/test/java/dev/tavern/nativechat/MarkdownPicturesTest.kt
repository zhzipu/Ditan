package dev.tavern.nativechat

import org.junit.Assert.*
import org.junit.Test

class MarkdownPicturesTest {
    private val url="https://i.ibb.co/vxm8zYX/d1c74f116254057fc13cce0c5471ceb2-high.webp"

    @Test fun directAndPastedLinksResolveToTheSamePicture() {
        for(raw in listOf("![]($url)","![]([$url]($url))","""![]\([$url]($url))""","""![]\([$url]($url)\)""")) {
            val item=markdownPictures(raw).single()
            assertEquals(0,item.start)
            assertEquals(raw.length,item.end)
            assertEquals(CardBlock.Picture(url,"i.ibb.co","插图"),item.image)
        }
    }

    @Test fun textAroundImagesAndUrlParametersArePreserved() {
        val link="https://example.org/a(1).webp?size=2&v=3#here"
        val raw="**前**![海]($link \"提示\")中![图]([链接]($url))后"
        val (a,b)=markdownPictures(raw)
        assertEquals("**前**",raw.substring(0,a.start))
        assertEquals("中",raw.substring(a.end,b.start))
        assertEquals("后",raw.substring(b.end))
        assertEquals(link,a.image.url)
        assertEquals("海",a.image.label)
        assertEquals(url,b.image.url)
    }

    @Test fun examplesBrokenLinksAndUnsupportedSchemesStayText() {
        val image="![]($url)"
        for(raw in listOf("[网页]($url)",url,"\\$image","\u0060$image\u0060","~~~\n$image\n~~~",
            "![图]($url","![]([$url]($url)","![](http://example.org/a.png)","![](file:///local.png)",
            "![](https://u:p@example.org/a.png)","![](data:image/png;base64,abc)")) {
            assertTrue(raw,markdownPictures(raw).isEmpty())
        }
        assertEquals(1,markdownPictures("~~~\n$image\n~~~\n$image").size)
    }

    @Test fun nativeCardPreservesStylesAndSkipsHiddenAndCodeNodes() {
        val image="![]($url)"
        val blocks=checkNotNull(NativeCards.parse("<p><b>前$image 后</b><code>$image</code><span hidden>$image</span></p>"))
        assertEquals(url,blocks.filterIsInstance<CardBlock.Picture>().single().url)
        assertTrue(blocks.filterIsInstance<CardBlock.Words>().all { it.text.spanStyles.isNotEmpty() })
        assertEquals("前",(blocks.first() as CardBlock.Words).text.text)
        assertEquals("后$image",(blocks.last() as CardBlock.Words).text.text)
    }
}
