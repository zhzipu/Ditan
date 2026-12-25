package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class NativeCardTest {
    private val offline=Engine("") { error("Static cards must not start the JS evaluator") }
    private fun flatten(blocks:List<CardBlock>):List<CardBlock> = blocks.flatMap {
        listOf(it)+when(it){
            is CardBlock.Boxed->flatten(it.blocks)
            is CardBlock.Fold->flatten(it.blocks)
            else->emptyList()
        }
    }
    @Test fun mixedHtmlAndNativeActions() {
        val source="正文\n"+"\u0060\u0060\u0060html\n"+
            """<section style="background:#efe"><h2>清晨</h2><details open><summary>背包</summary>
                <b style="color:#246">海图</b><br>指南针
                <table><tr><th>道具</th><th>数量</th></tr><tr><td>硬币</td><td>3</td></tr></table>
                <progress value="6" max="10"></progress></details><button onclick="bad()">出门</button>
                </section>"""+"\n\u0060\u0060\u0060\n结尾"
        val all=flatten(requireNotNull(NativeCards.parse(source)))
        assertEquals("正文",(all.first() as CardBlock.Words).text.text)
        assertEquals("结尾",(all.last() as CardBlock.Words).text.text)
        assertEquals("背包",all.filterIsInstance<CardBlock.Fold>().single().title)
        assertTrue(all.filterIsInstance<CardBlock.Fold>().single().open)
        assertTrue(all.filterIsInstance<CardBlock.Words>().any{it.heading && it.text.text=="清晨"})
        assertTrue(all.filterIsInstance<CardBlock.Words>().any{it.text.text=="海图\n指南针" && it.text.spanStyles.any{s->s.item.fontWeight!=null}})
        assertEquals("3",all.filterIsInstance<CardBlock.Table>().single().rows[1][1])
        assertEquals(.6f,all.filterIsInstance<CardBlock.Bar>().single().fraction)
        assertEquals("出门",all.filterIsInstance<CardBlock.Choice>().single().label)
        assertFalse(all.toString().contains("bad()"))
    }
    @Test fun stripsInvisibleContentAndNeverLoadsUrls() {
        val body="""<think>secret</think><div>看海<script>secret</script><style>secret</style>
            <iframe>secret</iframe><span style="display: none">secret</span><p hidden>secret</p>
            <UpdateVariable>secret</UpdateVariable><img src="file:///secret">
            <img src="http://example.org/secret"><img alt="海" src="https://example.org/p.jpg">
            </div><analysis>secret"""
        val blocks=requireNotNull(NativeCards.parse(body))
        assertFalse(blocks.toString().contains("secret"))
        assertEquals("example.org",blocks.filterIsInstance<CardBlock.Picture>().single().host)
        assertNull(NativeCards.parse("<div id='app'></div><script>createApp()</script>"))
    }
    @Test fun boundedAndPlainFallback() {
        assertNull(NativeCards.parse("普通文本"))
        assertNull(NativeCards.parse("<div>"+"A".repeat(NativeCards.LIMIT)))
        assertNull(NativeCards.parse("<div>".repeat(32)+"深层"+"</div>".repeat(32)))
        assertNull(NativeCards.parse("<p>1</p>".repeat(400)))
        assertNull(NativeCards.parse("<think><div>不可见</div></think>"))
    }
    @Test fun cachedPerSnapshotAndRespectsBodyOnly() {
        val role=Cards.parse("""{"name":"海","first_mes":"<正文>看海</正文><TTL><地点>码头</地点><好感度>160</好感度></TTL>"}""".toByteArray(),"我")
        val rows=role.current().list("messages")
        val cfg=JSONObject()
        val first=CardSession(offline,role,cfg,rows)
        val view=requireNotNull(first.load(0))
        assertSame(view,first.load(0))
        assertEquals("160",view.filterIsInstance<CardBlock.Status>().single().fields["好感度"])
        cfg.put("activePreset",0).put("presets",JSONArray().put(JSONObject().put("_bodyOnly",true)))
        assertNull(CardSession(offline,role,cfg,rows).load(0))
    }
    @Test fun onlyRequestedRowsAreParsedAndOldCardsAreEvicted() {
        val role=Cards.parse("""{"name":"海","first_mes":"早安"}""".toByteArray(),"我")
        val rows=(0 until 100).map { i ->
            JSONObject().put("role","assistant").put("content","<details><summary>记录 $i</summary>潮汐</details>")
        }
        val session=CardSession(offline,role,JSONObject(),rows)
        assertNull(session.cached(0))
        val first=session.load(99)
        assertNotNull(first)
        assertSame(first,session.cached(99))
        assertNull(session.cached(98))
        for(i in 98 downTo 0)assertNotNull(session.load(i))
        assertNull(session.cached(99))
        assertEquals(24,rows.indices.count{session.cached(it)!=null})
    }

    @Test fun optionalMoonOpenings() {
        val file=System.getenv("NATIVE_CARD_SAMPLE")?.let(::File)
        assumeTrue(file!=null && file.isFile)
        val role=Cards.parse(file!!.readBytes(),"我")
        val openings=role.greetings("我")
        var forums=0
        var statuses=0
        var images=0
        val start=System.nanoTime()
        for((index,text) in openings.withIndex()) {
            val row=JSONObject().put("role","assistant").put("content",text)
            val list=CardSession(offline,role,JSONObject(),listOf(row)).load(0)
            assertNotNull("Opening $index failed to render",list)
            val all=flatten(list!!)
            val status=all.filterIsInstance<CardBlock.Status>().singleOrNull()
            if(status!=null) {
                assertEquals("Opening $index",20,status.fields.size)
                assertTrue(status.fields.getValue("地点").isNotBlank())
                statuses++
            }
            if(text.contains("<论坛>")) {
                assertTrue(all.filterIsInstance<CardBlock.Fold>().size>=3)
                forums++
            }
            images+=all.filterIsInstance<CardBlock.Picture>().size
            assertFalse("Template leaked in opening $index",all.toString().contains("xh-wrap"))
            assertEquals(text,row.str("content"))
        }
        println("Moon: openings="+openings.size+" status="+statuses+" forum="+forums+" pictures="+images+
            " parseTimeMs="+(System.nanoTime()-start)/1000000)
        assertEquals(32,openings.size)
        assertEquals(4,forums)
        assertEquals(31,statuses)
        assertEquals(365,images)
    }
}
