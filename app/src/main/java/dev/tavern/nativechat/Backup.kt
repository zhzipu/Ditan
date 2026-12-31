package dev.tavern.nativechat

import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.util.zip.*

internal enum class Part(val title:String) {
    APP("外观、阅读和更新偏好"), MODEL("模型、用户与对话参数"), PRESETS("预设及预设正则"),
    BOOKS("全局、独立世界书和扫描设置"), CARDS("角色卡、收藏和卡内世界书"),
    AVATARS("角色头像"), RULES("角色正则"), SCRIPTS("酒馆助手脚本"), CHATS("聊天、候选、记忆和变量")
}

private val settingKeys = mapOf(
    Part.MODEL to listOf("url","model","api",PromptProcessing.key,"user","persona","system","temperature",
        "top_p","max_tokens","limit","stream"),
    Part.PRESETS to listOf("presets","activePreset","ruleOptions","compression"),
    Part.BOOKS to listOf("worldBooks","wi","scanDepth","recursive")
)
private val cardKeys = mapOf(
    Part.CARDS to listOf("profile","favorite","world","worldMeta","worldName","bookOn","worldOn","bookLinks"),
    Part.RULES to listOf("rules","rulesOn"),
    Part.SCRIPTS to listOf("scripts","scriptsOn"),
    Part.CHATS to listOf("chats")
)
private val safeId=Regex("[A-Za-z0-9_-]{1,100}")
private fun JSONObject.idChecked()=getString("id").also { require(safeId.matches(it)){"无效的角色 ID"} }
private fun JSONObject.records(key:String):List<JSONObject> {
    val arr=getJSONArray(key)
    return List(arr.length()){arr.getJSONObject(it)}
}
private fun copyFields(from:JSONObject,to:JSONObject,keys:List<String>) {
    for(key in keys) if(from.has(key)) to.put(key,from.get(key)) else to.remove(key)
}

internal data class PreferencesSnapshot(val mode:NightMode,val palette:Palette,val automatic:Boolean,
    val nativeCards:Boolean=false,val readFromStart:Boolean=true)

internal class Backup private constructor(
    val data:JSONObject, val parts:Set<Part>, val file:File
) {
    val roles=data.records("roles")
    val settings=data.getJSONObject("settings")
    val preferences=if(Part.APP in parts) data.getJSONObject("appearance").let {
        PreferencesSnapshot(NightMode.valueOf(it.getString("mode")),Palette.valueOf(it.getString("palette")),
            it.getBoolean("auto"),it.optBoolean("nativeCards"),it.optBoolean("readFromStart",true))
    } else null

    fun summary(part:Part):String=when(part) {
        Part.PRESETS -> settings.list("presets").size.toString()+" 份"
        Part.BOOKS -> settings.list("worldBooks").size.toString()+" 本"
        Part.CARDS -> roles.size.toString()+" 个"
        Part.AVATARS -> roles.count{it.optBoolean("avatar")}.toString()+" 张"
        Part.RULES -> roles.sumOf{it.list("rules").size}.toString()+" 条"
        Part.SCRIPTS -> roles.sumOf{it.list("scripts").size}.toString()+" 项"
        Part.CHATS -> roles.sumOf{it.list("chats").size}.toString()+" 段"
        else -> ""
    }

    fun restore(current:JSONObject,selected:Set<Part>):JSONObject {
        require(selected.isNotEmpty() && parts.containsAll(selected))
        val next=current.copyJson()
        val cfg=next.getJSONObject("settings")
        val oldUrl=cfg.str("url")
        for((part,keys) in settingKeys) if(part in selected) copyFields(settings,cfg,keys)
        if(Part.MODEL in selected) {
            Model.endpoint(cfg.str("url"))
            require(cfg.str("user").isNotBlank()){"缺少用户名称"}
            if(oldUrl!=cfg.str("url"))cfg.remove("secret")
        }
        if(Part.PRESETS in selected) {
            val presets=cfg.records("presets")
            require(cfg.optInt("activePreset",-1) in -1 until presets.size)
            presets.forEach { p ->
                p.remove("secret");p.remove("api_key");p.remove("apiKey")
                require(p.str("name").isNotBlank())
                p.records("prompts")
                Presets.entries(p)
            }
        }
        if(Part.BOOKS in selected && cfg.has("worldBooks")) {
            val ids=mutableSetOf<String>()
            for(book in cfg.records("worldBooks")){
                require(ids.add(book.idChecked()))
                book.getJSONObject("meta")
                book.records("world")
            }
        }
        if(cardKeys.keys.none { it in selected } && Part.AVATARS !in selected)return next
        val old=next.list("roles").associateBy{it.str("id")}.toMutableMap()
        val merged=JSONArray()
        for(src in roles) {
            val id=src.idChecked()
            if (id !in old && Part.CARDS !in selected && Part.CHATS !in selected &&
                !(Part.AVATARS in selected && src.optBoolean("avatar")) &&
                !(Part.RULES in selected && src.list("rules").isNotEmpty()) &&
                !(Part.SCRIPTS in selected && src.list("scripts").isNotEmpty())) continue
            if(Part.CHATS in selected) require(src.has("chats")){"备份缺少聊天记录"}
            val role=old.remove(id) ?: JSONObject().put("id",id)
                .put("profile",JSONObject().put("name",src.getString("name")))
                .put("world",JSONArray()).put("rules",JSONArray()).put("scripts",JSONArray())
            for((part,keys) in cardKeys) if(part in selected) copyFields(src,role,keys)
            if(Part.CARDS in selected)role.remove(TRANSLATION_STATE)
            require(role.name().isNotBlank())
            role.records("world")
            role.records("rules")
            val scripts=role.records("scripts")
            if(Part.SCRIPTS in selected) scripts.forEach { it.put("enabled",false) }
            if(!role.has("chats"))role.newChat(cfg.str("user"))
            val chats=role.records("chats")
            // A role imported from the catalog may still be waiting for its first edit.
            for(chat in chats) {
                chat.getJSONObject("vars")
                for(m in chat.records("messages")) {
                    require(m.str("role") in listOf("assistant","user") && m.get("content") is String)
                }
            }
            merged.put(role)
        }
        old.values.forEach { merged.put(it) }
        if(Part.CARDS !in selected) {
            // Restoring attachments alone must not switch the active character.
            val order=current.list("roles").mapIndexed { i,r -> r.str("id") to i }.toMap()
            return next.put("roles",JSONArray(merged.objects().sortedBy { order[it.str("id")] ?: Int.MAX_VALUE }))
        }
        return next.put("roles",merged)
    }

    // Stage and validate every image before replacing any local files. Roll back on write failure.
    fun withAvatars(avatar:(String)->File,commit:()->Unit) {
        val dir=java.nio.file.Files.createTempDirectory(file.parentFile!!.toPath(),"images-").toFile()
        val changed=mutableListOf<Pair<File,File>>()
        try {
            ZipFile(file).use { zip ->
                for(role in roles.filter{it.optBoolean("avatar")}) {
                    val id=role.idChecked()
                    val bytes=readEntry(zip,"avatars/$id.jpg",2*1024*1024)
                    val options=BitmapFactory.Options().apply {inJustDecodeBounds=true}
                    BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
                    require(options.outWidth in 1..768 && options.outHeight in 1..768 && options.outMimeType=="image/jpeg"){"头像格式无效"}
                    val image=requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)){"头像已损坏"}
                    image.recycle()
                    File(dir,id).writeBytes(bytes)
                }
            }
            for(role in roles){
                val id=role.idChecked()
                val target=avatar(id)
                val saved=File(dir,"$id.old")
                if(target.exists())check(target.renameTo(saved))
                changed.add(target to saved)
                if(role.optBoolean("avatar"))check(File(dir,id).renameTo(target))
            }
            commit()
        } catch(e:Exception) {
            for((target,saved) in changed.asReversed()){
                target.delete()
                if(saved.exists())check(saved.renameTo(target))
            }
            throw e
        } finally { dir.deleteRecursively() }
    }

    companion object {
        private const val maxJson=48*1024*1024
        private const val maxFile=512L*1024*1024
        fun write(out:OutputStream,library:JSONObject,parts:Set<Part>,prefs:PreferencesSnapshot,avatar:(String)->File) {
            require(parts.isNotEmpty())
            val cfg=library.getJSONObject("settings")
            val settings=JSONObject()
            for((part,keys) in settingKeys) if(part in parts)copyFields(cfg,settings,keys)
            val roles=JSONArray()
            if(Part.AVATARS in parts || cardKeys.keys.any{it in parts})for(role in library.list("roles")) {
                val id=role.idChecked()
                val target=JSONObject().put("id",id).put("name",role.name())
                for((part,keys) in cardKeys)if(part in parts)copyFields(role,target,keys)
                if(Part.AVATARS in parts)target.put("avatar",avatar(id).isFile)
                roles.put(target)
            }
            val json=JSONObject().put("format","ditan-backup").put("schema",1).put("created",System.currentTimeMillis())
                .put("parts",JSONArray(parts.map{it.name})).put("settings",settings).put("roles",roles)
            if(Part.APP in parts)json.put("appearance",JSONObject().put("mode",prefs.mode.name)
                .put("palette",prefs.palette.name).put("auto",prefs.automatic).put("nativeCards",prefs.nativeCards)
                .put("readFromStart",prefs.readFromStart))
            val bytes=json.toString().encodeToByteArray()
            require(bytes.size<=maxJson){"备份数据过大，请分批导出"}
            val images=roles.objects().filter{it.optBoolean("avatar")}
            require(images.sumOf{avatar(it.idChecked()).length()}+bytes.size<maxFile-1024*1024){"头像过多，请分批导出"}
            ZipOutputStream(out.buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("config.json"))
                zip.write(bytes)
                zip.closeEntry()
                for(role in images) {
                    val id=role.idChecked()
                    zip.putNextEntry(ZipEntry("avatars/$id.jpg"))
                    avatar(id).inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }

        private fun readEntry(zip:ZipFile,name:String,limit:Int):ByteArray =
            zip.readChecked(requireNotNull(zip.getEntry(name)){"备份缺少必要文件"},limit)

        internal fun cacheZip(input:InputStream,cache:File):File {
            val file=File.createTempFile("ditan-",".zip",cache)
            try {
                file.outputStream().use { out ->
                    val buf=ByteArray(65536)
                    var total=0L
                    while(true) {
                        val n=input.read(buf)
                        if(n<0)break
                        total+=n
                        require(total<=maxFile){"压缩包超过 512 MB"}
                        out.write(buf,0,n)
                    }
                }
                return file
            } catch(e:Exception) {
                file.delete()
                throw e
            }
        }

        fun read(input:InputStream,cache:File):Backup = read(cacheZip(input,cache))

        internal fun read(file:File):Backup {
            try {
                return ZipFile(file).use { zip ->
                    val data=JSONObject(readEntry(zip,"config.json",maxJson).decodeToString())
                    require(data.str("format")=="ditan-backup" && data.optInt("schema")==1){"无法识别备份版本"}
                    val keys=data.getJSONArray("parts")
                    val parts=(0 until keys.length()).map{Part.valueOf(keys.getString(it))}.toSet()
                    require(parts.isNotEmpty())
                    val backup=Backup(data,parts,file)
                    val ids=mutableSetOf<String>()
                    var imageSize=0L
                    for(role in backup.roles) {
                        val id=role.idChecked()
                        require(ids.add(id) && role.str("name").isNotBlank())
                        if(role.optBoolean("avatar")) {
                            val size=requireNotNull(zip.getEntry("avatars/$id.jpg")){"备份缺少头像"}.size
                            require(size in 1..2097152L)
                            imageSize+=size
                            require(imageSize<=maxFile)
                        }
                    }
                    backup
                }
            } catch(e:Exception) {
                file.delete()
                throw IllegalArgumentException("无法读取地摊备份，请选择完整的 ZIP 文件",e)
            }
        }
    }
}
