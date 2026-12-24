package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import okio.Buffer

class ConversationTest {
    private fun role()=Cards.parse("""{"name":"小鱼","description":"D","first_mes":"A","alternate_greetings":["B{{user}}"],"character_book":{"entries":[{"keys":["山"],"content":"灯塔"}]}}""".encodeToByteArray(),"旅人")
    @Test fun alternateGreetingAndReimport() {
        val c=role()
        c.newChat("猫",1)
        assertEquals("B猫",c.current().rows().getJSONObject(0).str("content"))
        val copy=Cards.parse(c.cardFile().toString().encodeToByteArray(),"旅人")
        assertEquals(c.greetings("猫"),copy.greetings("猫"))
        assertEquals("灯塔",copy.list("world").first().str("content"))
        assertEquals(1,copy.list("chats").size)
    }
    @Test fun chatRoundTrip() {
        val c=role()
        c.current().rows().put(JSONObject().put("role","user").put("content","一\n二"))
        val text=c.current().exportChat("小山","小鱼")
        c.importChat(text)
        assertEquals(2,c.list("chats").size)
        assertEquals("一\n二",c.current().rows().getJSONObject(1).str("content"))
        assertEquals("user",c.current().rows().getJSONObject(1).str("role"))
    }
    @Test fun versionsKeepSeparateVariablesAndBranch() {
        val c=role()
        val chat=c.current()
        val old=JSONObject().put("role","assistant").put("content","第一版").put("varsBefore",JSONObject().put("n",0))
        chat.rows().put(old)
        chat.prepare(Generation.REGENERATE)
        assertEquals(0,chat.getJSONObject("vars").getInt("n"))
        chat.rows().put(JSONObject().put("role","assistant").put("content","第二版"))
        chat.getJSONObject("vars").put("n",2)
        chat.archiveAnswer(old,JSONObject().put("n",1))
        chat.switchAnswer(0)
        chat.editMessage(1,"第一版修订")
        chat.switchAnswer(1)
        assertEquals(2,chat.getJSONObject("vars").getInt("n"))
        chat.switchAnswer(0)
        c.branch(1)
        c.current().editMessage(1,"另一个分支")
        assertEquals("第一版修订",chat.rows().getJSONObject(1).str("content"))
        assertEquals(1,chat.getJSONObject("vars").getInt("n"))
    }
    @Test fun modelListAndUrl() {
        assertEquals("https://example.org/openai/v1/models",Model.modelsUrl("https://example.org/openai/v1/chat/completions").toString())
        assertEquals(listOf("a","B"),Model.parseModels("""{"data":[{"id":"B"},{"id":"a"},{"id":"a"}]}"""))
    }
    @Test fun presetOrderAndRequest() {
        val p=Presets.parse("""{"temperature":1.25,"openai_max_tokens":500,"prompts":[{"identifier":"a","content":"A"},{"identifier":"b","content":"B"}],"prompt_order":[{"order":[{"identifier":"b","enabled":true},{"identifier":"a","enabled":false},{"identifier":"chatHistory","enabled":true}]}]}""","Test.json")
        assertEquals(2,p.list("prompts").size)
        val base=JSONObject().put("model","test").put("url","https://example.org/v1").put("activePreset",0).put("presets",JSONArray().put(p))
        assertEquals("B",Presets.config(base).list("prompts").single().str("content"))
        val req=Model.request(Presets.config(base),"",JSONArray()).request()
        val buffer=Buffer()
        req.body!!.writeTo(buffer)
        val body=JSONObject(buffer.readUtf8())
        assertEquals(500,body.getInt("max_tokens"))
        assertEquals(1.25,body.getDouble("temperature"),0.001)
        assertFalse(body.has("presets"))
        assertFalse(base.has("max_tokens"))
    }
}
