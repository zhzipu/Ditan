package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WorldBooksTest {
    private val raw="""{"spec":"chara_card_v3","data":{"name":"林","description":"灯塔","first_mes":"一",
        "character_book":{"name":"航海","description":"设定","scan_depth":3,"token_budget":500,"recursive_scanning":true,
        "entries":[{"id":9,"enabled":true,"keys":["风"],"secondary_keys":["雾"],"selective":true,"content":"海",
        "position":"after_char","insertion_order":75,"extensions":{"position":4,"depth":2,"group_weight":15,
        "ignore_budget":true,"case_sensitive":true,"match_scenario":true,"selectiveLogic":2,"role":1,"vendor":"ok"}}]},
        "regex_scripts":[{"id":"r","findRegex":"海","replaceString":"岸"}],
        "extensions":{"regex_scripts":[{"id":"r","findRegex":"海","replaceString":"岸"}],
        "SPreset":{"RegexBinding":{"regexes":[{"id":"b","findRegex":"岸","replaceString":"船"}]}}}}}"""
    private fun card()=Cards.parse(raw.encodeToByteArray(),"甲")
    @Test fun globalAndIndependentScopesRespectSwitches() {
        val first=card()
        val second=card()
        val cfg=JSONObject()
        val global=WorldBooks.newBook(WorldBooks.export(first),"共享")
        val local=WorldBooks.newBook(WorldBooks.export(second),"专用")
        WorldBooks.add(cfg,first,global,true)
        WorldBooks.add(cfg,first,local,false)
        assertEquals(listOf(global),WorldBooks.inScope(cfg,true))
        assertEquals(listOf(local),WorldBooks.inScope(cfg,false))
        assertEquals(listOf(global,local),WorldBooks.boundBooks(first,cfg))
        assertEquals(listOf(global),WorldBooks.boundBooks(second,cfg))
        local.put("global",true)
        assertEquals(2,WorldBooks.boundBooks(second,cfg).size)
        local.put("bookOn",false)
        assertEquals(listOf(global),WorldBooks.boundBooks(first,cfg))
        assertEquals(listOf(global),WorldBooks.boundBooks(second,cfg))
    }
    @Test fun cardFieldsAndRoundTrip(){
        val c=card()
        assertEquals(2,c.list("rules").size)
        val row=c.list("world").single()
        assertEquals(9,row.getInt("uid"))
        assertEquals(4,row.getInt("position"))
        assertEquals(75,row.getInt("order"))
        assertTrue(row.getBoolean("ignoreBudget"))
        assertTrue(row.getBoolean("matchScenario"))
        assertEquals(15,row.getInt("groupWeight"))
        row.put("caseSensitive",false).put("position",7).put("outletName","place")
        WorldBooks.sync(row)
        val exported=c.cardFile()
        val book=exported.getJSONObject("data").getJSONObject("character_book")
        assertEquals("航海",book.str("name"))
        assertEquals(500,book.getInt("token_budget"))
        val e=book.list("entries").single()
        assertEquals("after_char",e.str("position"))
        assertEquals("ok",e.getJSONObject("extensions").str("vendor"))
        assertFalse(e.getJSONObject("extensions").getBoolean("case_sensitive"))
        assertEquals("place",e.getJSONObject("extensions").str("outlet_name"))
        val copy=Cards.parse(exported.toString().encodeToByteArray(),"甲")
        assertEquals(7,copy.list("world").single().getInt("position"))
    }
    @Test fun separateBooksAndScopes(){
        val c=card()
        val b=WorldBooks.newBook(JSONObject("""{"entries":{"7":{"content":"内容","constant":true}}}"""),"临时")
        val cfg=JSONObject().put("worldBooks",JSONArray().put(b)).put("user","乙")
        assertEquals(1,WorldBooks.active(c,cfg).size)
        WorldBooks.link(c.current(),b.str("id"),true)
        assertEquals(2,WorldBooks.active(c,cfg).size)
        c.newChat("乙")
        assertEquals(1,WorldBooks.active(c,cfg).size)
        b.put("global",true)
        WorldBooks.link(c,b.str("id"),true)
        assertEquals(2,WorldBooks.active(c,cfg).size)
        val out=WorldBooks.export(b)
        assertEquals("内容",out.getJSONObject("entries").getJSONObject("7").str("content"))
        assertEquals(7,WorldBooks.rows(out).single().getInt("uid"))
    }
    @Test fun nestedRulesAndDataUri() {
        val icon="data:image/png;base64,AQID"
        val src=JSONObject(raw)
        src.getJSONObject("data").put("assets",JSONArray().put(JSONObject().put("type","icon").put("uri",icon)))
        var bytes:ByteArray?=null
        Cards.parse(src.toString().encodeToByteArray(),"甲"){bytes=it}
        assertArrayEquals(byteArrayOf(1,2,3),bytes)
        assertEquals(listOf("甲","/a{1,2},b/i","乙"),WorldBooks.splitKeys("甲，/a{1,2},b/i,乙"))
    }
    @Test fun deleteThirdDropsTailAndRestoresState() {
        val c=card()
        val chat=c.current()
        for(i in 2..6)chat.rows().put(JSONObject().put("role","assistant").put("content",i.toString())
            .put("varsBefore",JSONObject().put("step",i-1)).put("wiStarts",JSONArray().put(":"+i)))
        chat.put("vars",JSONObject().put("step",6))
        c.branch(5)
        val branch=c.current()
        branch.truncateFrom(2)
        assertEquals(listOf("一","2"),branch.list("messages").map{it.str("content")})
        assertEquals(2,branch.getJSONObject("vars").getInt("step"))
        assertEquals(6,chat.rows().length())
        assertEquals(6,chat.getJSONObject("vars").getInt("step"))
        branch.truncateFrom(1)
        assertEquals(1,branch.rows().length())
        branch.truncateFrom(0)
        assertEquals(0,branch.rows().length())
    }
}
