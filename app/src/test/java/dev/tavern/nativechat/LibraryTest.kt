package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LibraryTest {
    private val settings=JSONObject()
    private val first=Cards.parse("""{"name":"南枝","first_mes":"你好"}""".encodeToByteArray(),"旅人")
    private val second=Cards.parse("""{"name":"Alice","creator":"Mori","tags":["科幻","海边"],"first_mes":"Hi"}""".encodeToByteArray(),"旅人")
    private val roles=listOf(first,second)

    init {
        first.current().put("time",20)
        second.put("favorite",true)
        second.current().put("time",5).put("updated",30).put("title","海上日记")
        second.current().rows().put(JSONObject().put("role","assistant").put("content","远处隐约可见灯塔的光。"))
        second.newChat("旅人")
        second.current().put("time",10)
    }

    private fun rows(tab:LibraryTab, query:String="", filter:LibraryFilter=LibraryFilter.ALL) =
        libraryRows(roles,settings,tab,filter,query)

    @Test fun tabOrderAndGrouping() {
        assertEquals(listOf("最近","收藏","角色"),LibraryTab.entries.map { it.label })
        assertEquals(listOf(30L,20L,10L),rows(LibraryTab.RECENT).map { it.updated })
        assertEquals(listOf(0,1),rows(LibraryTab.ROLES).map { it.roleIndex })
        assertEquals(listOf(1),rows(LibraryTab.FAVORITES).map { it.roleIndex })
    }

    @Test fun oldConversationIsReachableFromEveryTab() {
        for(tab in LibraryTab.entries) {
            val hit=rows(tab," 灯塔 ").single()
            assertEquals(1,hit.roleIndex)
            assertEquals(1,hit.chatIndex)
            assertTrue(hit.match!!.contains("灯塔"))
            assertSame(hit.chat,rows(tab,"日记").single().chat)
        }
        assertEquals(0,rows(LibraryTab.ROLES,"Hi").single().chatIndex)
        assertEquals(2,rows(LibraryTab.RECENT,"Hi").size)
    }

    @Test fun roleMetadataAndSearchCombineWithFilters() {
        for(keyword in listOf("ALIce","海边","mori")) {
            assertEquals(2,rows(LibraryTab.RECENT,keyword,LibraryFilter.FAVORITES).size)
            assertEquals(1,rows(LibraryTab.ROLES,keyword,LibraryFilter.MULTIPLE).single().roleIndex)
        }
        assertTrue(rows(LibraryTab.FAVORITES,"南枝").isEmpty())
        assertTrue(rows(LibraryTab.ROLES,"你好",LibraryFilter.MULTIPLE).isEmpty())
        assertTrue(rows(LibraryTab.RECENT,"南枝",LibraryFilter.FAVORITES).isEmpty())
        assertTrue(libraryRows(emptyList(),settings,LibraryTab.RECENT,LibraryFilter.ALL,"").isEmpty())
    }

    @Test fun bodyOnlySearchOmitsHiddenText() {
        settings.put("presets",JSONArray().put(JSONObject().put("_bodyOnly",true))).put("activePreset",0)
        first.current().rows().put(JSONObject().put("role","assistant").put("content","<think>草稿</think><content>夜雨</content>"))
        assertTrue(rows(LibraryTab.RECENT,"草稿").isEmpty())
        assertEquals("夜雨",rows(LibraryTab.RECENT,"夜雨").single().match)
    }

    @Test fun worldAndRulesMatchTheRoleSummary() {
        first.put("world",JSONArray().put(JSONObject()))
        second.put("rules",JSONArray().put(JSONObject()))
        assertEquals(0,rows(LibraryTab.ROLES,filter=LibraryFilter.WORLD).single().roleIndex)
        assertEquals(1,rows(LibraryTab.ROLES,filter=LibraryFilter.RULES).single().roleIndex)
        first.put("bookOn",false)
        assertTrue(rows(LibraryTab.ROLES,filter=LibraryFilter.WORLD).isEmpty())
        val book=JSONObject().put("id","book").put("world",JSONArray().put(JSONObject()))
        WorldBooks.add(settings,second,book,false)
        assertEquals(1,rows(LibraryTab.FAVORITES,"灯塔",LibraryFilter.WORLD).single().chatIndex)
    }
}
