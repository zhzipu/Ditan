package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject

enum class CompletionApi(val id:String, val label:String, val suffix:String) {
    CHAT("chat", "对话补全", "/chat/completions"),
    TEXT("text", "文本补全", "/completions");

    fun putPrompt(body:JSONObject,rows:JSONArray):JSONObject = when(this) {
        CHAT -> body.put("messages",rows)
        TEXT -> body.put("prompt",textPrompt(rows.objects()))
    }

    companion object {
        const val defaultTextLimit=512
        fun from(config:JSONObject) = if(config.str("api")==TEXT.id) TEXT else CHAT

        // Same text conversion as SillyTavern's convertTextCompletionPrompt.
        fun textPrompt(rows:List<JSONObject>) = rows.joinToString("\n",postfix="\nassistant:") { m ->
            val prefix=if(m.str("role")=="system") m.str("name").ifBlank { "System" } else m.str("role")
            prefix+": "+m.str("content")
        }
    }
}
