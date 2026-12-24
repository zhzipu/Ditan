package dev.tavern.nativechat

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ApiTest {
    private val base="https://example.org/proxy/v1"
    private fun row(role:String,content:String)=JSONObject().put("role",role).put("content",content)
    private fun body(call:Call):JSONObject {
        val buf=okio.Buffer()
        call.request().body!!.writeTo(buf)
        return JSONObject(buf.readUtf8())
    }
    private fun mock(data:String,mime:String="application/json")=OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(data.toResponseBody(mime.toMediaType())).build()
    }.build()

    @Test fun normalizedEndpoints() {
        for(suffix in listOf("", "/", "/completions", "/chat/completions/")) {
            assertEquals("$base/chat/completions",Model.endpoint(base+suffix).toString())
            assertEquals("$base/completions",Model.endpoint(base+suffix,CompletionApi.TEXT).toString())
            assertEquals("$base/models",Model.modelsUrl(base+suffix).toString())
        }
        assertEquals("https://example.org/completions",Model.endpoint("https://example.org",CompletionApi.TEXT).toString())
        assertEquals(CompletionApi.CHAT,CompletionApi.from(JSONObject()))
    }

    @Test fun textBodyAndProbe() {
        val cfg=JSONObject().put("api","text").put("model","test").put("url","$base/chat/completions")
            .put("enable_web_search",true).put("reasoning_effort","high").put("verbosity","high")
        val rows=JSONArray().put(row("system","设定")).put(row("assistant","你好")).put(row("user","继续"))
        val call=Model.request(cfg,"fake",rows)
        val data=body(call)
        assertEquals("$base/completions",call.request().url.toString())
        assertEquals("System: 设定\nassistant: 你好\nuser: 继续\nassistant:",data.getString("prompt"))
        assertFalse(listOf("messages","reasoning_effort","verbosity","web_search_options").any(data::has))
        assertEquals(512,data.getInt("max_tokens"))
        val probe=Model.probe(base,"test","",mock("""{"choices":[{"text":"OK"}]}"""),CompletionApi.TEXT)
        assertEquals("user: Reply with OK only.\nassistant:",body(probe).getString("prompt"))
        assertFalse(body(probe).getBoolean("stream"))
        assertEquals("OK",Model.read(probe){})
        val chat=body(Model.request(cfg.put("api","chat"),"",rows))
        assertTrue(chat.has("messages") && !chat.has("prompt") && chat.has("web_search_options"))
    }

    @Test fun textStreamingMultipleCandidates() {
        val sse=listOf("""{"choices":[{"index":1,"text":"备选"},{"index":0,"text":"第一"}]}""",
            """{"choices":[{"index":0,"text":"条"}]}""","[DONE]").joinToString(""){"data: "+it+"\n\n"}
        val call=Model.request(JSONObject().put("api","text").put("url",base).put("model","m"),
            "",JSONArray(),mock(sse,"text/event-stream"))
        val updates=mutableListOf<String>()
        assertEquals(listOf("第一条","备选"),Model.readAll(call){updates.add(it)}.map{it.content})
        assertTrue(updates.contains("第一"))
    }

    @Test fun rolesAndPlaceholders() {
        val rows=listOf(row("system","A"),row("system","B"),row("assistant","C"),
            row("system","D"),row("user","E"),row("assistant","F"))
        val original=JSONArray(rows).toString()
        fun result(mode:String)=PromptProcessing.process(rows,mode,"甲","乙").map{it.str("role")+"="+it.str("content")}
        assertEquals(6,result("").size)
        assertEquals(listOf("system=A\n\nB","assistant=C","system=D","user=E","assistant=F"),result("merge"))
        assertEquals(listOf("system=A\n\nB","assistant=C","user=D\n\nE","assistant=F"),result("semi"))
        assertEquals(listOf("system=A\n\nB","user=Let's get started.","assistant=C","user=D\n\nE","assistant=F"),result("strict"))
        assertEquals(listOf("user=A\n\nB\n\n乙: C\n\nD\n\n甲: E\n\n乙: F"),result("single"))
        assertEquals(original,JSONArray(rows).toString())
        for(mode in listOf("merge","semi","strict"))assertEquals(result(mode),result(mode+"_tools"))
        assertEquals(2,PromptProcessing.process(rows.take(1),"strict","","").size)
        assertEquals("user",PromptProcessing.process(rows.drop(2),"strict","","").first().str("role"))
    }

    @Test fun namesAndToolMetadata() {
        val rows=listOf(row("system","示例").put("name","example_assistant"),
            row("user","甲: 问").put("name","甲"),row("assistant","").put("tool_calls",JSONArray()),
            row("tool","结果").put("tool_call_id","abc"))
        for(mode in listOf("merge","semi","strict")) {
            val keep=PromptProcessing.process(rows,mode+"_tools","甲","乙")
            assertEquals("乙: 示例",keep[0].str("content"))
            assertEquals("甲: 问",keep[1].str("content"))
            assertFalse(keep[1].has("name"))
            assertTrue(keep[2].has("tool_calls"))
            assertEquals("abc",keep.last().str("tool_call_id"))
            assertEquals("tool",keep.last().str("role"))
            val strip=PromptProcessing.process(rows,mode,"甲","乙")
            assertFalse(strip.any{it.has("tool_calls") || it.has("tool_call_id")})
            assertEquals("user",strip.last().str("role"))
        }
    }

    @Test fun presetPrecedenceAndIsolation() {
        val preset=Presets.parse("""{"custom_prompt_post_processing":"claude","api":"text","url":"https://other.example"}""","p")
        val config=JSONObject().put("url",base).put("api","chat").put("activePreset",0)
            .put("presets",JSONArray().put(preset)).put(PromptProcessing.key,"strict")
        val active=Presets.config(config)
        assertEquals("chat",active.str("api"))
        assertEquals(base,active.str("url"))
        assertEquals("merge",PromptProcessing.mode(active))
        preset.put(PromptProcessing.key,"")
        assertEquals("",PromptProcessing.mode(Presets.config(config)))
        preset.remove(PromptProcessing.key)
        assertEquals("strict",PromptProcessing.mode(Presets.config(config)))
    }

    @Test fun budgetUsesFinalFormat() {
        val cfg=JSONObject().put("api","text").put("max_tokens",8).put("user","甲").put(PromptProcessing.key,"single")
        val out=JSONObject().put("historyIndices",JSONArray("[1,2]")).put("prompt",JSONArray()
            .put(row("system","设定")).put(row("assistant","历史 ".repeat(90))).put(row("user","问题")))
        Tokens.budget(out,cfg.put("openai_max_context",60),"乙")
        assertEquals(1,out.getInt("trimmed"))
        assertFalse(out.getBoolean("overBudget"))
        assertEquals("user: 设定\n\n甲: 问题\nassistant:",CompletionApi.textPrompt(out.list("prompt")))
    }
}
