package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MemoryTest {
    private val prefs=Compression.defaults().put("enabled",true).put("keep",2).put("model","cheap")
    private val cfg=JSONObject().put("compression",prefs).put("user","甲").put("model","main")
    private val role=Cards.parse("""{"name":"乙","first_mes":"海边的约定"}""".encodeToByteArray(),"甲")
    private val chat=role.current()
    private fun append(text:String,who:String="user") {
        chat.rows().put(JSONObject().put("role",who).put("content",text))
    }
    private val engine=Engine(File("src/main/assets/engine.js").readText()){src->
        val proc=ProcessBuilder("node","-e","eval(require('fs').readFileSync(0,'utf8')).then(x=>process.stdout.write(x))").start()
        proc.outputStream.use{it.write(src)}
        val result=proc.inputStream.readBytes()
        check(proc.waitFor()==0)
        result
    }
    @Test fun mergeOldScenesAndRecallFilteredOriginals() {
        chat.rows().getJSONObject(0).put("pinned",true)
        role.put("rules",JSONArray("""[{"findRegex":"密文","replaceString":"礼物","promptOnly":true,"placement":[2]}]"""))
        append("密文是蓝色海螺"+"过去的日子".repeat(50),"assistant")
        repeat(5) { i ->
            append(if(i==4)"那份礼物是什么" else "第 $i 天")
            append("风景".repeat(120),"assistant")
            val result=engine.run(role,cfg,collectHistory=true)
            val plan=Compression.plan(cfg,role,result,true)!!
            assertEquals(i==4,plan.merge)
            assertEquals("cheap",plan.config.str("model"))
            assertEquals(800,plan.config.optInt("max_tokens"))
            assertEquals((i+1)*2,plan.count)
            assertFalse(plan.rows.toString().contains("密文"))
            Compression.store(cfg,role,plan,"""{"scene":"剧情$i","state":"在海边$i","chapter":"回顾前四段"}""")
        }
        val memory=Compression.valid(cfg,role)!!
        assertEquals(5,memory.list("scenes").size)
        assertEquals(8,memory.getInt("through"))
        val result=engine.run(role,cfg)
        val prompt=result.getJSONArray("prompt").toString()
        for(s in listOf("回顾前四段","剧情4","在海边4","海边的约定","礼物是蓝色海螺"))assertTrue(s,prompt.contains(s))
        for(s in listOf("密文","剧情0","在海边3"))assertFalse(s,prompt.contains(s))
        assertEquals(1,result.getInt("recalled"))
        assertEquals(1,result.getInt("pinned"))
        prefs.put("keep",6)
        assertNull(Compression.valid(cfg,role))
        prefs.put("keep",2)
        prefs.put("mode","layers").put("state",false).put("pins",false)
        val layers=engine.run(role,cfg).getJSONArray("prompt").toString()
        for(s in listOf("蓝色海螺","在海边4","海边的约定"))assertFalse(s,layers.contains(s))
        role.getJSONArray("rules").getJSONObject(0).put("replaceString","新规则")
        assertNull(Compression.valid(cfg,role))
        role.branch(3)
        assertFalse(role.current().has("summary"))
        assertTrue(role.current().rows().getJSONObject(0).optBoolean("pinned"))
    }

    @Test fun sessionModelAndFollowChatApplyToAutomaticAndManualCompression() {
        append("白浪".repeat(150))
        append("最近两条")
        append("今天")
        val prepared=JSONObject().put("compressionRows",chat.rows()).put("trimmed",1)
        fun checkModel(expected:String) {
            for(force in listOf(false,true)) {
                val plan=checkNotNull(Compression.plan(cfg,role,prepared,force))
                assertEquals(expected,plan.config.str("model"))
            }
        }
        checkModel("cheap")
        val form=CompressionForm(prefs)
        form.model="  session  "
        chat.put("compression",form.save(true))
        checkModel("session")
        assertEquals("main",cfg.str("model"))
        form.model=""
        chat.put("compression",form.save(true))
        checkModel("main")
        cfg.put("model","other")
        checkModel("other")
        chat.remove("compression")
        checkModel("cheap")
    }

    @Test fun contextTriggerAndMalformedSummary() {
        append("白浪".repeat(150))
        append("保留的消息")
        append("今天")
        val prepared=JSONObject().put("compressionRows",chat.rows()).put("budget",2000).put("tokenCount",1499)
        assertNull(Compression.plan(cfg,role,prepared))
        val plan=Compression.plan(cfg,role,prepared.put("tokenCount",1500))!!
        assertFalse(plan.rows.toString().contains("保留的消息"))
        assertTrue(runCatching { Compression.store(cfg,role,plan,"""{"scene":"缺少状态"}""") }.isFailure)
        assertFalse(chat.has("summary"))
        prefs.put("enabled",false)
        assertNull(Compression.plan(cfg,role,prepared,true))
    }

    @Test fun budgetDropsExcerptsBeforePinsAndProtectsLatest() {
        fun budget(cap:Int):String {
            val out=JSONObject().put("prompt",JSONArray(listOf("已标记","长摘录".repeat(100),"旧消息","最新发言").map {
                JSONObject().put("role","user").put("content",it)
            })).put("historyIndices",JSONArray(listOf(2,3))).put("pinnedIndices",JSONArray(listOf(0)))
                .put("recallIndices",JSONArray(listOf(1)))
            Tokens.budget(out,cfg.put("openai_max_context",cap))
            assertEquals(0,out.getInt("recalled"))
            return out.getJSONArray("prompt").toString()
        }
        assertTrue(budget(60).contains("已标记"))
        assertFalse(budget(60).contains("长摘录"))
        assertTrue(budget(10).contains("最新发言"))
    }
}
