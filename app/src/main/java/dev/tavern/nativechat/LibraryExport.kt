package dev.tavern.nativechat

import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private fun safeName(name:String)=name.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""),"_").trim(' ','.').take(60)

internal fun JSONObject.cardFileName()=safeName(name()).ifBlank { "角色卡" }+".json"

internal data class SavedChat(val role:JSONObject,val chat:JSONObject) {
    fun fileName():String {
        val title=chat.str("title").ifBlank { chat.optLong("time").toString() }
        return safeName(role.name()+"-"+title)+".jsonl"
    }
}

internal fun writeChats(out:OutputStream,chats:List<SavedChat>,user:String) =
    writeFiles(out,chats,SavedChat::fileName) { it.chat.exportChat(user,it.role.name(),it.role.str("id")).encodeToByteArray() }

internal fun writeRoleCards(out:OutputStream,roles:List<JSONObject>,avatar:(String)->File) {
    writeFiles(out,roles,JSONObject::cardFileName) { role ->
        val card=role.cardFile()
        val picture=avatar(role.getString("id"))
        if(picture.isFile) {
            val image=Base64.getEncoder().encodeToString(picture.readBytes())
            card.getJSONObject("data").put("avatar","data:image/jpeg;base64,"+image)
        }
        card.toString(2).encodeToByteArray()
    }
}

private fun <T> writeFiles(out:OutputStream,items:List<T>,name:(T)->String,encode:(T)->ByteArray) {
    require(items.isNotEmpty())
    if(items.size==1) {
        out.write(encode(items.single()))
        return
    }
    ZipOutputStream(out.buffered()).use { zip ->
        items.forEachIndexed { index,item ->
            // Distinct entries even for names that are identical after filename sanitization.
            zip.putNextEntry(ZipEntry((index+1).toString()+"-"+name(item)))
            zip.write(encode(item))
            zip.closeEntry()
        }
    }
}
