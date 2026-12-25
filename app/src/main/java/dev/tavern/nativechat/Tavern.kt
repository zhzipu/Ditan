package dev.tavern.nativechat

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import okhttp3.Call
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

enum class Screen { Library, Chat, Profile, Plugins, Model, History, Preview, Preset, WebPanel }

class Tavern(private val app: Application,private val engine:Engine,private val transport:okhttp3.OkHttpClient): AndroidViewModel(app) {
    constructor(app:Application):this(app,Engine(app.assets.open("engine.js").bufferedReader().use { it.readText() }),Model.client)
    private val db = File(app.filesDir,"library.json")
    internal val updates=UpdateChecker(app,viewModelScope)
    internal var pendingBackup by mutableStateOf<Backup?>(null)
        private set
    internal var backupSelection=emptySet<Part>()
    var restoredVersion by mutableIntStateOf(0)
        private set
    private var library by mutableStateOf(JSONObject())
    val roles get() = library.list("roles")
    val role get() = roles.first()
    val settings get() = library.getJSONObject("settings")
    internal fun cardSession(rows:List<JSONObject>)=CardSession(engine,role,settings,rows)
    val ready get() = library.has("roles")
    var screen by mutableStateOf(Screen.Library)
    var origin by mutableStateOf(Screen.Library)
    private val drafts = mutableStateMapOf<String,String>()
    private val chatId get() = roles.firstOrNull()?.current()?.str("id").orEmpty()
    var draft:String
        get() = drafts[chatId].orEmpty()
        set(value) { if(value.isEmpty()) drafts.remove(chatId) else drafts[chatId]=value }
    var generation by mutableStateOf(Generation.SEND)
    var lastFailure by mutableStateOf("")
    internal var tab by mutableStateOf(LibraryTab.RECENT)
    internal var libraryFilter by mutableStateOf(LibraryFilter.ALL)
    var search by mutableStateOf("")
    fun clearLibrarySearch() {
        search=""
        libraryFilter=LibraryFilter.ALL
    }
    var avatarVersion by mutableIntStateOf(0)
    var networkStatus by mutableStateOf("")
    var fetched by mutableStateOf(emptyList<String>())
    var panel:PanelSession? by mutableStateOf(null)
        private set
    var presetTab by mutableIntStateOf(0)
    // An empty ID selects the card's embedded book. Null means the global list is empty.
    private var selectedBook by mutableStateOf<String?>("")
    val bookId get()=selectedBook.orEmpty()
    val hasBook get()=selectedBook!=null
    val globalBooks get()=!hasBook || (bookId.isNotEmpty() && book().optBoolean("global"))
    private var lastIndependent=""
    private var lastGlobal=""
    fun selectBook(id:String) {
        selectedBook=id
        if(globalBooks)lastGlobal=id else lastIndependent=id
    }
    fun selectScope(global:Boolean) {
        if(global==globalBooks)return
        if(globalBooks)lastGlobal=bookId else lastIndependent=bookId
        val books=WorldBooks.inScope(settings,global)
        val last=if(global)lastGlobal else lastIndependent
        selectedBook=books.firstOrNull{it.str("id")==last}?.str("id")
            ?: if(global) books.firstOrNull()?.str("id") else ""
    }
    fun book()=WorldBooks.find(settings,role,requireNotNull(selectedBook){"请先新建或导入世界书"})
    fun changeBook(edit:(JSONObject)->Unit) {
        val id=selectedBook ?: return
        change { edit(WorldBooks.find(it.getJSONObject("settings"),it.list("roles").first(),id)) }
    }
    fun addBook(book:JSONObject)=task { insertBook(book,globalBooks) }
    fun shareCardBook()=task {
        val copy=withContext(Dispatchers.Default) { WorldBooks.newBook(WorldBooks.export(role),role.name()) }
        insertBook(copy,true,fromCard=true)
    }
    private suspend fun insertBook(book:JSONObject,global:Boolean,fromCard:Boolean=false) {
        val next=withContext(Dispatchers.Default){library.copyJson()}
        val current=next.list("roles").first()
        if(fromCard)current.put("bookOn",false)
        WorldBooks.add(next.getJSONObject("settings"),current,book,global)
        replace(next)
        selectBook(book.getString("id"))
        refresh()
        notice=(if(global)"已启用全局世界书" else "已绑定当前角色")+" · "+book.list("world").size+" 条"
    }
    fun deleteBook() {
        val id=bookId
        if(id.isBlank())return
        selectedBook=if(globalBooks) WorldBooks.inScope(settings,true).firstOrNull{it.str("id")!=id}?.str("id") else ""
        change { db->
            val cfg=db.getJSONObject("settings")
            cfg.put("worldBooks",JSONArray(cfg.list("worldBooks").filter{it.str("id")!=id}))
            db.list("roles").forEach{r->(r.list("chats")+r).forEach{it.optJSONObject("bookLinks")?.remove(id)}}
        }
    }
    var exportKind = ""
    var notice by mutableStateOf("")
    var busy by mutableStateOf(false)
    var generating by mutableStateOf(false)
    var partial by mutableStateOf("")
    var output by mutableStateOf(JSONObject())
    var preview by mutableStateOf(JSONObject())
    private var pending: Call? = null

    init {
        task {
            val value = withContext(Dispatchers.IO) {
                val backup=File(db.path+".bak")
                val stored=if (db.exists() || backup.exists())
                    JSONObject((if(db.exists()) db else backup).readText())
                else {
                    val demo = Cards.parse(app.assets.open("demo.json").use { it.readBytes() }, "旅人")
                    JSONObject().put("roles",JSONArray().put(demo)).put("settings",JSONObject()
                        .put("user","旅人").put("url","https://api.openai.com/v1").put("model","")
                        .put("system","以角色身份自然地继续对话。").put("stream",true))
                }
                if(BundledPreset.installOnce(stored.getJSONObject("settings"),::presetSource)) write(stored)
                stored
            }
            library = value
            refresh()
        }
    }

    private fun presetSource():String? {
        if (!BuildConfig.DEBUG || app.assets.list("")?.contains(BundledPreset.file) != true) return null
        return app.assets.open(BundledPreset.file).bufferedReader().use { it.readText() }
    }

    fun resetPreset(index:Int)=updateLibrary(Screen.Preset,"已恢复预设") {
        val presets=it.getJSONObject("settings").getJSONArray("presets")
        val current=presets.getJSONObject(index)
        val restored=if(BundledPreset.isBuiltIn(current)) BundledPreset.create(presetSource())
            else Presets.starter(current.str("name"))
        presets.put(index,restored)
    }

    private fun task(block:suspend ()->Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try { block() }
            catch (e:CancellationException) { throw e }
            catch (e:Exception) {
                notice = when {
                    pending?.isCanceled() == true -> "已停止生成"
                    e is JSONException -> "数据格式不正确，请检查文件或模型响应"
                    e is java.net.SocketTimeoutException -> "响应超时，请检查网络或换用其他模型"
                    e is java.net.UnknownHostException -> "无法解析服务器地址，请检查域名和网络"
                    e is javax.net.ssl.SSLException -> "HTTPS 握手失败，请检查证书和地址"
                    e is IOException -> if (pending != null) "连接失败，请检查网络和模型地址" else "读写文件失败"
                    e is java.security.GeneralSecurityException -> "无法读取密钥，请在模型设置中重新输入"
                    else -> e.message?.take(240) ?: "处理失败"
                }
                if (screen==Screen.Model) networkStatus=notice
                if (generating && pending?.isCanceled()!=true) lastFailure=notice
            } finally {
                if (generating) StreamingKeepAlive.stop(app)
                pending = null
                generating = false
                partial = ""
                busy = false
            }
        }
    }

    private fun write(value:JSONObject) {
        val stage=File(db.path+".staging")
        stage.outputStream().use { stream ->
            stream.write(value.toString().encodeToByteArray())
            stream.fd.sync()
        }
        Files.move(stage.toPath(),db.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        val backup=File(db.path+".bak")
        if(backup.exists()) backup.delete()
    }

    private suspend fun replace(next:JSONObject) {
        withContext(Dispatchers.IO) { write(next) }
        library = next
    }

    private suspend fun refresh() {
        output = JSONObject()
        if (roles.isEmpty()) return
        output = withContext(Dispatchers.Default) { engine.run(role,settings) }
        output.str("notice").takeIf { it.isNotEmpty() }?.let { notice = it }
    }

    fun back() {
        screen = when(screen) {
            Screen.Model,Screen.Profile -> origin
            Screen.WebPanel -> (panel?.from ?: Screen.Chat).also {panel=null}
            Screen.Chat -> Screen.Library
            else -> Screen.Chat
        }
    }

    fun openPage(page: Screen) {
        if(page==Screen.Model) { networkStatus=""; fetched=emptyList() }
        origin = screen
        screen = page
    }

    fun change(page:Screen = screen, edit:(JSONObject)->Unit) = updateLibrary(page,"",edit)
    private fun updateLibrary(page:Screen,message:String,edit:(JSONObject)->Unit) = task {
        val before=chatId
        val next = withContext(Dispatchers.Default) { library.copyJson().also(edit) }
        replace(next)
        if(before!=chatId) lastFailure=""
        screen = page
        if(message.isNotBlank())notice=message
        refresh()
    }

    fun editRole(page: Screen = screen, edit:(JSONObject)->Unit) = change(page) {
        edit(it.getJSONArray("roles").getJSONObject(0))
    }

    fun select(i:Int, chatIndex:Int=0) {
        selectBook("")
        lastFailure=""
        change(Screen.Chat) {
            val all = it.list("roles").toMutableList()
            all.add(0,all.removeAt(i))
            all.first().openChat(chatIndex)
            it.put("roles",JSONArray(all))
        }
    }

    fun saveSettings(config:JSONObject, secret:String, clear:Boolean) = task {
        Model.endpoint(config.str("url"),CompletionApi.from(config))
        require(config.str("user").isNotBlank() && config.str("model").isNotBlank()) { "请填写称呼和模型名称" }
        val encrypted = withContext(Dispatchers.IO) {
            when {
                clear -> ""
                secret.isNotBlank() -> Vault.encrypt(secret.trim())
                config.str("url") != settings.str("url") -> ""
                else -> settings.str("secret")
            }
        }
        for(k in listOf("worldBooks","wi"))config.put(k,settings.opt(k))
        config.put("secret", encrypted).put("presets",settings.optJSONArray("presets")).put("activePreset",settings.optInt("activePreset",-1))
        replace(library.copyJson().put("settings",config))
        screen = origin
        refresh()
        notice = "模型设置已保存"
    }

    fun add(profile:JSONObject) = task {
        val card = Cards.parse(profile.toString().encodeToByteArray(), settings.str("user"))
        insert(card)
    }

    private suspend fun insert(card:JSONObject) {
        selectBook("")
        if(card.list("world").isEmpty() && card.str("worldName").isNotBlank()) {
            val linked=WorldBooks.inScope(settings,false).filter{it.optJSONObject("meta")?.str("name")==card.str("worldName")}
            if(linked.size==1)WorldBooks.link(card,linked.single().str("id"),true)
        }
        replace(library.copyJson().put("roles",JSONArray(listOf(card)+roles)))
        lastFailure=""
        clearLibrarySearch()
        tab=LibraryTab.RECENT
        draft = ""
        screen = Screen.Chat
        refresh()
    }

    fun deleteFrom(index:Int) {
        lastFailure=""
        editRole {it.current().truncateFrom(index)}
    }

    fun avatar(id:String) = File(app.filesDir, "avatar-" + id + ".jpg")
    fun removeRole() = task {
        val old = avatar(role.str("id"))
        val next = library.copyJson()
        next.getJSONArray("roles").remove(0)
        replace(next)
        old.delete()
        screen = Screen.Library
        lastFailure = ""
        refresh()
    }

    fun inspectModel(url:String,model:String,secret:String,clear:Boolean,listing:Boolean,api:CompletionApi=CompletionApi.from(settings))=task {
        networkStatus=if(listing)"正在读取模型…" else "正在测试"+api.label+"…"
        if(listing) fetched=emptyList()
        val key=when {
            clear -> ""
            secret.isNotBlank() -> secret.trim()
            url.trim()==settings.str("url") -> withContext(Dispatchers.IO){ Vault.decrypt(settings.str("secret")) }
            else -> ""
        }
        val call=if(listing) Model.models(url,key,transport) else Model.probe(url,model,key,transport,api)
        pending=call
        val start=android.os.SystemClock.elapsedRealtime()
        if(listing) {
            fetched=withContext(Dispatchers.IO){Model.readModels(call)}
            networkStatus="已获取 "+fetched.size+" 个模型"
        } else {
            withContext(Dispatchers.IO){Model.read(call){}}
            networkStatus="测试成功 · "+(android.os.SystemClock.elapsedRealtime()-start)+" ms"
        }
    }

    fun modifyPreset(message:String="",edit:(JSONObject)->Unit) = updateLibrary(screen,message) {
        val cfg=it.getJSONObject("settings")
        edit(requireNotNull(Presets.active(cfg)){"请先选择预设"})
    }

    fun openPanel() {
        val initial=Presets.active(settings)
        if(initial==null) {
            screen=Screen.Preset
            notice="请先导入或新建对话补全预设"
            return
        }
        val from=screen
        task {
            panel=withContext(Dispatchers.IO) {
                val html=app.assets.open("panel.html").bufferedReader().use {it.readText()}
                PanelSession(html,PresetPanel.data(initial).toString(),initial,from).also{it.scriptNames}
            }
            screen=Screen.WebPanel
        }
    }

    fun togglePanel(id:String,on:Boolean) = editPanel { Presets.setEnabled(it,id,on) }

    fun editPanel(edit:(JSONObject)->Unit) {
        val session=panel ?: return
        if(screen!=Screen.WebPanel || session.waiting)return
        task {
            val next=withContext(Dispatchers.Default){
                val body=session.snapshot()
                edit(body.getJSONObject("preset"))
                body.toString()
            }
            if(panel===session)session.receive(next)
        }
    }

    fun savePanel() {
        val session=panel ?: return
        val value=session.draft ?: return
        if(!session.dirty || session.waiting || screen!=Screen.WebPanel)return
        task {
            check(Presets.active(settings)===session.source){"当前预设已变更，请重新打开面板"}
            val next=withContext(Dispatchers.Default) {
                require(value.length<=8*1024*1024){"面板数据过大，无法保存"}
                val copy=library.copyJson()
                PresetPanel.apply(Presets.active(copy.getJSONObject("settings"))!!,JSONObject(value))
                copy
            }
            replace(next)
            session.saved(value,Presets.active(settings)!!)
            notice="预设设置已保存"
            refresh()
        }
    }

    internal fun cancelRestore() {
        pendingBackup?.file?.delete()
        pendingBackup=null
    }

    internal fun inspectBackup(uri:Uri)=task {
        cancelRestore()
        pendingBackup=withContext(Dispatchers.IO) {
            requireNotNull(app.contentResolver.openInputStream(uri)).use{Backup.read(it,app.cacheDir)}
        }
    }

    internal fun exportBackup(uri:Uri,appearance:Appearance)=task {
        val parts=backupSelection
        val prefs=PreferencesSnapshot(appearance.mode,appearance.palette,updates.automatic,appearance.nativeCards)
        withContext(Dispatchers.IO) {
            requireNotNull(app.contentResolver.openOutputStream(uri,"wt")).use {
                Backup.write(it,library,parts,prefs,::avatar)
            }
        }
        notice="备份已保存，共 ${parts.size} 类"
    }

    internal fun restoreBackup(parts:Set<Part>,appearance:Appearance)=task {
        val archive=pendingBackup ?: return@task
        val changedUrl=Part.MODEL in parts && settings.str("url")!=archive.settings.str("url")
        val (next,rendered)=withContext(Dispatchers.IO) {
            val next=archive.restore(library,parts)
            val current=next.list("roles").firstOrNull()
            val rendered=if(current==null) JSONObject() else engine.run(current,next.getJSONObject("settings"))
            if(Part.AVATARS in parts) archive.withAvatars(::avatar){write(next)} else write(next)
            next to rendered
        }
        if(Part.APP in parts) archive.preferences?.let {
            appearance.choose(it.mode,it.palette)
            appearance.enableNativeCards(it.nativeCards)
            updates.setAuto(it.automatic)
        }
        selectBook("")
        library=next
        output=rendered
        if(Part.AVATARS in parts)avatarVersion++
        if(Part.CHATS in parts)lastFailure=""
        networkStatus=""
        fetched=emptyList()
        if(Part.MODEL in parts || Part.BOOKS in parts)restoredVersion++
        cancelRestore()
        notice=if(changedUrl)"已恢复，接口已更换，请重新填写密钥" else "已恢复 ${parts.size} 类配置"
    }

    fun export(uri:Uri) = task {
        val type=exportKind
        withContext(Dispatchers.IO) {
            val text=when(type) {
                "preset" -> Presets.active(settings)!!.copyJson().apply {remove(BundledPreset.marker)}.toString(2)
                "prompts" -> Presets.exportPrompts(Presets.active(settings)!!).toString(2)
                "bias" -> Presets.bias(Presets.active(settings)!!).toString(2)
                "presetRules" -> JSONArray(Presets.rules(Presets.active(settings)!!)).toString(2)
                "chat" -> role.current().exportChat(settings.str("user"),role.name())
                "role" -> role.cardFile().toString(2)
                "world" -> WorldBooks.export(book()).toString(2)
                else -> role.getJSONArray(type).toString(2)
            }
            requireNotNull(app.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use { it.write(text) }
        }
        notice="已导出"
    }

    private fun picture(data:ByteArray,card:JSONObject) {
        val opt=BitmapFactory.Options().apply { inJustDecodeBounds=true;inSampleSize=1 }
        BitmapFactory.decodeByteArray(data,0,data.size,opt)
        require(opt.outHeight>0 && opt.outWidth>0) { "无法解码所选图片" }
        opt.inJustDecodeBounds=false
        opt.inSampleSize=1
        while(maxOf(opt.outHeight,opt.outWidth)/opt.inSampleSize>768) opt.inSampleSize*=2
        val bitmap=requireNotNull(BitmapFactory.decodeByteArray(data,0,data.size,opt))
        try {
            val target=avatar(card.str("id"))
            val stage=File(target.path+".tmp")
            try {
                stage.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG,92,it)) }
                Files.move(stage.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            } finally { stage.delete() }
        } finally { bitmap.recycle() }
    }

    fun importFile(uri:Uri,kind:String) = task {
        val data = withContext(Dispatchers.IO) {
            requireNotNull(app.contentResolver.openInputStream(uri)).use { stream ->
                val buffer = ByteArray(8192)
                val out = ByteArrayOutputStream()
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    require(out.size()+count <= Cards.LIMIT) { "文件超过 24 MB" }
                    out.write(buffer,0,count)
                }
                out.toByteArray()
            }
        }
        if(kind=="avatar") {
            withContext(Dispatchers.IO){picture(data,role)}
            avatarVersion++
            notice="头像已更新"
        } else if(kind in listOf("prompts","presetRules","bias")) {
            val next=withContext(Dispatchers.Default) {
                val copy=library.copyJson()
                val p=requireNotNull(Presets.active(copy.getJSONObject("settings")))
                val content=data.decodeToString().removePrefix("\uFEFF")
                when(kind){
                    "prompts" -> Presets.mergePrompts(p,content)
                    "presetRules" -> Presets.setRules(p,Presets.rules(p)+Cards.items("rules",content))
                    "bias" -> {
                        val rows=JSONArray(content)
                        require(rows.objects().size==rows.length() && rows.objects().all {
                            it.has("text") && it.optDouble("value") in -100.0..100.0
                        }){"请选择酒馆词元偏置数组"}
                        Tokens.bias(JSONObject().put("_bias",rows).put("model",settings.str("model")))
                        var name="导入的偏置"
                        var n=1
                        while(Presets.groups(p).has(name))name="导入的偏置 "+(++n)
                        Presets.setBias(p,rows,name)
                    }
                }
                copy
            }
            replace(next)
            refresh()
            notice="导入成功"
        } else if(kind=="preset") {
            val next=withContext(Dispatchers.IO) {
                val name=app.contentResolver.query(uri,arrayOf("_display_name"),null,null,null)?.use{
                    if(it.moveToFirst()) it.getString(0) else null
                } ?: "导入的预设"
                val preset=Presets.parse(data.decodeToString(),name)
                val copy=library.copyJson()
                val cfg=copy.getJSONObject("settings")
                val presets=cfg.optJSONArray("presets") ?: JSONArray()
                cfg.put("presets",presets.put(preset)).put("activePreset",presets.length()-1)
                copy
            }
            replace(next)
            refresh()
            presetTab=0
            val p=Presets.active(settings)!!
            notice="已启用 "+p.str("name")+" · "+p.list("prompts").size+" 条提示词 · "+Presets.rules(p).size+" 条正则"
        } else if(kind=="chat") {
            val next=withContext(Dispatchers.Default) {
                library.copyJson().also { it.list("roles").first().importChat(data.decodeToString()) }
            }
            replace(next)
            lastFailure=""
            screen=Screen.Chat
            refresh()
        } else if(kind=="world" || kind=="globalWorld") {
            val book=withContext(Dispatchers.IO) {
                val name=app.contentResolver.query(uri,arrayOf("_display_name"),null,null,null)?.use{
                    if(it.moveToFirst()) it.getString(0) else null
                } ?: "导入的世界书"
                val raw=data.decodeToString().removePrefix("\uFEFF").trim()
                WorldBooks.newBook(if(raw.startsWith("["))JSONObject().put("entries",JSONArray(raw)) else JSONObject(raw),
                    name.substringBeforeLast('.'))
            }
            insertBook(book,kind=="globalWorld")
        } else if (kind == "role") {
            var failed=false
            val card = withContext(Dispatchers.IO) {
                var icon:ByteArray?=null
                val c=Cards.parse(data,settings.str("user")){icon=it}
                icon?.let { try { picture(it,c) } catch(_:Exception) { failed=true } }
                c
            }
            insert(card)
            notice = "已导入 " + card.name() + " · " + card.list("world").size + " 条世界书 · " +
                card.list("rules").size + " 条正则 · " + card.list("scripts").size + " 个脚本" + if(failed)" · 头像无法解码，已使用首字" else ""
        } else {
            val items = withContext(Dispatchers.Default) { Cards.items(kind,data.decodeToString()) }
            val next = library.copyJson()
            val target = next.list("roles").first().getJSONArray(kind)
            items.forEach { target.put(it) }
            replace(next)
            refresh()
            notice = "已导入 " + items.size + " 项" + if (kind=="scripts") "，脚本默认关闭" else ""
        }
    }

    private suspend fun applyEvent(next:JSONObject,event:String,index:Int=-1,button:String=""):JSONObject {
        val c=next.list("roles").first()
        val chat=c.current()
        val before=chat.getJSONObject("vars").copyJson()
        val result=withContext(Dispatchers.Default) { engine.run(c,settings,event,index,button) }
        if(event!="manual") {
            val item=chat.rows().optJSONObject(chat.rows().length()-1)
            item?.put("varsBefore",before)?.put("varsAfter",chat.getJSONObject("vars").copyJson())
        }
        if(result.str("notice").isNotBlank()) notice=result.str("notice")
        return result
    }

    suspend fun regexTest(find:String,replace:String,text:String):String=withContext(Dispatchers.Default) {
        val copy=role.copyJson()
        copy.put("rulesOn",true).put("rules",JSONArray().put(JSONObject().put("findRegex",find).put("replaceString",replace)))
        val result=engine.run(copy,settings,"REGEX_TEST",button=text)
        result.str("notice").ifBlank { result.str("result").ifEmpty{"〔空文本〕"} }
    }

    fun runScript(i:Int,button:String) = task {
        val next=withContext(Dispatchers.Default){library.copyJson()}
        val result=applyEvent(next,"manual",i,button)
        replace(next)
        output=result
    }

    fun showPreview() = task {
        preview = withContext(Dispatchers.Default) {
            val copy = role.copyJson()
            val text=draft.trim().ifBlank { Presets.active(settings)?.str("send_if_empty").orEmpty() }
            if (text.isNotBlank()) {
                copy.current().getJSONArray("messages").put(JSONObject().put("role","user").put("content",text))
                copy.put("scriptsOn",false)
                engine.run(copy, settings, "MESSAGE_SENT")
            } else engine.run(copy,settings)
        }
        screen = Screen.Preview
    }

    fun send(kind:Generation=Generation.SEND) {
        val text=draft.trim().ifBlank { Presets.active(settings)?.str("send_if_empty").orEmpty() }
        if (kind==Generation.SEND && text.isEmpty()) return
        if (settings.str("model").isBlank()) { openPage(Screen.Model); return }
        task {
            generation=kind
            lastFailure=""
            val key=withContext(Dispatchers.IO) { Vault.decrypt(settings.str("secret")) }
            val work=withContext(Dispatchers.Default){library.copyJson()}
            val c=work.list("roles").first()
            val chat=c.current()
            val previous=chat.rows().optJSONObject(chat.rows().length()-1)
            val oldVars=chat.getJSONObject("vars").copyJson()
            chat.prepare(kind)
            val prepared=if(kind==Generation.SEND) {
                chat.rows().put(JSONObject().put("role","user").put("content",text).put("time",System.currentTimeMillis()))
                val result=applyEvent(work,"MESSAGE_SENT")
                replace(work)
                output=result
                draft=""
                result
            } else withContext(Dispatchers.Default){engine.run(c,settings,mode=when(kind){Generation.IMPERSONATE -> "impersonate";Generation.CONTINUE -> "continue";Generation.REGENERATE -> "regenerate";Generation.SWIPE -> "swipe";else -> "normal"})}
            val prompt=prepared.getJSONArray("prompt")

            check(prompt.length()>0){"没有可发送的内容，请检查预设的聊天记录和提示词开关"}
            check(!prepared.optBoolean("overBudget")){"上下文不足，请缩短提示词或增加上下文长度"}
            val config=Presets.config(settings)
            if(kind==Generation.IMPERSONATE && config!==settings) config.put("n",1)
            val call=withContext(Dispatchers.Default){Model.request(config,key,prompt,transport)}
            pending=call
            generating=true
            StreamingKeepAlive.start(app)
            val bodyOnly=ReplyBody.enabled(Presets.active(settings)) && kind!=Generation.IMPERSONATE
            val answer=withContext(Dispatchers.IO) {
                Model.readAll(call){ s ->
                    val shown=if(bodyOnly)ReplyBody.extract(s,streaming=true) else s
                    viewModelScope.launch { if (pending===call && generating) partial=shown }
                }
            }
            if(call.isCanceled()) return@task
            if(kind==Generation.IMPERSONATE) {draft=answer.first().content;return@task}
            val updated=if(kind==Generation.SEND) withContext(Dispatchers.Default){work.copyJson()} else work
            val target=updated.list("roles").first().current()
            val choices=JSONArray()
            val keepThoughts=config.optBoolean("show_thoughts",false)
            fun message(response:Model.Reply)=JSONObject().put("role","assistant").put("content",response.content)
                .put("wiStarts",prepared.optJSONArray("wiStarts"))
                .put("reasoning",if(keepThoughts)response.reasoning else "").put("time",System.currentTimeMillis())
            for (other in answer.drop(1)) withContext(Dispatchers.Default) {
                val alternate=updated.list("roles").first().copyJson()
                alternate.current().rows().put(message(other))
                engine.run(alternate,settings,"MESSAGE_RECEIVED")
                val row=alternate.current().list("messages").last()
                choices.put(JSONObject().put("wiStarts",row.optJSONArray("wiStarts")).put("content",row.str("content")).put("reasoning",row.str("reasoning"))
                    .put("vars",alternate.current().getJSONObject("vars")))
            }
            target.rows().put(message(answer.first()))
            val result=try { applyEvent(updated,"MESSAGE_RECEIVED") }
            catch(e:IllegalStateException) {
                notice="回复已保留，插件处理失败，请检查插件"
                JSONObject()
            }
            if((kind==Generation.REGENERATE || kind==Generation.SWIPE) && previous!=null && target.rows().length()==role.current().rows().length()) {
                target.archiveAnswer(previous,oldVars)
            }
            if(choices.length()>0) {
                val m=target.list("messages").last()
                val versions=m.optJSONArray("versions") ?: JSONArray().put(JSONObject().put("wiStarts",m.optJSONArray("wiStarts")).put("content",m.str("content"))
                    .put("reasoning",m.str("reasoning")).put("vars",target.getJSONObject("vars").copyJson()))
                choices.objects().forEach { versions.put(it) }
                m.put("versions",versions).put("selected",m.optInt("selected",0))
            }
            replace(updated)
            output=result
        }
    }

    fun stop() { pending?.cancel() }
    override fun onCleared() { stop(); cancelRestore() }
}
