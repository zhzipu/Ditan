package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject

/** One immutable conversation snapshot. Only visible assistant rows request a projection. */
internal class CardSession(
    private val engine:Engine, private val role:JSONObject,
    private val settings:JSONObject, private val rows:List<JSONObject>
) {
    private val preset by lazy { Presets.active(settings) }
    private val bodyOnly by lazy { ReplyBody.enabled(preset) }
    private val cache=LinkedHashMap<Int,List<CardBlock>?>(24,.75f,true)
    private val local by lazy { if(role.optBoolean("rulesOn",true)) role.list("rules") else emptyList() }
    private val moon by lazy {
        local.any { it.str("replaceString").contains("xh-wrap") && it.str("findRegex").contains("<时间天气>") }
    }
    private val images by lazy {
        if(!moon) emptyMap() else buildMap {
            for(r in local) {
                if(r.optBoolean("disabled") || !r.optBoolean("markdownOnly"))continue
                val tag=mediaTags[r.str("scriptName")] ?: continue
                val url=imageTemplate.find(r.str("replaceString"))?.value ?: continue
                put(tag,url)
            }
        }
    }
    private val rules by lazy {
        val global=preset?.takeIf{it.optBoolean("_rulesOn",true)}?.let(Presets::rules).orEmpty()
        // Keep depth-based TTL removal and any additional display filters, not the large web templates.
        (global + local.filterNot { moon && it.str("scriptName") in moonTemplates && it.str("replaceString").isNotEmpty() })
            .filter { it.optBoolean("markdownOnly") && !it.optBoolean("disabled") }
    }
    private fun visible(row:JSONObject):String {
        val text=row.str("content")
        if(row.str("role")!="assistant")return text
        return if(bodyOnly) ReplyBody.extract(text) else NativeCards.withoutThoughts(text)
    }

    // Last-message macros need at most the latest row for each speaker, never the full history.
    private val recent by lazy {
        val ids=listOf("assistant","user").map { role -> rows.indexOfLast{it.str("role")==role} }
        JSONArray(ids.filter{it>=0}.sorted().map { i ->
            JSONObject().put("role",rows[i].str("role")).put("content",visible(rows[i]).take(NativeCards.LIMIT))
        })
    }
    private val profile by lazy {
        val fields=JSONObject()
        for(k in listOf("name","description","personality","scenario")) fields.put(k,role.profile().str(k))
        fields
    }
    private fun render(i:Int):List<CardBlock>? {
        val row=rows[i]
        if(row.str("role")!="assistant" || row.str("content").length>NativeCards.LIMIT)return null
        val text=visible(row)
        if(text.isBlank())return null
        val depth=rows.lastIndex-i
        val active=rules.filter {
            depth>=it.optInt("minDepth",-1) && (it.optInt("maxDepth",-1)<0 || depth<=it.optInt("maxDepth"))
        }
        if('<' !in text && "{{" !in text && active.none {
            val replacement=it.str("replaceString")
            '<' in replacement || "{{" in replacement
        })return null
        val html=if(active.isEmpty() && !text.contains("{{")) text else {
            val chat=JSONObject().put("messages",recent).put("vars",role.current().optJSONObject("vars") ?: JSONObject())
            engine.displayCard(JSONObject().put("profile",profile).put("user",settings.str("user"))
                .put("persona",settings.str("persona")).put("chat",chat).put("lastIndex",rows.lastIndex)
                .put("rules",JSONArray(active)).put("rulesOn",active.isNotEmpty()).put("depth",depth).put("text",text))
        }
        return NativeCards.parse(html,images)
    }

    fun cached(i:Int)=synchronized(cache) { cache[i] }

    fun load(i:Int):List<CardBlock>? {
        synchronized(cache) { if(cache.containsKey(i))return cache[i] }
        val blocks=try { render(i) } catch(_:Exception) { null }
        synchronized(cache) {
            cache[i]=blocks
            if(cache.size>24)cache.remove(cache.keys.first())
        }
        return blocks
    }

    private companion object {
        val mediaTags=mapOf("好的CG插图" to "CG","JPG" to "JG","GIF" to "GF","朋友圈图片" to "图片")
        val imageTemplate=Regex("""https://files\.catbox\.moe/\$1\.(?:png|jpg|gif)""")
        val moonTemplates=setOf("好的CG插图","JPG","GIF","月见璃","群聊内容","群聊用户","论坛","群聊内容 底",
            "朋友圈内容 底","状态栏","状态栏，部分","朋友圈标题","朋友圈转发","图片描述","朋友圈图片","朋友圈收藏",
            "朋友圈视频","朋友圈时间","朋友圈评价","朋友圈回复","朋友圈内容","朋友圈点赞")
    }
}
