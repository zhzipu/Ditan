package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject
import java.util.zip.ZipFile

// Build a separate library snapshot so an invalid entry cannot leave a partial import.
internal class LibraryImport(source:JSONObject) {
    val library=source.copyJson()
    private val settings=library.getJSONObject("settings")
    private val existing=library.list("roles")
    val cards=mutableListOf<JSONObject>()
    val chats=mutableListOf<ImportedChat>()
    private val created=mutableListOf<JSONObject>()
    var missingIcons=0

    fun read(zip:ZipFile,saveIcon:(ByteArray,JSONObject)->Unit) {
        var total=0L
        for(entry in zip.entries()) {
            if(entry.isDirectory || entry.name.startsWith("__MACOSX/") ||
                entry.name.substringAfterLast('/')==".DS_Store")continue
            require(cards.size+chats.size<2000){"文件过多，请分批导入"}
            total+=entry.size
            require(total<=128L*1024*1024){"解压后超过 128 MB，请分批导入"}
            val bytes=zip.readChecked(entry,Cards.LIMIT)
            when(detectImport(bytes,entry.name)) {
                "role" -> {
                    var icon:ByteArray?=null
                    val card=Cards.parseRole(bytes) { icon=it }
                    cards.add(card)
                    icon?.let { try { saveIcon(it,card) } catch(_:Exception) { missingIcons++ } }
                }
                "chat" -> chats.add(parseChat(bytes.decodeToString()))
                else -> error("压缩包内仅支持角色卡和对话历史")
            }
        }
        require(cards.isNotEmpty() || chats.isNotEmpty()){"压缩包中没有角色卡或对话"}
    }

    private fun target(chat:ImportedChat,ambiguousNames:Set<String>):JSONObject {
        val name=chat.character
        val id=chat.metadata.str("ditan_role_id")
        val candidates=cards+existing+created
        if(id.isNotBlank()) {
            candidates.singleOrNull { it.str("id")==id }?.let { return it }
            candidates.singleOrNull { it.str("sourceRoleId")==id && it.name()==name }?.let { return it }
        }
        if(name.isBlank())return requireNotNull(candidates.singleOrNull()) {
            "对话缺少角色名，请在目标角色的历史对话中单独导入"
        }
        if(name !in ambiguousNames)candidates.singleOrNull { it.name().trim()==name }?.let { return it }
        // An unmatched or ambiguous name must never attach a history to an unrelated card.
        created.firstOrNull { it.name()==name && it.str("sourceRoleId")==id }?.let { return it }
        val profile=JSONObject().put("name",name).put("description","")
        val card=Cards.parseRole(profile.toString().encodeToByteArray())
        if(id.isNotBlank())card.put("sourceRoleId",id)
        created.add(card)
        return card
    }

    fun finish() {
        cards.forEach { it.linkImportedBook(settings) }
        val ambiguousNames=chats.groupBy { it.character }.filterValues { histories ->
            histories.map { it.metadata.str("ditan_role_id") }.filter { it.isNotBlank() }.distinct().size>1
        }.keys
        val histories=chats.groupBy { target(it,ambiguousNames) }
        for((role,items) in histories) {
            // Exports put the active chat first, and addTo prepends to the role's history.
            items.asReversed().forEach { it.addTo(role) }
        }
        // The editor uses the first role. Prefer an imported card without any saved history.
        val ordered=linkedSetOf<JSONObject>()
        cards.firstOrNull { it.currentOrNull()==null }?.let { ordered.add(it) }
        ordered.addAll(cards)
        ordered.addAll(histories.keys)
        ordered.addAll(existing)
        library.put("roles",JSONArray(ordered.toList()))
    }

    fun summary()=buildList {
        if(cards.isNotEmpty())add("导入 ${cards.size} 张角色卡")
        if(chats.isNotEmpty())add("导入 ${chats.size} 段对话")
        if(created.isNotEmpty())add("为未匹配的对话新建 ${created.size} 个角色")
        if(missingIcons>0)add("${missingIcons} 个头像无法读取")
    }.joinToString("，")
}

internal fun JSONObject.linkImportedBook(settings:JSONObject) {
    if(list("world").isEmpty() && str("worldName").isNotBlank()) {
        val linked=WorldBooks.inScope(settings,false).singleOrNull { it.optJSONObject("meta")?.str("name")==str("worldName") }
        if(linked!=null)WorldBooks.link(this,linked.getString("id"),true)
    }
}
