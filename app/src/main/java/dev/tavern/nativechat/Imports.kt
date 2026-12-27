package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

internal fun ZipFile.readChecked(entry:ZipEntry,limit:Int):ByteArray {
    require(entry.size in 1..limit.toLong()){"压缩包内文件大小异常或超过限制"}
    val bytes=ByteArray(entry.size.toInt())
    DataInputStream(getInputStream(entry)).use { it.readFully(bytes);require(it.read()==-1) }
    require(CRC32().apply{update(bytes)}.value==entry.crc){"压缩包内文件损坏"}
    return bytes
}

internal fun BufferedInputStream.isZip():Boolean {
    mark(4)
    val zip=read()==0x50 && read()==0x4b && read()==3 && read()==4
    reset()
    return zip
}

private fun JSONObject.rule()=opt("findRegex") is String && str("findRegex").isNotBlank()
private fun JSONObject.script()=opt("content") is String && (str("type")=="script" ||
    has("button") || has("enabled") && has("name") && !has("identifier") && !has("role"))
private fun JSONObject.worldEntry()=opt("content") is String &&
    listOf("key","keys","constant","uid","insertion_order","keysecondary").any(::has)

internal fun detectImport(bytes:ByteArray,name:String):String {
    if(Cards.isPng(bytes))return "role" // Cards.parse validates the embedded card before saving.
    val raw=bytes.decodeToString(throwOnInvalidSequence=true).removePrefix("\uFEFF").trim()
    fun unknown():Nothing=throw IllegalArgumentException("无法识别文件类型")
    if(!raw.startsWith("{") && !raw.startsWith("[")) {
        if(name.endsWith(".js",ignoreCase=true) && raw.isNotBlank() && !raw.startsWith("<"))return "scripts"
        unknown()
    }
    val parser=JSONTokener(raw)
    val value=parser.nextValue()
    if(value is JSONObject && (value.has("mes") || value.has("chat_metadata") || value.has("character_name"))) {
        if(value.has("user_name") && value.has("character_name") && value.optJSONObject("chat_metadata")!=null)return "chat"
        if(raw.lineSequence().filter(String::isNotBlank).any { JSONObject(it).opt("mes") is String })return "chat"
    }
    if(parser.nextClean()!='\u0000')unknown()
    if(value is JSONArray) {
        val items=value.objects()
        if(items.isEmpty() || items.size!=value.length())unknown()
        return when {
            items.all { it.rule() } -> "rules"
            items.all { it.worldEntry() } -> "world"
            items.all { it.has("text") && it.optDouble("value") in -100.0..100.0 } -> "bias"
            items.all { it.script() || it.has("scripts") || it.has("children") } -> "scripts"
            else -> unknown()
        }
    }
    val root=value as? JSONObject ?: unknown()
    val data=root.optJSONObject("data") ?: root
    val named=data.opt("name") is String && data.str("name").isNotBlank()
    // A card or preset can itself contain a book, rules and scripts.
    if(named && (listOf("first_mes","personality","scenario").any { data.opt(it) is String } ||
        (data.opt("description") is String && !data.has("entries") && !data.has("prompts") &&
            !root.has("findRegex") && !root.has("content") && !root.has("scripts"))))return "role"
    if(root.str("type")=="full" && data!==root && data.has("prompts"))return "prompts"
    if(data.optJSONArray("prompts")!=null || root.optJSONArray("prompt_order")!=null ||
        (Presets.numbers.keys+"max_tokens").any { it!="n" && root.optDouble(it).isFinite() } ||
        Presets.formats.keys.any { root.opt(it) is String } || root.opt("stream_openai") is Boolean)return "preset"
    val entries=(data.optJSONObject("character_book") ?: data).opt("entries")
    if(entries is JSONArray && entries.length()>0 &&
        (0 until entries.length()).all { entries.optJSONObject(it)?.opt("content") is String })return "world"
    if(entries is JSONObject && entries.length()>0 &&
        entries.keys().asSequence().all { entries.optJSONObject(it)?.opt("content") is String })return "world"
    if(entries!=null)unknown()
    if(root.rule() || listOf(root,root.optJSONObject("extensions")).filterNotNull().any { obj ->
        listOf("regex_scripts","regexScripts","regexes","regex").any(obj::has) ||
            obj.optJSONObject("SPreset")?.has("RegexBinding")==true
    })return "rules"
    if(root.script() || root.has("scripts") || root.has("children"))return "scripts"
    unknown()
}
