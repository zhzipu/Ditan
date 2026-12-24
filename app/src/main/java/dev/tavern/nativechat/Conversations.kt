package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class Generation { SEND, RETRY, REGENERATE, SWIPE, CONTINUE, IMPERSONATE }

fun JSONObject.greetings(user:String):List<String> {
    val p=profile()
    val options=p.optJSONArray("alternate_greetings") ?: JSONArray()
    return (listOf(p.str("first_mes"))+(0 until options.length()).map{options.optString(it)})
        .filter { it.isNotBlank() }.distinct().map {
            it.replace("{{user}}",user,true).replace("{{char}}",name(),true)
        }
}

fun JSONObject.rows() = getJSONArray("messages")
fun JSONObject.label() = str("title").ifBlank {
    list("messages").firstOrNull { it.str("role")=="user" }?.str("content")
        ?.lineSequence()?.firstOrNull()?.take(40)?.ifBlank { null } ?: "新对话"
}
fun JSONObject.touch() = put("updated",System.currentTimeMillis())

fun JSONObject.openChat(index:Int) {
    val all=list("chats").toMutableList()
    all.add(0,all.removeAt(index))
    put("chats",JSONArray(all))
}

fun JSONObject.branch(index:Int) {
    val source=current()
    require(index in 0 until source.rows().length())
    val copy=source.copyJson()
    val kept=copy.list("messages").take(index+1)
    copy.put("messages",JSONArray(kept))
        .put("id",UUID.randomUUID().toString())
        .put("title",source.label().take(32)+" · 分支")
        .put("time",System.currentTimeMillis()).touch()
    val snapshot=kept.last().optJSONObject("varsAfter")
    if(snapshot!=null) copy.put("vars",snapshot.copyJson())
    put("chats",JSONArray(listOf(copy)+list("chats")))
}

fun JSONObject.switchAnswer(index:Int) {
    val m=rows().getJSONObject(rows().length()-1)
    val item=m.getJSONArray("versions").getJSONObject(index)
    m.put("wiStarts",item.optJSONArray("wiStarts")).put("reasoning",item.str("reasoning")).put("content",item.str("content")).put("selected",index)
    val vars=item.getJSONObject("vars").copyJson()
    put("vars",vars)
    m.put("varsAfter",vars.copyJson())
    touch()
}

fun JSONObject.truncateFrom(index:Int) {
    val messages=list("messages")
    require(index in messages.indices)
    val snapshot=messages[index].optJSONObject("varsBefore")
        ?: messages.take(index).asReversed().firstNotNullOfOrNull{it.optJSONObject("varsAfter")}
    put("messages",JSONArray(messages.take(index)))
    if(snapshot!=null)put("vars",snapshot.copyJson())
    touch()
}

fun JSONObject.editMessage(index:Int,content:String) {
    val m=rows().getJSONObject(index)
    m.put("content",content)
    m.optJSONArray("versions")?.optJSONObject(m.optInt("selected"))?.put("content",content)
    touch()
}

// Only the working copy is changed before the provider succeeds.
fun JSONObject.prepare(kind:Generation) {
    if(kind!=Generation.REGENERATE && kind!=Generation.SWIPE) return
    val history=rows()
    require(history.length()>1 && history.getJSONObject(history.length()-1).str("role")=="assistant")
    val removed=history.remove(history.length()-1) as JSONObject
    removed.optJSONObject("varsBefore")?.let { put("vars",it.copyJson()) }
}

fun JSONObject.archiveAnswer(old:JSONObject,oldVars:JSONObject) {
    val replacement=rows().getJSONObject(rows().length()-1)
    val versions=old.optJSONArray("versions")?.let { JSONArray(it.toString()) } ?: JSONArray()
        .put(JSONObject().put("wiStarts",old.optJSONArray("wiStarts")).put("reasoning",old.str("reasoning")).put("content",old.str("content")).put("vars",oldVars.copyJson()))
    versions.put(JSONObject().put("wiStarts",replacement.optJSONArray("wiStarts")).put("reasoning",replacement.str("reasoning")).put("content",replacement.str("content")).put("vars",getJSONObject("vars").copyJson()))
    replacement.put("versions",versions).put("selected",versions.length()-1)
}

fun JSONObject.exportChat(user:String,character:String): String = buildString {
    appendLine(JSONObject().put("user_name",user).put("character_name",character).put("chat_metadata",JSONObject()))
    for(m in list("messages")) {
        val mine=m.str("role")=="user"
        appendLine(JSONObject().put("name",if(mine)user else character).put("is_user",mine)
            .put("is_system",false).put("mes",m.str("content")).put("send_date",m.optLong("time",optLong("time"))))
    }
}

fun JSONObject.importChat(src:String) {
    val items=JSONArray()
    src.removePrefix("\uFEFF").lineSequence().filter { it.isNotBlank() }.forEach { line ->
        val obj=JSONObject(line)
        if(obj.has("mes") && !obj.optBoolean("is_system")) {
            items.put(JSONObject().put("role",if(obj.optBoolean("is_user")) "user" else "assistant")
                .put("content",obj.str("mes")))
        }
    }
    require(items.length()>0) { "没有找到酒馆 JSONL 消息" }
    newChat("")
    current().put("messages",items)
}

fun JSONObject.cardFile():JSONObject {
    val data=profile().copyJson()
    val ext=data.optJSONObject("extensions") ?: JSONObject()
    ext.put("depth_prompt",data.remove("depth_prompt"))
    if(str("worldName").isNotBlank())ext.put("world",str("worldName"))
    data.put("character_book",WorldBooks.export(this,true))
    data.put("extensions",ext.put("regex_scripts",getJSONArray("rules"))
        .put("tavern_helper",JSONObject().put("scripts",getJSONArray("scripts"))))
    return JSONObject().put("spec","chara_card_v2").put("spec_version","2.0").put("data",data)
}
