package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID
import java.util.zip.CRC32

fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONObject.list(key: String) = optJSONArray(key)?.objects().orEmpty()
fun JSONObject.str(key: String) = if (isNull(key)) "" else optString(key)
fun JSONObject.copyJson() = JSONObject(toString())
fun JSONObject.current() = getJSONArray("chats").getJSONObject(0)
fun JSONObject.currentOrNull() = optJSONArray("chats")?.optJSONObject(0)
fun JSONObject.profile() = getJSONObject("profile")
fun JSONObject.name() = profile().getString("name")
fun JSONObject.greet(user: String) = profile().str("first_mes")
    .replace("{{user}}", user, true).replace("{{char}}", name(), true)

fun JSONObject.newChat(user: String, greeting: Int=0) {
    val rows = JSONArray()
    val first = greetings(user).getOrNull(greeting).orEmpty()
    if (first.isNotBlank()) rows.put(JSONObject().put("role", "assistant").put("content", first))
    val chat = JSONObject().put("id", UUID.randomUUID().toString())
        .put("time", System.currentTimeMillis()).put("messages", rows).put("vars", JSONObject())
    put("chats", JSONArray(listOf(chat) + list("chats").filterNot { it.optBoolean("hideFromRecent") }))
}

object Cards {
    const val LIMIT = 24 * 1024 * 1024
    private val signature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
    fun isPng(bytes: ByteArray) = bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(signature)

    fun parse(bytes: ByteArray, user: String, onPicture:((ByteArray)->Unit)?=null): JSONObject =
        parseRole(bytes,onPicture).apply { newChat(user) }

    internal fun parseRole(bytes: ByteArray, onPicture:((ByteArray)->Unit)?=null): JSONObject {
        require(bytes.size <= LIMIT) { "文件超过 24 MB" }
        val source = if (isPng(bytes)) pngData(bytes) else bytes.decodeToString().removePrefix("\uFEFF")
        val root = JSONObject(source)
        val data = root.optJSONObject("data") ?: root
        require(data.str("name").isNotBlank() && listOf("description","first_mes","personality","scenario").any(data::has)) {
            "请选择酒馆角色卡 JSON 或 PNG"
        }
        val ext = data.optJSONObject("extensions") ?: JSONObject()
        val layers=listOf(data,ext,root,root.optJSONObject("extensions") ?: JSONObject())
        val book=embeddedBook(layers)
        val profile = JSONObject()
        profile.put("depth_prompt",ext.optJSONObject("depth_prompt"))
        for (k in listOf("name","description","first_mes","personality","scenario","mes_example",
                "system_prompt","post_history_instructions","alternate_greetings","tags","creator",
                "creator_notes","character_version")) {
            if (!data.isNull(k)) profile.put(k, data.get(k))
        }
        val role = JSONObject().put("id", UUID.randomUUID().toString()).put("profile", profile)
            .put("world",JSONArray(WorldBooks.rows(book))).put("worldMeta",WorldBooks.metadata(book))
            .put("worldName",ext.str("world"))
            .put("rules",JSONArray(regexes(layers)))
            .put("scripts", JSONArray(scripts(ext.opt("tavern_helper") ?: ext.opt("TavernHelper"))))
        ext.str("ditan_role_id").takeIf { it.length in 1..100 }?.let { role.put("sourceRoleId",it) }
        role.put("chats",JSONArray())
        if(onPicture!=null) {
            if(isPng(bytes)) onPicture(bytes)
            else embeddedIcon(root,data,ext)?.let(onPicture)
        }
        return role
    }

    // V3 icon assets and JSON data URIs. Do not follow paths or remote URLs from cards.
    private fun embeddedIcon(vararg layers:JSONObject):ByteArray? {
        for(layer in layers) {
            val sources=layer.list("assets").filter{it.str("type")=="icon"}.sortedByDescending{it.str("name")=="main"}
                .map{it.str("uri")}+listOf("avatar","image","icon","avatar_url").map{layer.str(it)}
            for(src in sources) {
                val raw=when {
                    src.startsWith("data:image/",true) && src.substringBefore(',').endsWith(";base64",true) -> src.substringAfter(',')
                    src.startsWith("iVBORw0KGgo") || src.startsWith("/9j/") || src.startsWith("UklGR") -> src
                    else -> continue
                }
                val bytes=runCatching{Base64.getMimeDecoder().decode(raw)}.getOrNull()
                if(bytes!=null && bytes.isNotEmpty())return bytes
            }
        }
        return null
    }

    // V3 metadata takes precedence over the legacy V2 fallback.
    private fun pngData(bytes: ByteArray): String {
        val buf = ByteBuffer.wrap(bytes)
        buf.position(8)
        var fallback: String? = null
        while (buf.remaining() >= 12) {
            val size = buf.int
            require(size in 0..buf.remaining()-8) { "PNG 数据不完整" }
            val type = buf.position()
            val tag = buf.int
            val end = buf.position() + size
            if (tag == 0x74455874 && size > 5) {
                val key = String(bytes, type + 4, 5, Charsets.ISO_8859_1)
                if (key == "chara" || key == "ccv3\u0000") {
                    val crc = CRC32().apply { update(bytes, type, size + 4) }
                    require(crc.value.toInt() == buf.getInt(end)) { "角色卡校验失败" }
                    val offset = type + if (key == "chara") 10 else 9
                    val decoded = Base64.getMimeDecoder().decode(bytes.copyOfRange(offset, end)).decodeToString()
                    if (key.startsWith("ccv3")) return decoded
                    fallback = decoded
                }
            }
            if (tag == 0x49454E44) break
            buf.position(end + 4)
        }
        return requireNotNull(fallback) { "图片没有 chara 或 ccv3 角色数据" }
    }

    private fun embeddedBook(layers:List<JSONObject>):JSONObject {
        for(layer in layers)for(k in listOf("character_book","characterBook","world_info","worldbook","lorebook","world")) {
            val value=layer.opt(k)
            if(value is JSONObject && value.has("entries"))return value
            if(value is JSONArray)return JSONObject().put("entries",value)
        }
        return JSONObject()
    }

    private fun regexes(layers:List<JSONObject>):List<JSONObject> {
        val found=mutableListOf<JSONObject>()
        for(layer in layers.distinct()) {
            for(k in listOf("regex_scripts","regexScripts","regexes","regex")) {
                when(val value=layer.opt(k)) {
                    is JSONArray -> found.addAll(value.objects())
                    is JSONObject -> if(value.has("findRegex"))found.add(value)
                        else found.addAll(value.keys().asSequence().mapNotNull(value::optJSONObject).toList())
                }
            }
            layer.optJSONObject("SPreset")?.optJSONObject("RegexBinding")?.let{found.addAll(it.list("regexes"))}
        }
        return found.filter{it.has("findRegex")}.distinctBy{it.str("id").ifBlank{it.toString()}}
    }

    private fun scripts(raw: Any?, depth: Int = 0): List<JSONObject> {
        if (depth > 10) return emptyList()
        return when (raw) {
            is JSONArray -> (0 until raw.length()).flatMap { scripts(raw.opt(it), depth + 1) }
            is JSONObject -> when {
                raw.has("content") && raw.opt("content") is String ->
                    listOf(raw.put("enabled", false))
                else -> scripts(raw.opt("scripts") ?: raw.opt("value") ?: raw.opt("children"), depth + 1)
            }
            else -> emptyList()
        }
    }

    fun items(kind: String, text: String): List<JSONObject> {
        val src = text.removePrefix("\uFEFF").trim()
        if (kind == "scripts" && !src.startsWith("{") && !src.startsWith("[")) {
            require(src.isNotBlank() && !src.startsWith("<")) { "请选择逻辑脚本 JS 或 JSON" }
            return listOf(JSONObject().put("name", "本地脚本").put("content", src).put("enabled", false))
        }
        val root = if (src.startsWith("[")) null else JSONObject(src)
        val array = if (root == null) JSONArray(src) else null
        val rows = when (kind) {
            "world" -> WorldBooks.rows(if(root!=null) {
                val data=root.optJSONObject("data") ?: root
                if(data.has("entries"))data else embeddedBook(listOf(data,data.optJSONObject("extensions") ?: JSONObject()))
            } else JSONObject().put("entries",array))
            "rules" -> array?.objects() ?: if (root!!.has("findRegex")) listOf(root) else regexes(listOf(root,root.optJSONObject("extensions") ?: JSONObject()))
            "scripts" -> scripts(root ?: array)
            else -> error("未知的文件类型")
        }
        require(rows.isNotEmpty() && rows.all { it.has(if (kind == "rules") "findRegex" else "content") }) {
            "没有找到匹配的条目，请检查文件类型"
        }
        return rows
    }
}
