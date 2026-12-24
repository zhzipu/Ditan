package dev.tavern.nativechat

import org.json.JSONObject

/** SillyTavern postProcessPrompt for the text-only message pipeline. */
object PromptProcessing {
    const val key = "custom_prompt_post_processing"
    const val inherit = "inherit"
    val labels = linkedMapOf(
        "" to "无",
        "merge_tools" to "合并连续同角色 · 保留工具",
        "semi_tools" to "半严格 · 保留工具",
        "strict_tools" to "严格 · 保留工具",
        "merge" to "合并连续同角色",
        "semi" to "半严格 · 角色交替",
        "strict" to "严格 · 用户优先、角色交替",
        "single" to "单条用户消息"
    )

    fun mode(cfg: JSONObject): String = when (val value = cfg.str(key)) {
        "claude" -> "merge"
        in labels -> value
        else -> ""
    }

    fun process(rows:List<JSONObject>, mode:String, user:String, character:String):List<JSONObject> {
        if (mode.isEmpty() || mode !in labels) return rows
        val tools = mode.endsWith("_tools")
        val type = mode.removeSuffix("_tools")
        val merged = mutableListOf<JSONObject>()
        var buffer = StringBuilder()
        fun flush() {
            merged.lastOrNull()?.put("content", buffer.toString())
            buffer = StringBuilder()
        }
        for (original in rows) {
            var role = original.str("role")
            val name = original.str("name")
            var text = original.str("content")
            fun prefix(value:String) {
                if (value.isNotEmpty() && !text.startsWith("$value: ")) text = "$value: $text"
            }
            if (role == "system") {
                when (name) {
                    "example_user" -> prefix(user)
                    "example_assistant" -> prefix(character)
                }
            } else prefix(name)
            if (!tools && role == "tool") role = "user"
            if (type == "single") {
                when (role) {
                    "assistant" -> prefix(character)
                    "user" -> prefix(user)
                }
                role = "user"
            } else if (type != "merge" && role == "system" && merged.firstOrNull()?.let {
                    merged.size > 1 || it.str("role") != "system"
                } == true) role = "user"
            if (merged.lastOrNull()?.str("role") == role && role != "tool" && text.isNotEmpty()
                && !(tools && original.has("tool_calls"))) {
                buffer.append("\n\n").append(text)
            } else {
                flush()
                val row = JSONObject()
                for (k in original.keys()) {
                    if (k == "name" || (!tools && (k == "tool_calls" || k == "tool_call_id"))) continue
                    row.put(k, original.opt(k))
                }
                merged.add(row.put("role", role))
                buffer.append(text)
            }
        }
        flush()
        val start = if (merged.firstOrNull()?.str("role") == "system") 1 else 0
        if (merged.isEmpty() || (type == "strict" && merged.getOrNull(start)?.str("role") != "user")) {
            merged.add(start, JSONObject().put("role","user").put("content","Let's get started."))
        }
        return merged
    }
}
