package dev.tavern.nativechat

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import org.json.JSONArray

class ReplyBodyTest {
    @Test fun bodyAndHistory(){
        val raw="<think>构思</think>\n### 正文\n<content><p>甲</p><p>乙<!-- 计数 --></p></content>\n<aftertalk>附注</aftertalk>"
        assertEquals("甲\n乙",ReplyBody.extract(raw))
        val msg=JSONObject().put("content",raw).put("role","assistant")
        val chat=JSONObject().put("messages",JSONArray().put(msg))
        assertEquals("甲 乙",chat.snippet(true))
        assertEquals(raw,msg.str("content"))
        msg.put("role","user")
        assertTrue(chat.snippet(true).contains("构思"))
    }
    @Test fun brokenAndAlternateFormats(){
        val cases=mapOf(
            "<thinking>思考还没结束" to "",
            "分析</THINKING>夜雨" to "夜雨",
            "<cot>推演</cot>正文" to "正文",
            "<thinking>草稿<cot>计划</thinking>### 正文\n<content>月光" to "月光",
            "<thinking>草稿### 正文\n<content>月光</content><meow_FM>附录" to "月光",
            "普通回复 1 < 2，3 > 1" to "普通回复 1 < 2，3 > 1",
            "开场<time_format>时间</time_format><now_plot>甲</now_plot><branches>选项</branches>" to "甲",
            "### 正文\n第一行\n<aftertalk who=\"A\">附注</aftertalk>第二行" to "第一行\n第二行",
            "<content>甲</content>附加内容<content>乙</content>" to "甲\n乙",
            "<content>甲<think>想法</think>乙</content>" to "甲乙"
        )
        for((raw,expected) in cases)assertEquals(raw,expected,ReplyBody.extract(raw))
    }
    @Test fun everyPartialPrefix(){
        val raw="<thinking>草稿中提到<content>占位</content></thinking>\n### 正文\n<content>海上<!--注释-->的灯</content><branches>选项</branches>"
        for(size in 1..raw.length){
            val result=ReplyBody.extract(raw.take(size),streaming=true)
            assertTrue("unexpected prefix at $size · $result","海上的灯".startsWith(result))
        }
        assertEquals("海上的灯",ReplyBody.extract(raw,true))
        assertEquals("海上的灯",ReplyBody.extract(raw))
        assertEquals("",ReplyBody.extract("未标记的草稿",true))
        assertEquals("普通回答",ReplyBody.extract("普通回答"))
    }
    @Test fun profileDetectionAndSwitch(){
        val p=Presets.starter("三人逆行13")
        assertTrue(ReplyBody.enabled(p))
        assertFalse(ReplyBody.enabled(p.put("_bodyOnly",false)))
        assertFalse(ReplyBody.enabled(p.put("_bodyOnly",true).put("_rulesOn",false)))
        assertFalse(ReplyBody.enabled(Presets.starter("普通预设")))
        assertFalse(ReplyBody.enabled(null))
    }
}
