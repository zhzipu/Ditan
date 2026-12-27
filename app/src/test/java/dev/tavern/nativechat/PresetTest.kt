package dev.tavern.nativechat

import java.io.File
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class PresetTest {
    @Test fun sessionsResolveTheirOwnPresetRegexAndInheritedDefaults() {
        val cfg=settings(Presets.starter("默认"))
        val role=Cards.parse("""{"name":"乙","first_mes":"灯塔"}""".encodeToByteArray(),"甲")
        val chat=role.current()
        fun rules(word:String)=JSONObject().put("source","custom").put("includeRole",false).also {
            Presets.setRules(it,listOf(JSONObject().put("findRegex","灯塔").put("replaceString",word).put("markdownOnly",true)))
        }
        cfg.put("ruleOptions",rules("全局"))
        Presets.selectForChat(cfg,chat,0)
        Presets.active(cfg,chat)!!.put("temperature",0.25)
        chat.put("ruleOptions",rules("本地"))
        val engine=Engine(File(assets,"engine.js").readText()){src->
            val proc=ProcessBuilder("node","-e","eval(require('fs').readFileSync(0,'utf8')).then(x=>process.stdout.write(x))").start()
            proc.outputStream.use{it.write(src)}
            proc.inputStream.readBytes()
        }
        fun display()=engine.run(role,cfg).getJSONArray("display").getString(0)
        assertEquals("本地",display())
        assertEquals(0.25,Presets.config(cfg,chat).getDouble("temperature"),0.001)
        role.newChat("甲")
        assertEquals("全局",display())
        assertEquals(0.8,Presets.config(cfg,role.current()).getDouble("temperature"),0.001)
        Presets.selectForChat(cfg,role.current(),-1)
        assertNull(Presets.active(cfg,role.current()))
        assertEquals("全局",display())
        role.openChat(1)
        assertEquals("本地",display())
        role.branch(0)
        assertEquals("本地",display())
        Presets.selectForChat(cfg,role.current(),-2)
        assertSame(Presets.active(cfg),Presets.active(cfg,role.current()))
    }

    private fun settings(p:JSONObject)=JSONObject().put("activePreset",0).put("user","甲")
        .put("model","test").put("presets",JSONArray().put(p)).put("secret","private")
    private val assets=File("src/main/assets")
    private fun run(p:JSONObject,reply:String?=null):JSONObject {
        val c=Cards.parse("""{"name":"乙","description":"朋友","first_mes":"欢迎"}""".encodeToByteArray(),"甲")
        c.current().rows().put(JSONObject().put("role","user").put("content","今天天气如何"))
        if(reply!=null)c.current().rows().put(JSONObject().put("role","assistant").put("content",reply))
        val engine=Engine(File(assets,"engine.js").readText()){src->
            val proc=ProcessBuilder("node","-e","eval(require('fs').readFileSync(0,'utf8')).then(x=>process.stdout.write(x))")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start()
            proc.outputStream.use{it.write(src)}
            val result=proc.inputStream.readBytes()
            check(proc.waitFor()==0)
            result
        }
        return engine.run(c,settings(p),if(reply==null)"" else "MESSAGE_RECEIVED")
    }
    @Test fun rulesFollowPresetAndKeepBothFormats(){
        val p=Presets.starter("测试")
        val rule=JSONObject("""{"id":"abc","findRegex":"天气","replaceString":"气温","promptOnly":true,"placement":[1]}""")
        p.put("extensions",JSONObject("""{"SPreset":{"RegexBinding":{"regexes":[]}}}"""))
        Presets.setRules(p,listOf(rule))
        val parsed=Presets.parse(p.toString(),"test")
        assertEquals(1,Presets.rules(parsed).size)
        assertTrue(run(parsed).list("prompt").any{it.str("content")=="今天气温如何"})
        parsed.put("_rulesOn",false)
        assertFalse(run(parsed).list("prompt").any{"气温" in it.str("content")})
        Presets.setRules(parsed,emptyList())
        assertTrue(Presets.rules(Presets.parse(parsed.toString(),"test")).isEmpty())
    }

    @Test fun importAndRoundTrip(){
        val p=Presets.starter("测试").put("unknown","keep").put("api_key","remove")
        Presets.setEnabled(p,"main",false)
        val fresh=Presets.parse(p.toString(),"preset")
        assertEquals("keep",fresh.str("unknown"))
        assertFalse(fresh.has("api_key"))
        val copy=Presets.starter("副本")
        Presets.mergePrompts(copy,Presets.exportPrompts(fresh).toString())
        assertFalse(Presets.config(settings(copy)).list("prompts").any{it.str("identifier")=="main"})
        val data=PresetPanel.data(copy)
        Presets.setEnabled(data.getJSONObject("preset"),"main",true)
        data.getJSONObject("vars").put("preset",JSONObject().put("tone","calm"))
        PresetPanel.apply(copy,data)
        assertEquals("calm",copy.getJSONObject("_panelVars").getJSONObject("preset").str("tone"))
        assertTrue(Presets.config(settings(copy)).list("prompts").any{it.str("identifier")=="main"})
    }

    @Test fun budgetAndBias(){
        val cfg=JSONObject("""{"openai_max_context":18,"max_tokens":5,"_bias":[{"text":"[123]","value":-10},{"text":" hello","value":2}]}""")
        val out=JSONObject("""{"prompt":[{"content":"hi"},{"content":"one"},{"content":"two"}],"historyIndices":[1,2]}""")
        Tokens.budget(out,cfg)
        assertEquals(1,out.getInt("trimmed"))
        assertFalse(out.getBoolean("overBudget"))
        assertEquals("two",out.list("prompt").last().str("content"))
        val bias=Tokens.bias(cfg)
        assertEquals(2,bias.length())
        assertEquals(-10,bias.getInt("123"))
        Tokens.budget(out.put("historyIndices",JSONArray().put(1)),cfg.put("openai_max_context",10))
        assertTrue(out.getBoolean("overBudget"))
    }

    @Test fun streamMultipleResultsAndThoughts(){
        val sse=listOf(
            """{"choices":[{"index":1,"delta":{"content":"候选"}},{"index":0,"delta":{"reasoning_content":"推理"}}]}""",
            """{"choices":[{"index":0,"delta":{"content":"首选"}}]}""",
            "[DONE]").joinToString(""){"data: "+it+"\n\n"}
        val transport=okhttp3.OkHttpClient.Builder().addInterceptor{chain->
            okhttp3.Response.Builder().request(chain.request()).code(200).protocol(okhttp3.Protocol.HTTP_1_1).message("OK")
                .body(sse.toResponseBody("text/event-stream".toMediaType())).build()
        }.build()
        val p=Presets.starter("测试").put("n",2).put("top_k",64)
        Presets.setBias(p,JSONArray("""[{"text":"[123]","value":12}]"""),"test")
        val call=Model.request(Presets.config(settings(p).put("url","https://example.org/v1")),"",JSONArray(),transport)
        val buffer=okio.Buffer()
        call.request().body!!.writeTo(buffer)
        val body=JSONObject(buffer.readUtf8())
        assertEquals(2,body.getInt("n"))
        assertEquals(64,body.getInt("top_k"))
        assertEquals(12,body.getJSONObject("logit_bias").getInt("123"))
        assertFalse(body.has("secret"))
        val replies=Model.readAll(call){}
        assertEquals(listOf("首选","候选"),replies.map{it.content})
        assertEquals("推理",replies.first().reasoning)
    }

    @Test fun newerDraftSurvivesSavingOlderVersion(){
        val p=Presets.starter("测试")
        val session=PanelSession("","",p,Screen.Chat)
        session.changing()
        assertTrue(session.waiting && session.dirty)
        session.receive("first")
        session.changing()
        session.receive("second")
        session.saved("first",p)
        assertTrue(session.dirty)
        session.saved(session.draft!!,p)
        assertFalse(session.dirty)
        session.changing()
        session.cancelPending()
        assertFalse(session.waiting)
        assertFalse(session.dirty)
        assertEquals("second",session.draft)
    }

    @Test fun localSampleWithBrowser(){
        val path=System.getenv("SAMPLE").orEmpty()
        assumeTrue(path.isNotEmpty())
        val source=File(path)
        val p=Presets.parse(source.readText(),source.name)
        val original=Presets.entries(p).filter{it.optBoolean("enabled")}.map{it.str("identifier")}
        assertEquals(265,p.list("prompts").size)
        assertEquals(87,original.size)
        assertEquals(36,Presets.rules(p).size)
        val data=PresetPanel.data(p)
        assertEquals(1,data.list("scripts").size)
        assertFalse(data.getJSONObject("preset").has("extensions"))
        fun checkPrompt(preset:JSONObject):JSONObject{
            val out=run(preset)
            val rows=out.list("prompt")
            assertTrue(rows.any{it.str("role")=="user" && "今天天气如何" in it.str("content")})
            assertFalse(rows.any{Regex("""\{\{(setvar|getvar|trim|//|random|lastusermessage)""",RegexOption.IGNORE_CASE).containsMatchIn(it.str("content"))})
            assertTrue(out.getInt("tokenCount")>1000)
            assertFalse(out.getBoolean("overBudget"))
            return out
        }
        val before=checkPrompt(p)
        assertTrue(ReplyBody.enabled(p))
        val reply="<thinking>草稿</thinking>\n### 正文\n<time_format>时间</time_format>\n<content>灯塔<!--注释-->亮了。</content>\n<meow_FM>摘要</meow_FM><branches>选项</branches><aftertalk>附注</aftertalk>"
        val received=run(p,reply)
        assertEquals("灯塔亮了。",received.getJSONArray("display").getString(2))
        assertEquals(reply,received.list("messages").last().str("content"))
        val sent=received.list("prompt").first{it.str("role")=="assistant" && it.str("content").contains("灯塔亮了")}.str("content")
        assertFalse(sent.contains("草稿"))
        assertTrue(sent.contains("摘要"))
        val disabled=p.copyJson().put("_rulesOn",false)
        assertFalse(ReplyBody.enabled(disabled))
        assertTrue(run(disabled,reply).getJSONArray("display").getString(2).contains("草稿"))
        val root=File("..").canonicalFile
        val pb=ProcessBuilder("node","tests/panel.cjs").directory(root).redirectError(ProcessBuilder.Redirect.INHERIT)
        pb.environment()["PANEL_URL"]=PANEL_URL
        pb.environment()["NODE_PATH"]=File(root,"build/qa/node_modules").path
        val browser=pb.start()
        val saved=try{
            val session=PanelSession("",data.toString(),p,Screen.Chat)
            browser.outputStream.bufferedWriter().use{it.write(session.payload(0))}
            val text=browser.inputStream.bufferedReader().readText()
            assertTrue(browser.waitFor(45,TimeUnit.SECONDS))
            assertEquals(0,browser.exitValue())
            JSONObject(text)
        }finally {if(browser.isAlive)browser.destroyForcibly()}
        val updated=p.copyJson()
        PresetPanel.apply(updated,saved)
        val restored=Presets.parse(updated.toString(),"restored")
        assertTrue(restored.getJSONObject("_panelVars").getJSONObject("preset").getBoolean("written"))
        assertNotEquals(original,Presets.entries(restored).filter{it.optBoolean("enabled")}.map{it.str("identifier")})
        assertNotEquals(before.list("trace").map{it.str("id")},checkPrompt(restored).list("trace").map{it.str("id")})
        assertEquals(36,Presets.rules(restored).size)
    }
}
