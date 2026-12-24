package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject

/** Public builds start with the editable native preset. Local builds may supply an optional asset. */
object BundledPreset {
    const val file = "Meowssiah-2.1.9-3.json"
    private const val displayName = "默认预设"
    const val marker = "_nativeBundled"
    const val textMode = "_meowText"

    fun isBuiltIn(p:JSONObject) = p.str(marker) in setOf("starter",file)

    fun isMeow(p:JSONObject)=p.optBoolean(textMode) || p.list("prompts").any {
        it.str("content").contains("<<<|catgodml|enableMenu>>>") && it.str("identifier")!="catgod-macro-tutorial-doc"
    }

    fun create(raw:String? = null):JSONObject {
        if (raw == null) return Presets.starter(displayName).put(marker,"starter")
        val p=Presets.parse(raw,file)
        // Use native switches and regexes. The web extension's remote loader, upload
        // settings and request interception code have no role in a native request.
        val ext=p.getJSONObject("extensions")
        ext.remove("tavern_helper")
        ext.remove("SPreset")
        return p.put("name",displayName).put(marker,file).put(textMode,true).put("_bodyOnly",true)
    }

    fun installOnce(cfg:JSONObject,source:()->String?):Boolean {
        val installed = cfg.list("presets").firstOrNull(::isBuiltIn)
        if (installed != null) {
            if (installed.str("name") != file.removeSuffix(".json")) return false
            installed.put("name", displayName)
            return true
        }
        val previous=Presets.active(cfg)
        val items=cfg.optJSONArray("presets") ?: JSONArray()
        items.put(create(source()))
        cfg.put("presets",items)
        if(previous==null) cfg.put("activePreset",items.length()-1)
        return true
    }

    private val labelDecorations by lazy { Regex("""^[^0-9a-zA-Z\u4e00-\u9fff<]+|<[^>]+>""") }
    private val control by lazy { Regex("""<<<\|catgodml\|(radio|menu):([^:>]+):(.+?)>>>""") }
    data class Option(val id:String,val title:String,val group:String,val single:Boolean,val enabled:Boolean,
                      val value:String,val marker:String)

    fun options(p:JSONObject):List<Option> {
        val defs=p.list("prompts").associateBy{it.str("identifier")}
        return Presets.entries(p).mapNotNull { entry->
            val id=entry.str("identifier")
            if(id=="catgod-macro-tutorial-doc")return@mapNotNull null
            val text=defs[id]?.str("content")?:return@mapNotNull null
            val match=control.find(text)?:return@mapNotNull null
            val (type,group,title)=match.destructured
            val label=title.replace(labelDecorations,"")
            val value=text.replaceFirst(match.value,"").trim()
            Option(id,label,group,type=="radio",entry.optBoolean("enabled",true),value,match.value)
        }
    }

    fun editOption(p:JSONObject,option:Option,value:String) {
        val def=p.list("prompts").first{it.str("identifier")==option.id}
        def.put("content",option.marker+"\n"+value.trim())
        Presets.setEnabled(p,option.id,true)
    }
    fun selectGroup(p:JSONObject,id:String) {
        if(!isMeow(p))return
        val defs=p.list("prompts")
        fun group(d:JSONObject)=control.find(d.str("content"))?.takeIf{it.groupValues[1]=="radio"}?.groupValues?.get(2)
        val selected=defs.find{it.str("identifier")==id}?.let(::group) ?: return
        val peers=defs.filter{it.str("identifier")!=id && group(it)==selected}
        val ids=peers.map{it.str("identifier")}.toSet()
        peers.forEach{it.put("enabled",false)}
        Presets.entries(p).filter{it.str("identifier") in ids}.forEach{it.put("enabled",false)}
    }

    private val directive by lazy { Regex("""<<<\|catgodml\|[\s\S]*?>>>""") }
    private val toolIntro by lazy { Regex("""<\|sep\|><\|merge\|>[^\n]*?<run_tool_replacement>""") }
    private val toolDialogue by lazy { Regex("""本喵给他们的聊天[^\n]*?[`]soliumbra_reply[`][^\n]*?怎么回复。""") }
    // Literal matching works on Android ICU and the host JVM alike. An embedded
    // macro such as {{user}} must not terminate the surrounding comment.
    private fun stripComments(text:String):String {
        var start=text.indexOf("{{//")
        if(start<0)return text
        val out=StringBuilder()
        var from=0
        while(start>=0) {
            out.append(text,from,start)
            var i=start+4
            var depth=1
            while(i<text.length && depth>0) {
                when {
                    text.startsWith("{{",i) -> { depth++;i+=2 }
                    text.startsWith("}}",i) -> { depth--;i+=2 }
                    else -> i++
                }
            }
            if(depth>0)return out.append(text,start,text.length).toString()
            from=i
            start=text.indexOf("{{//",from)
        }
        return out.append(text,from,text.length).toString()
    }

    // Strip directives from preset text before expanding macros, never from user input.
    fun nativePrompts(rows:List<JSONObject>):List<JSONObject> = rows.mapNotNull { row ->
        val id=row.str("identifier")
        if(id=="SPresetSettings" || id=="version_info") return@mapNotNull null
        if(row.optBoolean("marker") || row.isNull("content")) return@mapNotNull row
        val raw=row.str("content")
        val text=directive.replace(stripComments(raw),"")
            .replace(toolIntro,"以小猫之神的身份继续互动文字游戏，直接用纯文字回复。")
            .replace(toolDialogue,"本喵直接用文字续写故事。")
        if(text==raw)row else row.copyJson().put("content",text)
    }
}
