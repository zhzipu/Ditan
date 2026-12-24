package dev.tavern.nativechat

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BundledPresetTest {
    private fun source():String {
        val local=File("src/debug/assets",BundledPreset.file)
        org.junit.Assume.assumeTrue("Optional local preset",local.isFile)
        return local.readText()
    }

    @Test fun presetCommentsWithNestedMacros() {
        fun render(text:String):String {
            val row=JSONObject().put("identifier","entry").put("content",text)
            val cleaned=BundledPreset.nativePrompts(listOf(row)).single().str("content")
            assertEquals(text,row.str("content"))
            return cleaned
        }
        assertEquals("甲乙{{user}}",render("甲{{//备注 {{char}}\r\n下一行}}乙{{//第二处}}{{user}}"))
        assertEquals("保留{{//未结束",render("保留{{//未结束"))
        assertEquals("{{user}}",render("{{user}}"))
    }

    @Test fun firstRunAndOptOut() {
        val cfg=JSONObject()
        assertTrue(BundledPreset.installOnce(cfg){null})
        val p=Presets.active(cfg)!!
        assertEquals("默认预设",p.str("name"))
        assertTrue(BundledPreset.isBuiltIn(p))
        assertFalse(BundledPreset.isMeow(p))
        assertTrue(Presets.entries(p).any{it.str("identifier")=="chatHistory"})
        assertEquals(1024,Presets.config(cfg).getInt("max_tokens"))
        p.put("name","自选").put("temperature",0.35)
        cfg.put("activePreset",-1)
        assertFalse(BundledPreset.installOnce(cfg){error("reinstall")})
        assertNull(Presets.active(cfg))
        assertEquals("自选",cfg.list("presets").single().str("name"))
    }

    @Test fun updateOnlyRenamesOriginalBundledName() {
        val preset=JSONObject().put(BundledPreset.marker,BundledPreset.file).put("name",BundledPreset.file.removeSuffix(".json")).put("_bodyOnly",false)
        val cfg=JSONObject().put("presets",JSONArray().put(preset))
        assertTrue(BundledPreset.installOnce(cfg){error("reinstall")})
        assertEquals("默认预设",preset.str("name"))
        assertFalse(preset.getBoolean("_bodyOnly"))
        preset.put("name","我的预设")
        assertFalse(BundledPreset.installOnce(cfg){error("reinstall")})
        assertEquals("我的预设",preset.str("name"))
    }

    @Test fun migrationKeepsOldSelection() {
        val existing=Presets.starter("原预设")
        val cfg=JSONObject().put("presets",JSONArray().put(existing)).put("activePreset",0)
        assertTrue(BundledPreset.installOnce(cfg){null})
        assertSame(existing,Presets.active(cfg))
        assertFalse(BundledPreset.installOnce(cfg){null})
        assertEquals(2,cfg.list("presets").size)
        val roundTrip=Presets.parse(cfg.list("presets").last().toString(),"copy")
        assertFalse(BundledPreset.isBuiltIn(roundTrip))
        assertFalse(BundledPreset.isMeow(roundTrip))
    }

    @Test fun importedAndBuiltInOpenWithoutRemoteScripts() {
        val builtIn=BundledPreset.create(source())
        assertEquals(56,builtIn.list("prompts").size)
        assertEquals(8,Presets.rules(builtIn).size)
        assertTrue(ReplyBody.enabled(builtIn))
        assertEquals(38,Presets.entries(builtIn).count{it.optBoolean("enabled",true)})
        assertFalse(builtIn.getJSONObject("extensions").has("SPreset"))
        for(p in listOf(builtIn,Presets.parse(source(),"renamed.json"))) {
            val data=PresetPanel.data(p)
            assertTrue(data.list("scripts").isEmpty())
            val draft=data.getJSONObject("preset")
            val options=BundledPreset.options(draft)
            assertEquals(9,options.map{it.group}.distinct().size)
            assertEquals(27,options.size)
            val style=options.single{it.title=="自定义文风"}
            val word=options.single{it.title.startsWith("字数要求")}
            BundledPreset.editOption(draft,style,"测试自选风格")
            BundledPreset.editOption(draft,word,"只写二百字")
            draft.put("_bodyOnly",false)
            PresetPanel.apply(p,data)
            assertFalse(ReplyBody.enabled(p))
            assertEquals(style.id,BundledPreset.options(p).single{it.group==style.group && it.enabled}.id)
            assertTrue(p.list("prompts").first{it.str("identifier")=="SPresetSettings"}.str("content").length>100000)
            val cfg=JSONObject().put("presets",JSONArray().put(p)).put("activePreset",0)
            val text=Presets.config(cfg).list("prompts").joinToString("\n"){it.str("content")}
            assertTrue(text.contains("测试自选风格") && text.contains("只写二百字"))
            for(key in listOf("catgodml","run_tool_replacement","soliumbra_reply","{{//","<|merge|>","前面的【用户"))assertFalse(key,text.contains(key))
        }
    }

    @Test fun meowReplyIsTextOnly() {
        val raw="<think_nya>隐藏</think_nya><report_nya~>说明</report_nya~><game>海风</game><options>选择</options><summary>概括</summary><comment>留言</comment>"
        for(i in 0..raw.length)assertTrue("海风".startsWith(ReplyBody.extract(raw.take(i),true)))
        assertEquals("海风",ReplyBody.extract(raw))
        assertEquals("平静",ReplyBody.extract("<think_nya>草稿</think_nya>平静<comment>留言</comment>"))
    }
}
