package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

object Presets {
    val numbers=linkedMapOf(
        "openai_max_context" to "上下文长度","openai_max_tokens" to "最大回复长度",
        "temperature" to "温度","top_p" to "Top P","top_k" to "Top K","top_a" to "Top A",
        "min_p" to "Min P","frequency_penalty" to "频率惩罚","presence_penalty" to "存在惩罚",
        "repetition_penalty" to "重复惩罚","seed" to "随机种子 · -1 为随机","n" to "候选回复数")
    val formats=linkedMapOf("wi_format" to "世界书格式 · {0}","scenario_format" to "场景格式",
        "personality_format" to "性格格式","new_chat_prompt" to "新对话","new_example_chat_prompt" to "示例对话",
        "continue_nudge_prompt" to "续写提示","send_if_empty" to "空消息替代文本",
        "impersonation_prompt" to "代写用户回复","assistant_prefill" to "助手预填",
        "assistant_impersonation" to "代写预填","new_group_chat_prompt" to "新群聊","group_nudge_prompt" to "群聊提示")
    val labels=linkedMapOf("main" to "主提示词","worldInfoBefore" to "世界书 · 角色前","personaDescription" to "用户设定",
        "charDescription" to "角色描述","charPersonality" to "角色性格","scenario" to "场景",
        "enhanceDefinitions" to "增强角色定义","nsfw" to "辅助提示词","worldInfoAfter" to "世界书 · 角色后",
        "dialogueExamples" to "示例对话","chatHistory" to "聊天记录","jailbreak" to "历史后指令")
    val markers=labels.keys-setOf("main","nsfw","jailbreak","enhanceDefinitions")
    private val allowed=numbers.keys+formats.keys+setOf(PromptProcessing.key,"max_tokens","names_behavior","stream_openai","continue_prefill",
        "continue_postfix","use_sysprompt","squash_system_messages","show_thoughts","reasoning_effort","verbosity",
        "enable_web_search","stop","system_prompt","system","max_context_unlocked","bias_preset_selected","logit_bias")
    fun active(cfg:JSONObject,chat:JSONObject?=null):JSONObject? =
        if(chat?.has("sessionPreset")==true)chat.optJSONObject("sessionPreset")
        else cfg.optJSONArray("presets")?.optJSONObject(cfg.optInt("activePreset",-1))

    fun selectForChat(cfg:JSONObject,chat:JSONObject,index:Int) {
        when(index) {
            -2 -> chat.remove("sessionPreset")
            -1 -> chat.put("sessionPreset",JSONObject.NULL)
            else -> chat.put("sessionPreset",cfg.getJSONArray("presets").getJSONObject(index).copyJson())
        }
    }

    fun ruleOptions(cfg:JSONObject,chat:JSONObject)=chat.optJSONObject("ruleOptions") ?: cfg.optJSONObject("ruleOptions")
    fun ruleSource(cfg:JSONObject,chat:JSONObject):JSONObject? {
        val options=ruleOptions(cfg,chat)
        return when(options?.str("source")) {
            "off" -> null
            "custom" -> options
            else -> active(cfg,chat)
        }
    }

    fun roleRules(cfg:JSONObject,role:JSONObject):List<JSONObject> =
        if(role.optBoolean("rulesOn",true) && ruleOptions(cfg,role.current())?.optBoolean("includeRole",true)!=false)
            role.list("rules") else emptyList()
    fun starter(name:String):JSONObject {
        val rows=labels.map { (id,label)->
            JSONObject().put("identifier",id).put("name",label).put("role","system").put("system_prompt",true)
                .put("marker",id in markers).put("enabled",id!="enhanceDefinitions")
                .put("content",when(id) {
                    "main" -> "请以 {{char}} 的身份，继续与 {{user}} 的对话。"
                    "enhanceDefinitions" -> "保持角色设定一致，补充契合情境的细节。"
                    else -> ""
                })
        }
        return parse(JSONObject().put("name",name).put("prompts",JSONArray(rows)).put("openai_max_context",16384)
            .put("openai_max_tokens",1024).put("temperature",0.8).put("stream_openai",true)
            .put("wi_format","{0}").put("scenario_format","{{scenario}}").put("personality_format","{{personality}}")
            .put("continue_nudge_prompt","请自然续写上文，不重复已有内容。")
            .put("impersonation_prompt","以 {{user}} 的口吻回复，不要代替 {{char}} 发言。").toString(),name)
    }

    fun parse(raw:String,name:String):JSONObject {
        val root=JSONObject(raw.removePrefix("\uFEFF"))
        val src=root.optJSONObject("data")?.takeIf { it.has("prompts") } ?: root
        require(src.has("prompts") || allowed.any(src::has) || src.has("prompt_order")) { "请选择酒馆对话补全预设 JSON" }
        for(field in listOf(BundledPreset.marker,"secret","api_key","apiKey","proxy_password","custom_include_headers","reverse_proxy")) src.remove(field)
        src.put("name",src.str("name").ifBlank {name.substringBeforeLast('.').ifBlank{"导入的预设"}})
        if(!src.has("openai_max_tokens") && src.has("max_tokens")) src.put("openai_max_tokens",src.optInt("max_tokens"))
        val definitions=src.list("prompts")
        require(!src.has("prompts") || (src.optJSONArray("prompts")?.length()==definitions.size)){"prompts 必须是提示词数组"}
        val seen=hashSetOf<String>()
        definitions.forEachIndexed {i,p->
            val id=p.str("identifier").ifBlank{p.str("id").ifBlank{UUID.randomUUID().toString()}}
            require(seen.add(id)){"提示词标识重复，请检查第 "+(i+1)+" 项"}
            p.put("identifier",id)
        }
        src.put("prompts",JSONArray(definitions))
        val list=src.optJSONArray("prompt_order")
        if(list!=null && list.length()>0 && list.optJSONObject(0)?.has("order")==false)
            src.put("prompt_order",JSONArray().put(JSONObject().put("character_id",100001).put("order",list)))
        if(src.list("prompt_order").isEmpty() && definitions.isNotEmpty()){
            val arr=JSONArray()
            for(p in definitions) arr.put(JSONObject().put("identifier",p.str("identifier")).put("enabled",p.optBoolean("enabled",true)))
            src.put("prompt_order",JSONArray().put(JSONObject().put("character_id",100001).put("order",arr)))
            if(definitions.none {it.str("identifier") in markers}) src.put("_appendHistory",true)
        }
        val ext=src.optJSONObject("extensions") ?: JSONObject()
        val binding=ext.optJSONObject("SPreset")?.optJSONObject("RegexBinding")
        val rules=(ext.list("regex_scripts")+src.list("regex_scripts")+binding?.list("regexes").orEmpty())
            .distinctBy{it.str("id").ifBlank{it.str("scriptName")+"\n"+it.str("findRegex")+"\n"+it.str("replaceString")}}
        if(rules.isNotEmpty()) src.put("extensions",ext.put("regex_scripts",JSONArray(rules)))
        return src
    }

    fun block(p:JSONObject):JSONObject? {
        val blocks=p.list("prompt_order")
        return blocks.firstOrNull{it.optInt("character_id")==100001} ?: blocks.lastOrNull()
    }
    fun entries(p:JSONObject):List<JSONObject> {
        block(p)?.let{return it.list("order")}
        val legacy=p.optJSONArray("order")
        val defs=p.list("prompts")
        return if(legacy!=null && legacy.length()>0) (0 until legacy.length()).map { i->
            val id=legacy.optString(i)
            JSONObject().put("identifier",id).put("enabled",defs.find {it.str("identifier")==id}?.optBoolean("off")!=true)
        } else defs.map {JSONObject().put("identifier",it.str("identifier")).put("enabled",!it.optBoolean("off"))}
    }
    fun setOrder(p:JSONObject,rows:List<JSONObject>) {
        val b=block(p) ?: JSONObject().put("character_id",100001).also{p.put("prompt_order",JSONArray().put(it))}
        b.put("order",JSONArray(rows))
    }
    fun setEnabled(p:JSONObject,id:String,on:Boolean) {
        if(on) BundledPreset.selectGroup(p,id)
        val entry=entries(p).firstOrNull {it.str("identifier")==id}
        if(entry==null || block(p)==null) {
            val rows=entries(p).toMutableList()
            val found=rows.find{it.str("identifier")==id} ?: JSONObject().put("identifier",id).also{rows.add(it)}
            found.put("enabled",on)
            setOrder(p,rows)
        } else entry.put("enabled",on)
        p.list("prompts").find{it.str("identifier")==id}?.apply {put("enabled",on);remove("off")}
    }
    fun rules(p:JSONObject)=p.optJSONObject("extensions")?.list("regex_scripts").orEmpty()
    fun setRules(p:JSONObject,rules:List<JSONObject>) {
        val ext=p.optJSONObject("extensions") ?: JSONObject().also{p.put("extensions",it)}
        val a=JSONArray(rules)
        ext.put("regex_scripts",a)
        if(p.has("regex_scripts")) p.put("regex_scripts",a)
        ext.optJSONObject("SPreset")?.optJSONObject("RegexBinding")?.put("regexes",a)
    }
    fun mergePrompts(p:JSONObject,raw:String) {
        val imported=parse(raw,"提示词")
        require(imported.list("prompts").isNotEmpty()){"文件没有提示词"}
        val defs=(p.list("prompts")+imported.list("prompts")).associateBy{it.str("identifier")}
        val order=entries(imported)
        val ids=order.map {it.str("identifier")}.toSet()
        setOrder(p,order+entries(p).filterNot{it.str("identifier") in ids})
        p.put("prompts",JSONArray(defs.values.toList()))
    }
    fun exportPrompts(p:JSONObject)=JSONObject().put("version",1).put("type","full").put("data",
        JSONObject().put("prompts",p.getJSONArray("prompts")).put("prompt_order",JSONArray(entries(p))))

    fun groups(p:JSONObject):JSONObject {
        val groups=p.optJSONObject("bias_presets") ?: JSONObject()
        return groups
    }
    fun bias(p:JSONObject):JSONArray = groups(p).optJSONArray(p.str("bias_preset_selected"))
        ?: p.optJSONArray("_bias") ?: JSONArray()
    fun setBias(p:JSONObject,rows:JSONArray,name:String=p.str("bias_preset_selected")) {
        val key=name.trim().takeUnless{it.isNullOrBlank() || it=="Default (none)"} ?: "自定义"
        val groups=groups(p)
        p.optJSONArray("_bias")?.let {if(!groups.has("自定义"))groups.put("自定义",it)}
        p.remove("_bias")
        p.put("bias_presets",groups.put(key,rows)).put("bias_preset_selected",key)
    }

    fun config(settings:JSONObject,chat:JSONObject?=null):JSONObject {
        val preset=active(settings,chat) ?: return settings
        val output=JSONObject()
        for(k in settings.keys()) if(k!="presets") output.put(k,settings.opt(k))
        val cc=JSONObject()
        output.put("_bias",bias(preset))
        if(!preset.isNull(PromptProcessing.key)) output.put(PromptProcessing.key,PromptProcessing.mode(preset))
        for(k in allowed) if(!preset.isNull(k)) cc.put(k,preset.get(k))
        val enabled=entries(preset).filter {it.optBoolean("enabled",true)}.map{it.str("identifier")}
        val defs=preset.list("prompts").filter{!it.optBoolean("off") && it.str("identifier") in enabled}
        val strict=block(preset)!=null && !preset.optBoolean("_appendHistory")
        cc.put("strict",strict)
        val prompts=if(BundledPreset.isMeow(preset)) BundledPreset.nativePrompts(defs) else defs
        output.put("cc",cc).put("prompts",JSONArray(prompts)).put("order",JSONArray(enabled))
        for(k in numbers.keys+setOf("stop","reasoning_effort","verbosity","logit_bias","enable_web_search","show_thoughts"))
            if(!cc.isNull(k)) output.put(k,cc.get(k))
        if(cc.has("stream_openai")) output.put("stream",cc.optBoolean("stream_openai"))
        val max=cc.optInt("openai_max_tokens",cc.optInt("max_tokens"))
        if(max>0) output.put("max_tokens",max)
        val sys=cc.str("system_prompt").ifBlank{cc.str("system")}
        if(sys.isNotEmpty()) output.put("system",sys)
        return output
    }
}
