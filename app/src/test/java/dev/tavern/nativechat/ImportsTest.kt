package dev.tavern.nativechat

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class ImportsTest {
    private fun detect(text:String)=detectImport(text.encodeToByteArray(),"unknown.bin")

    @Test fun embeddedItemsDoNotOverrideTheContainer() {
        assertEquals("role",detect("""{"data":{"name":"阿青","first_mes":"你好","character_book":{"entries":[]},"extensions":{"regex_scripts":[{"findRegex":"a"}]}}}"""))
        assertEquals("role",detect("""{"name":"南枝","description":"灯塔","character_book":{"entries":[{"content":"海"}]}}"""))
        assertEquals("preset",detect("""{"prompts":[],"extensions":{"regex_scripts":[{"findRegex":"x"}]}}"""))
        assertEquals("prompts",detect(Presets.exportPrompts(Presets.starter("测试")).toString()))
        assertEquals("world",detect("""{"name":"设定","description":"说明","entries":{"3":{"content":"正文"}}}"""))
        assertEquals("world",detect("""[{"keys":["海"],"content":"大海"}]"""))
        assertEquals("rules",detect("\uFEFF"+"""[{"findRegex":"a","replaceString":"b"}]"""))
        assertEquals("rules",detect("""{"findRegex":"a"}"""))
        assertEquals("scripts",detect("""{"name":"助手","content":"test()","enabled":false}"""))
        assertEquals("chat",detect("""{"character_name":"南枝"}
            {"is_user":true,"mes":"你好"}"""))
        assertEquals("bias",detect("""[{"text":"hi","value":2}]"""))
    }

    @Test fun unidentifiedFilesAreRejected() {
        for(text in listOf("","just text","[]","{}","{\"name\":\"未知\"}","[{\"content\":\"x\"}]",
            "{\"entries\":[1]}","{\"temperature\":\"cold\"}","{\"findRegex\":\"x\"} junk")) {
            assertThrows(IllegalArgumentException::class.java) { detect(text) }
        }
    }

    @Test fun mixedArchiveKeepsImportedHistoryWithoutExtraGreeting() {
        val batch=LibraryImport(JSONObject().put("settings",JSONObject()).put("roles",JSONArray()))
        batch.cards.add(Cards.parseRole("""{"name":"甲","first_mes":"新开场白"}""".encodeToByteArray()))
        batch.cards.add(Cards.parseRole("""{"name":"乙","first_mes":"尚未编辑"}""".encodeToByteArray()))
        batch.chats.add(parseChat("""{"character_name":"甲","user_name":"旅人"}
            {"mes":"保留原对话","is_user":false}"""))
        batch.finish()
        val roles=batch.library.list("roles")
        assertEquals(listOf("乙","甲"),roles.map { it.name() })
        assertNull(roles.first().currentOrNull())
        assertEquals("保留原对话",roles.last().list("chats").single().list("messages").single().str("content"))
    }

    @Test fun legacyHistoriesMatchByNameWithoutOverwritingOtherRoles() {
        fun role(name:String)=Cards.parse(JSONObject().put("name",name).put("first_mes","开场白").toString().encodeToByteArray(),"旅人")
        val db=JSONObject().put("settings",JSONObject().put("user","旅人"))
            .put("roles",JSONArray(listOf(role("甲"),role("乙"),role("甲"))))
        val batch=LibraryImport(db)
        for(name in listOf("甲","乙","丙","丙")) {
            val raw="""{"character_name":"$name","chat_metadata":{},"user_name":"旅人"}
                {"mes":"对话","send_date":321,"is_user":true}"""
            batch.chats.add(parseChat(raw))
        }
        batch.finish()
        val all=batch.library.list("roles")
        assertEquals(5,all.size)
        assertEquals(2,all.single { it.name()=="乙" }.list("chats").size)
        assertEquals(2,all.single { it.name()=="丙" }.list("chats").size)
        assertEquals(2,all.count { it.name()=="甲" && it.current().label()=="新对话" })
        assertEquals(321L,all.single { it.name()=="丙" }.current().rows().getJSONObject(0).getLong("time"))
        assertEquals(3,db.list("roles").size)
    }

    @Test fun exportedHistoryRetainsTitlesAndMatchesSameNameById() {
        val roles=List(2) { Cards.parse("""{"name":"甲","description":"说明"}""".encodeToByteArray(),"旅人") }
        val db=JSONObject().put("settings",JSONObject()).put("roles",JSONArray(roles))
        val raw=roles[1].current().put("title","空白对话").put("time",123L)
            .exportChat("旅人","甲",roles[1].str("id"))
        assertEquals("chat",detect(raw))
        val batch=LibraryImport(db)
        batch.chats.add(parseChat(raw))
        batch.finish()
        val imported=batch.library.list("roles").first()
        assertEquals(roles[1].str("id"),imported.str("id"))
        assertEquals(123L,imported.current().getLong("time"))
        assertEquals("空白对话",imported.current().label())
        assertEquals(0,imported.current().rows().length())
        val empty=LibraryImport(JSONObject().put("settings",JSONObject()).put("roles",JSONArray()))
        for(role in roles)empty.chats.add(parseChat(role.current().exportChat("旅人","甲",role.str("id"))))
        empty.finish()
        assertEquals(2,empty.library.list("roles").size)
    }
}
