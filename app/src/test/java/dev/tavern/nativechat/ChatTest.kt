package dev.tavern.nativechat

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.zip.CRC32

class ChatTest {
    private val card="""{"spec":"chara_card_v2","data":{"name":"小雨","first_mes":"{{user}}，我是{{char}}","description":"旅人","character_book":{"entries":[{"keys":["山"],"content":"设定"}]},"extensions":{"regex_scripts":[{"findRegex":"a"}],"tavern_helper":{"scripts":[{"name":"签到","content":"1","enabled":true}]}}}}"""
    @Test fun cardAndSeparateConversations() {
        val c=Cards.parse(card.encodeToByteArray(),"风")
        assertEquals("风，我是小雨",c.current().list("messages").first().str("content"))
        assertEquals(1,c.list("world").size)
        assertEquals(1,c.list("rules").size)
        assertFalse(c.list("scripts").first().getBoolean("enabled"))
        c.current().getJSONObject("vars").put("seen",true)
        c.newChat("云")
        assertEquals(2,c.list("chats").size)
        assertEquals(0,c.current().getJSONObject("vars").length())
        assertTrue(c.list("chats")[1].getJSONObject("vars").getBoolean("seen"))
    }
    private fun png():ByteArray {
        val bytes=ByteArrayOutputStream()
        val out=DataOutputStream(bytes)
        out.write(byteArrayOf(-119,80,78,71,13,10,26,10))
        fun chunk(name:String,value:String) {
            val b=("tEXt"+name+"\u0000"+Base64.getEncoder().encodeToString(value.encodeToByteArray())).encodeToByteArray()
            out.writeInt(b.size-4)
            out.write(b)
            out.writeInt(CRC32().apply{update(b)}.value.toInt())
        }
        chunk("chara",card)
        chunk("ccv3",card.replace("小雨","星星🌠"))
        return bytes.toByteArray()
    }
    @Test fun pngPrefersV3() = assertEquals("星星🌠",Cards.parse(png(),"云").name())
    @Test(expected=IllegalArgumentException::class) fun badPngRejected() {
        val bad=png()
        bad[30]=3
        Cards.parse(bad,"x")
    }
    @Test fun extensionFormats() {
        assertEquals(2,Cards.items("world","""{"entries":{"1":{"content":"a"},"7":{"content":"b"}}}""").size)
        assertEquals(1,Cards.items("rules","""{"scriptName":"abc","findRegex":"/a/g"}""").size)
        assertFalse(Cards.items("scripts","""[["scripts",[{"type":"folder","children":[{"content":"x","enabled":true}]}]]]""").first().getBoolean("enabled"))
        assertFalse(Cards.items("scripts","toastr.info('hi')").first().getBoolean("enabled"))
    }
    @Test fun modelRequest() {
        val url="https://example.org/v1/chat/completions"
        assertEquals(url,Model.endpoint("https://example.org/v1/").toString())
        assertEquals(url,Model.endpoint(url).toString())
        val call=Model.request(JSONObject().put("model","m").put("url",url),"fake",JSONArray())
        assertEquals("Bearer fake",call.request().header("Authorization"))
        assertEquals("你好",Model.part("""{"choices":[{"delta":{"content":"你好"}}]}"""))
        assertEquals("普通",Model.part("""{"choices":[{"message":{"content":"普通"}}]}"""))
        assertEquals("",Model.part("""{"choices":[{"delta":{"content":null}}]}"""))
    }
    @Test(expected=IllegalArgumentException::class) fun rejectClearText() {
        Model.endpoint("http://example.org/v1")
    }
}
