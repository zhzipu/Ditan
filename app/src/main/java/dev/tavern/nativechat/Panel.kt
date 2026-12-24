package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

// A session belongs to the view model. It never holds an Activity, a WebView or a message port.
class PanelSession(val html:String,val data:String,var source:JSONObject,val from:Screen) {
    private val initial by lazy { JSONObject(data) }
    val scriptNames by lazy {initial.list("scripts").map{it.str("name").ifBlank{"内嵌面板"}}}
    fun snapshot():JSONObject = draft?.let { JSONObject(it) } ?: JSONObject()
        .put("preset",initial.getJSONObject("preset").copyJson())
        .put("vars",initial.getJSONObject("vars").copyJson())

    // Only the chosen script receives this preset's editable fields.
    fun payload(index:Int):String = snapshot().put("script",initial.getJSONArray("scripts").getJSONObject(index)).toString()

    var draft by mutableStateOf<String?>(null)
        private set
    var dirty by mutableStateOf(false)
        private set
    var waiting by mutableStateOf(false)
        private set
    private var priorDirty=false
    fun changing() {
        if(!waiting)priorDirty=dirty
        waiting=true
        dirty=true
    }
    fun cancelPending() {
        if(waiting)dirty=priorDirty
        waiting=false
    }
    fun receive(value:String) {
        draft=value
        waiting=false
        dirty=true
    }
    fun saved(value:String,updated:JSONObject) {
        source=updated
        if(!waiting && draft===value)dirty=false
    }
}

object PresetPanel {
    fun data(p:JSONObject):JSONObject {
        val helper=p.optJSONObject("extensions")?.optJSONObject("tavern_helper")
        val scripts=JSONArray()
        fun add(source:JSONObject) {
            for(s in source.list("scripts")+source.list("children")) {
                val code=s.str("content")
                if(code.isNotBlank() && s.optBoolean("enabled",true) &&
                    !code.trim().startsWith("import(")) scripts.put(JSONObject().put("name",s.str("name")).put("code",code))
                if(s.optBoolean("enabled",true) && s.has("children")) add(s)
            }
        }
        val native=BundledPreset.isMeow(p)
        if(!native && helper!=null) add(helper)
        for(k in listOf("html","settings_html")) if(p.str(k).isNotBlank()) scripts.put(JSONObject().put("name","HTML").put("html",p.str(k)))
        val flags=Presets.entries(p).associate{it.str("identifier") to it.optBoolean("enabled",true)}
        val prompts=p.list("prompts").map{row->
            if(native && row.str("identifier")=="SPresetSettings") JSONObject().put("identifier","SPresetSettings")
            else row.copyJson().put("enabled",flags[row.str("identifier")]?:false)
        }
        val pared=JSONObject().put("name",p.str("name")).put("prompts",JSONArray(prompts))
            .put("prompt_order",JSONArray().put(JSONObject().put("character_id",100001).put("order",JSONArray(Presets.entries(p)))))
        if(native) pared.put(BundledPreset.textMode,true).put("_bodyOnly",p.optBoolean("_bodyOnly",true))
            .put("_rulesOn",p.optBoolean("_rulesOn",true))
        return JSONObject().put("preset",pared).put("scripts",scripts)
            .put("vars",p.optJSONObject("_panelVars") ?: JSONObject().put("preset",helper?.optJSONObject("variables")))
    }
    fun apply(p:JSONObject,body:JSONObject) {
        val edited=body.getJSONObject("preset")
        if(BundledPreset.isMeow(p) && edited.has("_bodyOnly"))p.put("_bodyOnly",edited.optBoolean("_bodyOnly"))
        val byId=edited.list("prompts").associateBy{it.str("identifier")}
        val original=p.list("prompts")
        require(original.size==byId.size)
        val order=Presets.entries(p)
        val flags=Presets.entries(edited).associate{ it.str("identifier") to it.optBoolean("enabled",true) }
        for(row in order) {
            val id=row.str("identifier")
            flags[id]?.let {row.put("enabled",it)}
        }
        val added=original.map{it.str("identifier")}.filter{it !in flags && byId[it]?.optBoolean("enabled")==true}
        Presets.setOrder(p,order+added.map{JSONObject().put("identifier",it).put("enabled",true)})
        original.forEach {row->
            val id=row.str("identifier")
            val src=byId.getValue(id)
            if(id=="SPresetSettings" && !src.has("content"))return@forEach
            if(!row.optBoolean("marker") && src.opt("content") is String) row.put("content",src.str("content"))
            flags[id]?.let {row.put("enabled",it);row.remove("off")}
        }
        val vars=body.getJSONObject("vars")
        require(vars.toString().length<=512*1024)
        p.put("_panelVars",vars)
        vars.optJSONObject("preset")?.let{p.optJSONObject("extensions")?.optJSONObject("tavern_helper")?.put("variables",it)}
    }
}
