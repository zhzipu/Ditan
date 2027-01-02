package dev.tavern.nativechat

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import androidx.compose.runtime.*
import androidx.core.content.edit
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
import java.util.zip.ZipFile

enum class Screen { Library, Chat, Profile, Plugins, Model, History, Preview, Preset, WebPanel, Chub }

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
    // Browsing a profile must not promote its chat to "上次对话".
    private var profileId by mutableStateOf<String?>(null)
    val role:JSONObject get() {
        val all=roles
        val id=profileId
        return if(screen==Screen.Profile && id!=null)all.first { it.str("id")==id } else all.first()
    }
    val settings get() = library.getJSONObject("settings")
    private val translationPrefs by lazy {
        app.getSharedPreferences("chub_translation",android.content.Context.MODE_PRIVATE)
    }
    internal var chubTranslation by mutableStateOf(TranslationOptions.load(translationPrefs))
        private set
    // Snapshot the former shared options before either settings dialog can change them.
    private val cardTranslationPrefs=app.getSharedPreferences("card_translation_options",android.content.Context.MODE_PRIVATE).also {
        if(!it.contains("engine"))chubTranslation.copy(enabled=false).save(it)
    }
    internal var cardTranslation by mutableStateOf(TranslationOptions.load(cardTranslationPrefs))
        private set
    internal var baiduCredentials by mutableStateOf(BaiduCredentials(
        translationPrefs.getString("baiduAppId","").orEmpty(),translationPrefs.getString("baiduSecret","").orEmpty()))
        private set
    internal fun saveTranslation(scope:TranslationScope,value:TranslationOptions,credentials:BaiduCredentials=baiduCredentials) {
        if(credentials!==baiduCredentials) {
            translationPrefs.edit {
                putString("baiduAppId",credentials.appId)
                putString("baiduSecret",credentials.encrypted)
            }
            baiduCredentials=credentials
        }
        when(scope) {
            TranslationScope.BROWSER->{
                value.save(translationPrefs)
                chubTranslation=value
            }
            TranslationScope.CARD->{
                cardTranslation=value.copy(enabled=false)
                cardTranslation.save(cardTranslationPrefs)
            }
        }
    }
    internal var cardAgent by mutableStateOf(translationPrefs.getBoolean("cardAgent",false))
        private set
    internal fun useCardAgent(enabled:Boolean) {
        cardAgent=enabled
        translationPrefs.edit { putBoolean("cardAgent",enabled) }
    }
    internal fun translator(value:TranslationOptions,agent:Boolean=false)=
        ChubTranslator.create(value,settings,transport,agent,baiduCredentials)
    internal suspend fun testBaidu(value:TranslationOptions,credentials:BaiduCredentials) {
        BaiduApi(value.copy(source="en",target="zh-Hans"),transport,credentials)
            .send(listOf("Hello"),"只返回译文。")
    }
    internal val chubPreviews=ChubPreviewCache(app)
    internal val cardTranslations=CardTranslationQueue(app,viewModelScope,chubPreviews)
    internal val chubLabels by lazy {
        ChubLabels(app.getSharedPreferences("chub_tag_translations",android.content.Context.MODE_PRIVATE)) { tags->
            val options=chubTranslation
            if(options.baidu) {
                val values=translator(options.copy(source="",target="zh-Hans")).previews(tags)
                JSONObject().also { obj->values.forEachIndexed { i,value->obj.put(i.toString(),value) } }.toString()
            } else ChubLabels.request(settings,transport,tags,options.model)
        }
    }
    val currentPreset get()=Presets.active(settings,roles.firstOrNull()?.currentOrNull())
    internal fun cardSession(rows:List<JSONObject>)=CardSession(engine,role,settings,rows)
    val ready get() = library.has("roles")
    var screen by mutableStateOf(Screen.Library)
    var origin by mutableStateOf(Screen.Library)
    internal var creatingRole by mutableStateOf(false)
        private set
    private val drafts = mutableStateMapOf<String,String>()
    private val chatId get() = roles.firstOrNull()?.currentOrNull()?.str("id").orEmpty()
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
    var summarizing by mutableStateOf(false)
        private set
    @Volatile private var stopRequested=false
    private val replyDrafts=ReplyDrafts(File(app.noBackupFilesDir,"unfinished_replies"))
    internal var recoveryStatus by mutableStateOf("")
        private set

    internal fun canResumeReply():Boolean {
        val chat=role.current()
        return replyDrafts[replyDrafts.key(role,chat,settings)].isNotBlank() && Presets.config(settings,chat).optInt("n",1)==1
    }
    var completedReplies by mutableIntStateOf(0)
        private set
    var partial by mutableStateOf("")
    var output by mutableStateOf(JSONObject())
    var preview by mutableStateOf(JSONObject())
    @Volatile private var pending: Call? = null

    init {
        task {
            val value = withContext(Dispatchers.IO) {
                val backup=File(db.path+".bak")
                val stored=if (db.exists() || backup.exists())
                    JSONObject((if(db.exists()) db else backup).readText())
                else {
                    val png=app.assets.open("Seraphina.png").use { it.readBytes() }
                    val demo=Cards.parse(png,"旅人")
                    picture(png,demo)
                    JSONObject().put("roles",JSONArray().put(demo)).put("settings",JSONObject()
                        .put("user","旅人").put("url","https://api.openai.com/v1").put("model","")
                        .put("system","以角色身份自然地继续对话。").put("stream",true))
                }
                if(BundledPreset.installOnce(stored.getJSONObject("settings"),::presetSource)) write(stored)
                replyDrafts.restore(stored)
                stored
            }
            try { cardTranslations.restore(value.list("roles").map { it.str("id") }.toSet()) }
            catch(_:android.database.sqlite.SQLiteException){notice="无法读取本地翻译任务，请检查存储空间。"}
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
        val chat=it.list("roles").first().current()
        val current=chat.optJSONObject("sessionPreset") ?: presets.getJSONObject(index)
        val restored=if(BundledPreset.isBuiltIn(current)) BundledPreset.create(presetSource())
            else Presets.starter(current.str("name"))
        if(chat.has("sessionPreset"))chat.put("sessionPreset",restored) else presets.put(index,restored)
    }

    private fun task(failurePrefix:String="",block:suspend ()->Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try { block() }
            catch (e:CancellationException) { throw e }
            catch (e:Exception) {
                notice = failurePrefix + when {
                    generating && stopRequested -> "已停止生成"
                    e is JSONException -> "数据格式不正确，请检查文件或模型响应"
                    e is java.net.SocketTimeoutException -> "响应超时，请检查网络或换用其他模型"
                    e is java.net.UnknownHostException -> "无法解析服务器地址，请检查域名和网络"
                    e is javax.net.ssl.SSLException -> "HTTPS 握手失败，请检查证书和地址"
                    e is IOException -> if (pending != null) "连接失败，请检查网络和模型地址" else "读写文件失败"
                    e is java.security.GeneralSecurityException -> "无法读取密钥，请在模型设置中重新输入"
                    else -> e.message?.take(240) ?: "处理失败"
                }
                if (screen==Screen.Model) networkStatus=notice
                if (generating && !summarizing && !stopRequested) lastFailure=notice
            } finally {
                if (generating) StreamingKeepAlive.stop(app)
                pending = null
                generating = false
                summarizing=false
                recoveryStatus=""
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
        replyDrafts.prune(value)
    }

    private suspend fun replace(next:JSONObject) {
        withContext(Dispatchers.IO) { write(next) }
        library = next
    }

    private suspend fun refresh() {
        output = JSONObject()
        val active=roles.firstOrNull()?.takeIf { it.currentOrNull()!=null } ?: return
        output = withContext(Dispatchers.Default) { engine.run(active,settings) }
        output.str("notice").takeIf { it.isNotEmpty() }?.let { notice = it }
    }

    fun back() {
        screen = when(screen) {
            Screen.Model,Screen.Profile -> origin
            Screen.WebPanel -> (panel?.from ?: Screen.Chat).also {panel=null}
            Screen.Chat,Screen.Chub -> Screen.Library
            else -> Screen.Chat
        }
    }

    fun openPage(page: Screen) {
        if(page==Screen.Model) { networkStatus=""; fetched=emptyList() }
        if(page==Screen.Profile) {
            profileId=null
            creatingRole=screen==Screen.Library
        }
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

    internal fun openRoleProfile(id:String) {
        if(busy || roles.none { it.str("id")==id })return
        creatingRole=false
        profileId=id
        origin=screen
        screen=Screen.Profile
    }

    internal fun saveProfile(profile:JSONObject,applied:CardTranslationTask?,newGreeting:Int?=null,
        onSaved:()->Unit={})=task {
        val edited=profile.copyJson()
        val id=role.getString("id")
        val next=withContext(Dispatchers.Default) {
            val updated=library.copyJson()
            val all=updated.list("roles").toMutableList()
            val target=all.first { it.str("id")==id }
            if(applied!=null) {
                check(target.str("id")==applied.id && applied.matches(translationSource(target))) {
                    "角色设定已变化，请重新翻译。"
                }
                applied.recordOn(target)
            }
            target.put("profile",edited)
            if(newGreeting!=null) {
                target.newChat(updated.getJSONObject("settings").str("user"),newGreeting)
                if(target!==all.first()) {
                    all.remove(target)
                    all.add(0,target)
                    updated.put("roles",JSONArray(all))
                }
            }
            updated
        }
        replace(next)
        if(applied!=null)cardTranslations.discard(setOf(applied.id))
        if(newGreeting!=null) {
            lastFailure=""
            selectBook("")
            screen=Screen.Chat
            refresh()
        } else {
            onSaved()
            if(screen==Screen.Chat || origin==Screen.Chat)refresh()
            notice="保存成功"
        }
    }

    internal fun clearTranslation(id:String,onRestored:(JSONObject)->Unit)=task {
        check(role.str("id")==id && cardTranslations.find(id)?.running!=true) { "请先暂停翻译。" }
        val next=withContext(Dispatchers.Default) {
            library.copyJson().also { it.list("roles").first { card->card.str("id")==id }.restoreTranslation() }
        }
        replace(next)
        cardTranslations.discard(setOf(id))
        onRestored(role.profile().copyJson())
        refresh()
    }

    fun setChatCompression(enabled:Boolean) = change { db ->
        val chat=db.list("roles").first().current()
        val prefs=Compression.options(db.getJSONObject("settings"),chat)?.copyJson() ?: Compression.defaults()
        chat.put("compression",prefs.put("enabled",enabled))
    }

    fun select(i:Int, chatIndex:Int=0) {
        val selected=roles[i]
        if(selected.currentOrNull()==null)return openRoleProfile(selected.getString("id"))
        selectBook("")
        lastFailure=""
        change(Screen.Chat) {
            val all = it.list("roles").toMutableList()
            all.add(0,all.removeAt(i))
            all.first().openChat(chatIndex)
            all.first().current().remove("hideFromRecent")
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
        for(k in listOf("worldBooks","wi","ruleOptions","compression"))config.put(k,settings.opt(k))
        config.put("secret", encrypted).put("presets",settings.optJSONArray("presets")).put("activePreset",settings.optInt("activePreset",-1))
        replace(library.copyJson().put("settings",config))
        screen = origin
        refresh()
        notice = "模型设置已保存"
    }

    fun add(profile:JSONObject) = task {
        val card = Cards.parseRole(profile.toString().encodeToByteArray())
        insert(card)
        notice="保存成功"
    }

    internal fun importChub(download:ChubDownload)=task("导入失败：") {
        val card=download.role
        val avatarSaved=withContext(Dispatchers.IO) {
            runCatching { picture(download.png,card) }.isSuccess
        }
        insert(card)
        notice="已导入「${card.name()}」"+if(avatarSaved)"" else " · 头像无法解码，已使用首字"
    }

    private fun editImportedRole() {
        tab=LibraryTab.ROLES
        profileId=null
        creatingRole=false
        origin=if(screen==Screen.Chub)Screen.Chub else Screen.Library
        screen=Screen.Profile
    }

    private suspend fun insert(card:JSONObject) {
        selectBook("")
        card.linkImportedBook(settings)
        replace(library.copyJson().put("roles",JSONArray(listOf(card)+roles)))
        lastFailure=""
        clearLibrarySearch()
        if(card.currentOrNull()==null)editImportedRole()
        else {
            tab=LibraryTab.RECENT
            draft=""
            screen=Screen.Chat
        }
        refresh()
    }

    fun deleteFrom(index:Int) {
        lastFailure=""
        editRole {it.current().truncateFrom(index)}
    }

    fun avatar(id:String) = File(app.filesDir, "avatar-" + id + ".jpg")
    fun removeRole() = removeRoles(setOf(role.getString("id")))

    private fun selectedRoles(ids:Set<String>):List<JSONObject> {
        val selected=roles.filter { it.str("id") in ids }
        require(ids.isNotEmpty() && selected.size==ids.size) { "角色列表已变化，请重新选择" }
        return selected
    }

    internal fun removeRoles(ids:Set<String>) = task {
        val removed=selectedRoles(ids)
        val chats=removed.flatMap { it.list("chats") }
        val removingCurrent=roles.first().str("id") in ids
        // Chats, branches and message variants all live under their owning role.
        val next=JSONObject()
        for(key in library.keys())if(key!="roles")next.put(key,library.get(key))
        next.put("roles",JSONArray(roles.filterNot { it.str("id") in ids }))
        replace(next)
        cardTranslations.discard(ids)
        screen=Screen.Library
        chats.forEach { drafts.remove(it.str("id")) }
        preview=JSONObject()
        if(removingCurrent) {
            selectBook("")
            lastFailure=""
            output=JSONObject()
        }
        val failed=withContext(Dispatchers.IO) {
            ids.count { id -> avatar(id).let { it.exists() && !it.delete() } }
        }
        if(removingCurrent)refresh()
        notice="已删除 "+removed.size+" 个角色和 "+chats.size+" 段对话"+
            if(failed>0)"，有 "+failed+" 个头像未能清理" else ""
    }

    internal fun exportRoles(uri:Uri,ids:Set<String>) = task("导出失败：") {
        val selected=selectedRoles(ids)
        withContext(Dispatchers.IO) {
            requireNotNull(app.contentResolver.openOutputStream(uri,"wt")).use {
                writeRoleCards(it,selected,::avatar)
            }
        }
        notice="已导出 "+selected.size+" 张角色卡"
    }

    internal fun removeChats(ids:Set<String>) = task {
        val activeRemoved=chatId in ids
        val next=withContext(Dispatchers.Default) {
            val copy=library.copyJson()
            var count=0
            for(card in copy.list("roles")) {
                val chats=card.list("chats")
                val kept=chats.filterNot { it.str("id") in ids }
                if(kept.size==chats.size)continue
                count+=chats.size-kept.size
                card.put("chats",JSONArray(kept))
                if(kept.isEmpty()) {
                    // The chat screen needs a current conversation even after removing the last one.
                    card.newChat(settings.str("user"))
                    card.current().put("hideFromRecent",true)
                }
            }
            require(count>0 && count==ids.size) { "对话列表已变化，请重新选择" }
            copy
        }
        replace(next)
        ids.forEach { drafts.remove(it) }
        preview=JSONObject()
        if(activeRemoved) {
            lastFailure=""
            refresh()
        }
        notice="已删除 ${ids.size} 段对话"
    }

    internal fun exportChats(uri:Uri,ids:Set<String>) = task("导出失败：") {
        withContext(Dispatchers.IO) {
            val chats=roles.flatMap { card ->
                card.list("chats").filter { it.str("id") in ids }.map { SavedChat(card,it) }
            }
            require(chats.isNotEmpty() && chats.size==ids.size) { "对话列表已变化，请重新选择" }
            requireNotNull(app.contentResolver.openOutputStream(uri,"wt")).use {
                writeChats(it,chats,settings.str("user"))
            }
        }
        notice="已导出 ${ids.size} 段对话"
    }

    // Keep lists for saved settings separate from the model page's unsaved URL and key.
    internal suspend fun configuredModels():List<String> {
        val cfg=settings
        return withContext(Dispatchers.IO) {
            Model.readModels(Model.models(cfg.str("url"),Vault.decrypt(cfg.str("secret")),transport))
        }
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
        edit(requireNotNull(Presets.active(cfg,it.list("roles").first().current())){"请先选择预设"})
    }

    fun openPanel() {
        val initial=currentPreset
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
            check(currentPreset===session.source){"当前预设已变更，请重新打开面板"}
            val next=withContext(Dispatchers.Default) {
                require(value.length<=8*1024*1024){"面板数据过大，无法保存"}
                val copy=library.copyJson()
                PresetPanel.apply(Presets.active(copy.getJSONObject("settings"),copy.list("roles").firstOrNull()?.current())!!,JSONObject(value))
                copy
            }
            replace(next)
            session.saved(value,currentPreset!!)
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
        val prefs=PreferencesSnapshot(appearance.mode,appearance.palette,updates.automatic,appearance.nativeCards,appearance.readFromStart)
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
            val rendered=if(current?.currentOrNull()==null) JSONObject() else engine.run(current,next.getJSONObject("settings"))
            if(Part.AVATARS in parts) archive.withAvatars(::avatar){write(next)} else write(next)
            next to rendered
        }
        if(Part.APP in parts) archive.preferences?.let {
            appearance.choose(it.mode,it.palette)
            appearance.enableNativeCards(it.nativeCards)
            appearance.enableReadFromStart(it.readFromStart)
            updates.setAuto(it.automatic)
        }
        selectBook("")
        library=next
        output=rendered
        if(origin==Screen.Chat && roles.firstOrNull()?.currentOrNull()==null)origin=Screen.Library
        if(Part.CARDS in parts)cardTranslations.discard(cardTranslations.tasks.map { it.id }.toSet())
        if(Part.AVATARS in parts)avatarVersion++
        if(Part.CHATS in parts)lastFailure=""
        networkStatus=""
        fetched=emptyList()
        if(Part.MODEL in parts || Part.BOOKS in parts)restoredVersion++
        cancelRestore()
        notice=if(changedUrl)"已恢复，接口已更换，请重新填写密钥" else "已恢复 ${parts.size} 类配置"
    }

    fun export(uri:Uri) {
        if(exportKind=="role")exportRoles(uri,setOf(role.getString("id")))
        else exportData(uri)
    }

    private fun exportData(uri:Uri) = task {
        val type=exportKind
        withContext(Dispatchers.IO) {
            val text=when(type) {
                "preset" -> currentPreset!!.copyJson().apply {remove(BundledPreset.marker)}.toString(2)
                "prompts" -> Presets.exportPrompts(currentPreset!!).toString(2)
                "bias" -> Presets.bias(currentPreset!!).toString(2)
                "presetRules" -> JSONArray(Presets.rules(currentPreset!!)).toString(2)
                "chat" -> role.current().exportChat(settings.str("user"),role.name(),role.str("id"))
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

    private fun fileName(uri:Uri):String = runCatching {
        app.contentResolver.query(uri,arrayOf("_display_name"),null,null,null)?.use {
            if(it.moveToFirst())it.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment.orEmpty()

    fun importFile(uri:Uri,kind:String) = task("导入失败：") {
        var archive:File?=null
        val data = withContext(Dispatchers.IO) {
            requireNotNull(app.contentResolver.openInputStream(uri)).buffered().use { stream ->
                if(kind=="auto" && stream.isZip()) {
                    archive=Backup.cacheZip(stream,app.cacheDir)
                    return@withContext null
                }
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
        if(data==null) {
            val file=checkNotNull(archive)
            try {
                if(withContext(Dispatchers.IO) { ZipFile(file).use { it.getEntry("config.json")!=null } }) {
                    val backup=withContext(Dispatchers.IO) { Backup.read(file) }
                    cancelRestore()
                    pendingBackup=backup
                } else importLibraryFiles(file)
            } finally {
                if(pendingBackup?.file!=file)file.delete()
            }
            return@task
        }
        val type=if(kind=="auto")withContext(Dispatchers.IO) { detectImport(data,fileName(uri)) } else kind
        if(kind=="auto" && type=="chat") {
            importLibraryFiles(null,data)
            return@task
        }
        if(type in listOf("world","globalWorld","chat","scripts","rules"))
            require(roles.isNotEmpty()){"请先导入或新建角色"}
        importData(uri,type,data,kind=="auto")
    }

    private suspend fun importLibraryFiles(file:File?,singleChat:ByteArray?=null) {
        val batch=withContext(Dispatchers.Default) { LibraryImport(library) }
        try {
            withContext(Dispatchers.IO) {
                if(file!=null)ZipFile(file).use { batch.read(it,::picture) }
                else batch.chats.add(parseChat(checkNotNull(singleChat).decodeToString()))
                batch.finish()
            }
            replace(batch.library)
        } catch(e:Exception) {
            withContext(NonCancellable+Dispatchers.IO) { batch.cards.forEach { avatar(it.getString("id")).delete() } }
            throw e
        }
        selectBook("")
        lastFailure=""
        clearLibrarySearch()
        if(batch.cards.isNotEmpty())editImportedRole()
        else {
            tab=LibraryTab.RECENT
            screen=if(file==null)Screen.Chat else Screen.Library
        }
        refresh()
        notice=batch.summary()
    }

    private suspend fun importData(uri:Uri,kind:String,data:ByteArray,automatic:Boolean) {
        if(kind=="avatar") {
            withContext(Dispatchers.IO){picture(data,role)}
            avatarVersion++
            notice="头像已更新"
        } else if(kind in listOf("prompts","presetRules","bias")) {
            val next=withContext(Dispatchers.Default) {
                val copy=library.copyJson()
                val p=requireNotNull(Presets.active(copy.getJSONObject("settings"),copy.list("roles").firstOrNull()?.current())){"请先启用一个预设"}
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
                val name=fileName(uri).ifBlank{"导入的预设"}
                val preset=Presets.parse(data.decodeToString(),name)
                val copy=library.copyJson()
                val cfg=copy.getJSONObject("settings")
                val presets=cfg.optJSONArray("presets") ?: JSONArray()
                cfg.put("presets",presets.put(preset))
                if(!automatic && screen==Screen.Preset)Presets.selectForChat(cfg,copy.list("roles").first().current(),presets.length()-1)
                else cfg.put("activePreset",presets.length()-1)
                copy
            }
            replace(next)
            refresh()
            presetTab=0
            val p=settings.list("presets").last()
            notice="已启用 "+p.str("name")+" · "+p.list("prompts").size+" 条提示词 · "+Presets.rules(p).size+" 条正则"
        } else if(kind=="chat") {
            val next=withContext(Dispatchers.Default) {
                library.copyJson().also { it.list("roles").first().importChat(data.decodeToString()) }
            }
            replace(next)
            lastFailure=""
            screen=Screen.Chat
            refresh()
            notice="已为「${role.name()}」导入对话"
        } else if(kind=="world" || kind=="globalWorld") {
            val book=withContext(Dispatchers.IO) {
                val name=fileName(uri).ifBlank{"导入的世界书"}
                val raw=data.decodeToString().removePrefix("\uFEFF").trim()
                WorldBooks.newBook(if(raw.startsWith("["))JSONObject().put("entries",JSONArray(raw)) else JSONObject(raw),
                    name.substringBeforeLast('.'))
            }
            insertBook(book,kind=="globalWorld")
        } else if (kind == "role") {
            var failed=false
            val card = withContext(Dispatchers.IO) {
                var icon:ByteArray?=null
                val c=Cards.parseRole(data){icon=it}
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
            notice = "已为「${role.name()}」导入 ${items.size} " + if(kind=="scripts")"个脚本，默认关闭" else "条正则"
        }
    }

    private suspend fun applyEvent(next:JSONObject,event:String,index:Int=-1,button:String=""):JSONObject {
        val c=next.list("roles").first()
        val chat=c.current()
        val before=chat.getJSONObject("vars").copyJson()
        val result=withContext(Dispatchers.Default) { engine.run(c,settings,event,index,button,collectHistory=event=="MESSAGE_SENT") }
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
            val text=draft.trim().ifBlank { currentPreset?.str("send_if_empty").orEmpty() }
            if (text.isNotBlank()) {
                copy.current().getJSONArray("messages").put(JSONObject().put("role","user").put("content",text))
                copy.put("scriptsOn",false)
                engine.run(copy, settings, "MESSAGE_SENT")
            } else engine.run(copy,settings)
        }
        screen = Screen.Preview
    }

    private suspend fun summarize(plan:Compression.Plan,key:String):String {
        val call=Model.request(plan.config,key,plan.rows,transport)
        pending=call
        return withContext(Dispatchers.IO){Model.read(call){}}
    }

    // Work on a private copy: cancelling a multi-request rebuild keeps all previous memories.
    fun compactChat(rebuild:Boolean) = task {
        stopRequested=false
        val prefs=Compression.options(settings,role.current())
        require(prefs!=null && prefs.optBoolean("enabled")) { "请先开启压缩会话" }
        require(prefs.str("model").isNotBlank() || settings.str("model").isNotBlank()) { "请先设置模型" }
        val work=withContext(Dispatchers.Default){library.copyJson()}
        val card=work.list("roles").first()
        val chat=card.current()
        if(rebuild)chat.remove("summary")
        val target=chat.rows().length()-Compression.tail(settings,Presets.config(settings,chat),prefs)
        val key=withContext(Dispatchers.IO){Vault.decrypt(settings.str("secret"))}
        val prepared=withContext(Dispatchers.Default){engine.run(card,settings,collectHistory=true)}
        var count=chat.rows().length()-(prepared.optJSONArray("compressionRows")?.length() ?: 0)
        var calls=0
        do {
            val plan=withContext(Dispatchers.Default) {
                Compression.plan(settings,card,prepared,force=true)
            }
            if(stopRequested)return@task
            require(plan!=null && plan.count>count) { "没有可压缩的内容，请检查保留条数、消息长度及预设的聊天记录开关" }
            if(calls==0) {
                generating=true
                summarizing=true
                StreamingKeepAlive.start(app)
            }
            partial="正在整理记忆 · 第 ${count+1}–${plan.count} 条，共 $target 条"
            val reply=summarize(plan,key)
            if(stopRequested)return@task
            withContext(Dispatchers.Default){Compression.store(settings,card,plan,reply)}
            count=plan.count
            calls++
        } while(rebuild && count<target && !stopRequested)
        if(stopRequested)return@task
        val rendered=withContext(Dispatchers.Default){engine.run(card,settings)}
        require(!rendered.optBoolean("overBudget")) { "摘要超出上下文，已保留原记忆" }
        if(stopRequested)return@task
        replace(work)
        output=rendered
        notice="已整理前 $count 条消息，共请求 $calls 次"
    }

    fun send(kind:Generation=Generation.SEND,resume:Boolean=false) {
        val text=draft.trim().ifBlank { currentPreset?.str("send_if_empty").orEmpty() }
        if (kind==Generation.SEND && text.isEmpty()) return
        if (settings.str("model").isBlank()) { openPage(Screen.Model); return }
        task {
            generation=kind
            stopRequested=false
            lastFailure=""
            val key=withContext(Dispatchers.IO) { Vault.decrypt(settings.str("secret")) }
            var work=withContext(Dispatchers.Default){library.copyJson()}
            val c=work.list("roles").first()
            val chat=c.current()
            val previous=chat.rows().optJSONObject(chat.rows().length()-1)
            val oldVars=chat.getJSONObject("vars").copyJson()
            chat.prepare(kind)
            val mode=when(kind){Generation.IMPERSONATE -> "impersonate";Generation.CONTINUE -> "continue";Generation.REGENERATE -> "regenerate";Generation.SWIPE -> "swipe";else -> "normal"}
            var prepared=if(kind==Generation.SEND) {
                chat.rows().put(JSONObject().put("role","user").put("content",text).put("time",System.currentTimeMillis()))
                val result=applyEvent(work,"MESSAGE_SENT")
                replace(work)
                output=result
                draft=""
                result
            } else withContext(Dispatchers.Default){engine.run(c,settings,mode=mode,collectHistory=kind!=Generation.IMPERSONATE)}
            val plan=withContext(Dispatchers.Default) { Compression.plan(settings,c,prepared) }
            prepared.remove("compressionRows")
            if(stopRequested)return@task
            if(plan!=null) {
                generating=true
                summarizing=true
                StreamingKeepAlive.start(app)
                try {
                    val reply=summarize(plan,key)
                    if(stopRequested)return@task
                    val (candidate,rendered)=withContext(Dispatchers.Default) {
                        val candidate=work.copyJson()
                        val card=candidate.list("roles").first()
                        Compression.store(settings,card,plan,reply)
                        // Rebuild only the prompt. MESSAGE_SENT has already run once.
                        candidate to engine.run(card,settings,mode=mode)
                    }
                    if(!rendered.optBoolean("overBudget")) {
                        work=candidate
                        prepared=rendered
                    } else notice="摘要放不进上下文，本次使用原有历史"
                } catch(e:CancellationException) { throw e }
                catch(_:Exception) {
                    if(stopRequested)return@task
                    notice="压缩未成功，本次使用原有历史"
                } finally { summarizing=false }
            }
            if(stopRequested)return@task
            val prompt=prepared.getJSONArray("prompt")

            check(prompt.length()>0){"没有可发送的内容，请检查预设的聊天记录和提示词开关"}
            check(!prepared.optBoolean("overBudget")){"上下文不足，请缩短提示词或增加上下文长度"}
            val config=Presets.config(settings,chat)
            if(kind==Generation.IMPERSONATE && config!==settings) config.put("n",1)
            if(!generating) {
                generating=true
                StreamingKeepAlive.start(app)
            }
            val bodyOnly=ReplyBody.enabled(Presets.ruleSource(settings,chat)) && kind!=Generation.IMPERSONATE
            val answer=withContext(Dispatchers.IO) {
                val id=if(kind in setOf(Generation.SEND,Generation.RETRY) && config.optInt("n",1)==1)
                    replyDrafts.key(c,chat,settings) else null
                fun show(s:String) { partial=if(bodyOnly)ReplyBody.extract(s,streaming=true) else s }
                if(id!=null) {
                    val initial=if(resume)replyDrafts[id] else ""
                    if(!resume && replyDrafts[id].isNotEmpty())replyDrafts.save(id,"")
                    generateReply(config,key,prompt,transport,initial,{stopRequested},
                        register={ pending=it },update=::show,save={replyDrafts.save(id,it)},
                        wait={ ms->waitForConnection(app,ms,{stopRequested}) { recoveryStatus="网络已断开，等待恢复…" } },
                        progress={ recoveryStatus=it })
                } else {
                    val call=Model.request(config,key,prompt,transport)
                    pending=call
                    if(stopRequested)throw CancellationException()
                    Model.readAll(call){ show(it) }
                }
            }
            if(stopRequested || pending?.isCanceled()==true)return@task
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
            completedReplies++
        }
    }

    fun stop() { stopRequested=true;pending?.cancel() }
    override fun onCleared() { stop(); cancelRestore(); chubPreviews.close();cardTranslations.close() }
}
