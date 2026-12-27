package dev.tavern.nativechat

import org.json.JSONObject

class Engine(private val code: String,private val evaluateOnHost:((ByteArray)->ByteArray?)?=null) {
    init { if(evaluateOnHost==null) System.loadLibrary("tavern") }
    private external fun evaluate(input: ByteArray): ByteArray?

    private fun invokeEngine(args:JSONObject):JSONObject {
        val source = code + "\nrunTavern(JSON.parse(" + JSONObject.quote(args.toString()) + "))"
        val result = (evaluateOnHost ?: ::evaluate)(source.encodeToByteArray()) ?: error("处理超时或内容过大，请关闭相关插件或缩短对话")
        return JSONObject(result.decodeToString())
    }

    // No write pass, events, world book, or prompt construction for a visible card.
    internal fun displayCard(args:JSONObject):String =
        invokeEngine(args.put("event","CARD_DISPLAY")).getString("result")

    fun run(role: JSONObject, config: JSONObject, event: String = "", index: Int = -1, button: String = "", mode:String="normal",
            collectHistory:Boolean=false): JSONObject {
        val chat=role.current()
        val settings=Presets.config(config,chat)
        val original=chat.list("messages")
        val clean=org.json.JSONArray()
        for(row in original) clean.put(JSONObject().put("role",row.str("role")).put("content",row.str("content")))
        val args = JSONObject().put("profile", role.profile())
            .put("chat",JSONObject().put("messages",clean).put("vars",chat.getJSONObject("vars")))
            .put("cc",settings.optJSONObject("cc")).put("mode",mode)
            .put("prompts",settings.optJSONArray("prompts")).put("order",settings.optJSONArray("order"))
            .put("persona",settings.str("persona")).put("note",chat.str("note"))
            .put("recursive",settings.optBoolean("recursive",false))
            .put("user", settings.getString("user")).put("system", settings.str("system"))
            .put("scanDepth", settings.optInt("scanDepth", 4)).put("limit", settings.optInt("limit", 40))
            .put("event", event).put("index", index).put("button", button)
        val wiStarts=JSONObject()
        original.forEachIndexed { i,row->
            val keys=row.optJSONArray("wiStarts") ?: return@forEachIndexed
            for(j in 0 until keys.length())wiStarts.put(keys.getString(j),i)
        }
        val worldOn=role.optBoolean("worldOn",true) && event!="REGEX_TEST"
        val entries=if(worldOn) WorldBooks.active(role,settings) else emptyList()
        for(e in entries) if(!e.optBoolean("disable"))e.put("_tokens",Tokens.worldSize(e.str("content"),settings.str("model")))
        args.put("world",org.json.JSONArray(entries)).put("worldOn",worldOn)
            .put("wi",settings.optJSONObject("wi")).put("wiStarts",wiStarts)
            .put("chatId",chat.str("id")).put("context",settings.optInt("openai_max_context",16384))
        for (key in listOf("rules","scripts")) {
            args.put(key, role.getJSONArray(key)).put(key+"On", role.optBoolean(key+"On", true))
        }
        val preset=Presets.active(config,chat)
        val source=Presets.ruleSource(config,chat)
        val bodyOnly=event!="REGEX_TEST" && ReplyBody.enabled(source)
        if(bodyOnly){
            val bodies=JSONObject()
            original.forEachIndexed{i,row->
                if(row.str("role")=="assistant"){
                    val text=row.str("content")
                    val body=ReplyBody.extract(text)
                    if(body!=text)bodies.put(i.toString(),body)
                }
            }
            args.put("bodies",bodies)
        }
        if(preset!=null && event!="REGEX_TEST") {
            val vars=preset.optJSONObject("_panelVars")
            args.put("presetVars",vars?.optJSONObject("preset") ?: preset.optJSONObject("extensions")
                ?.optJSONObject("tavern_helper")?.optJSONObject("variables")).put("globalVars",vars?.optJSONObject("global"))
        }
        if(event!="REGEX_TEST") {
            val shared=source?.takeIf{it.optBoolean("_rulesOn",true)}?.let(Presets::rules).orEmpty()
            val combined=(shared+Presets.roleRules(config,role)).filterNot{it.optBoolean("disabled")}
            args.put("rules",org.json.JSONArray(combined)).put("rulesOn",combined.isNotEmpty())
        }
        if(Compression.enabled(config,chat) && event!="REGEX_TEST") {
            val prefs=Compression.options(config,chat)!!
            val memory=Compression.valid(config,role)
            val pins=original.indices.filter { original[it].optBoolean("pinned") }
            if(prefs.optBoolean("pins",true))args.put("pins",org.json.JSONArray(pins))
            if(Compression.mode(prefs)=="recall")args.put("recall",prefs.optInt("recall",3).coerceIn(1,8))
            args.put("compactCount",memory?.optInt("count") ?: 0).put("summary",memory?.let { Compression.render(it,prefs) })
                .put("collectHistory",collectHistory)
        }
        val out = invokeEngine(args)
        if(bodyOnly) {
            val display=out.getJSONArray("display")
            out.list("messages").forEachIndexed { i,row->
                if(row.str("role")=="assistant" && row.str("content")!=original.getOrNull(i)?.str("content"))
                    display.put(i,ReplyBody.extract(display.optString(i)))
            }
        }
        if (event.isNotEmpty() && event!="REGEX_TEST") {
            val rows = out.getJSONArray("messages")
            require(rows.length() == rows.objects().size && rows.objects().all {
                it.str("role") in listOf("user","assistant") && it.opt("content") is String
            }) { "脚本返回了无效的消息" }
            rows.objects().forEachIndexed { i,row ->
                val old=original.getOrNull(i)
                if(old!=null) {
                    old.put("content",row.str("content"))
                    rows.put(i,old)
                }
            }
            chat.put("messages",rows).put("vars",out.getJSONObject("vars")).touch()
        }
        if(event!="REGEX_TEST") {
            val modeId=PromptProcessing.mode(settings)
            val api=CompletionApi.from(settings)
            out.put(PromptProcessing.key,modeId).put("api",api.id)
            if(preset!=null || modeId.isNotEmpty() || api==CompletionApi.TEXT || args.has("compactCount"))
                Tokens.budget(out,settings,role.name())
        }
        return out
    }
}
