package dev.tavern.nativechat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.compose.runtime.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Separate from chat generation so that stopping one cannot interrupt the other.
class CardTranslationService:Service() {
    override fun onCreate() {
        super.onCreate()
        val channel="card_translation"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel,"角色卡翻译",NotificationManager.IMPORTANCE_LOW))
        startForeground(1002,NotificationCompat.Builder(this,channel)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("正在后台翻译角色卡")
            .setContentText("在首页或角色设定中查看进度或取消")
            .setOngoing(true).build())
    }
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int)=START_NOT_STICKY
    override fun onTimeout(startId:Int,fgsType:Int) { stopSelf() }
}

internal class CardTranslationTask(val id:String,val original:JSONObject,val saved:String,
    val options:TranslationOptions,val selection:Set<CardPart> = availableCardParts(original),
    val requested:Set<CardPart> = selection) {
    fun matches(current:JSONObject):Boolean {
        val snapshot=current.toString()
        return snapshot==original.toString() || snapshot==saved
    }
    fun applyProfile(current:JSONObject):JSONObject {
        val translated=checkNotNull(ready).profile()
        val merged=current.copyJson()
        for(part in completed)if(part!=CardPart.WORLD)merged.put(part.key,translated.opt(part.key))
        return merged.copyJson()
    }
    val draft=CardTranslationDraft()
    @Volatile var removed=false
    var stored=false
    var paused by mutableStateOf(false)
    var running by mutableStateOf(false)
    var progress by mutableStateOf("")
    var error by mutableStateOf("")
    var result by mutableStateOf<JSONObject?>(null)
    private var partial by mutableStateOf<JSONObject?>(null)
    private var verified by mutableStateOf(emptySet<CardPart>())
    val ready get()=result ?: partial
    val completed get()=if(result!=null)selection else verified
    val remaining get()=selection-completed
    fun recover() {
        val card=translationSource(original)
        verified=draft.assemble(card,selection,requested)
        if(verified==selection)result=card
        else partial=card.takeIf { verified.isNotEmpty() }
    }
    var job:Job?=null
    fun cancel() { paused=true;job?.cancel() }
    val title get()=ready?.name() ?: original.name()
    val status get()=when {
        running->progress
        result!=null->"翻译完成"
        ready!=null->"已完成 ${completed.size}/${selection.size} 项，${remaining.size} 项待译"
        error.isNotEmpty()->"翻译失败"
        else->"已暂停"
    }
}

// Owned by Tavern, never by a composable. Serialize cards to avoid multiple simultaneous
// billable requests, and keep the draft until the user saves or discards it.
internal class CardTranslationQueue(private val app:Context,private val scope:CoroutineScope,private val cache:ChubPreviewCache?=null) {
    val tasks=mutableStateListOf<CardTranslationTask>()
    private val store=TranslationStore(app)
    suspend fun restore(ids:Set<String>) {
        val saved=withContext(Dispatchers.IO){store.load(ids)}
        tasks.addAll(saved.filter { find(it.id)==null })
    }
    fun close() { store.close() }
    private val worker=Mutex()
    private val service=Intent(app,CardTranslationService::class.java)
    var foregroundUnavailable by mutableStateOf(false)
        private set

    fun find(id:String)=tasks.find { it.id==id }

    fun remove(task:CardTranslationTask) {
        if(!task.running && find(task.id)===task)discard(setOf(task.id))
    }

    fun discard(ids:Set<String>) {
        tasks.filter { it.id in ids }.forEach {
            it.removed=true
            it.cancel()
            tasks.remove(it)
            store.delete(it.id)
        }
    }

    fun start(role:JSONObject,profile:JSONObject,translator:ChubTranslator,resume:Boolean=false,
        selection:Set<CardPart>?=null,library:List<JSONObject> = emptyList()):Boolean {
        val id=role.getString("id")
        val existing=find(id)
        if(existing?.running==true || existing?.result!=null)return true
        val options=translator.options.copy(enabled=false)
        val current=translationSource(role,profile)
        val previous=existing?.takeIf { resume && it.matches(current) }
        val source=previous?.original ?: current
        val available=availableCardParts(source)
        val pending=previous?.remaining ?: role.pendingTranslation().intersect(available)
        val selected=selection?.toSet() ?: pending.ifEmpty { available }
        require(selected.isNotEmpty())
        val path=role.str("chubPath")
        if(existing==null && tasks.size>=4)return false
        val combined=(previous?.selection ?: pending)+selected
        val task=CardTranslationTask(id,source,translationSource(role).toString(),options,combined,selected)
        if(previous!=null)task.inherit(previous) else task.resumeSaved(role)
        // Replace the checkpoint atomically on the next store.save, without a delete gap.
        if(existing!=null) {
            existing.removed=true
            tasks.remove(existing)
        }
        tasks.add(task)
        if(tasks.none { it.running }) {
            foregroundUnavailable=try {
                ContextCompat.startForegroundService(app,service)
                false
            } catch(_:RuntimeException){true}
        }
        task.running=true
        task.paused=false
        task.progress="等待翻译"
        task.error=""
        task.draft.save={live->store.save(task,live)}
        task.draft.checkpoint={block->store.save(task,segment=block)}
        task.draft.wait={ms->waitForConnection(app,ms,{task.paused}){task.progress="网络断开，正在等待恢复…"}}
        task.job=scope.launch {
            try {
                val saved=async(Dispatchers.IO){runCatching { store.save(task) }}
                worker.withLock {
                    saved.await().getOrThrow()
                    task.progress="正在准备翻译…"
                    val cached=if(path.isBlank() || CardPart.NAME !in selected)null else try {
                        cache?.byPath(options,path)?.takeIf { it.first.title==task.original.name() }?.second?.title
                    } catch(_:android.database.sqlite.SQLiteException){null}
                    val translated=withContext(Dispatchers.Default) {
                        if(translator.usesAgent && previous==null)task.readApproved(role,library)
                        translator.card(task.original,cached,task.draft,selected){task.progress=it}
                    }
                    if(selected==combined)task.result=translated
                }
            } catch(e:CancellationException){throw e}
            catch(e:Exception){task.error=translationMessage(e)}
            finally {
                withContext(NonCancellable) {
                    try { withContext(Dispatchers.IO) {
                        if(task.result==null)task.recover()
                        store.save(task)
                    } }
                    catch(_:android.database.sqlite.SQLiteException) { task.error="无法保存进度，请检查本机存储空间。" }
                }
                task.draft.report={}
                task.draft.checkpoint={}
                task.draft.units.clear()
                task.draft.memory.clear()
                task.running=false
                task.job=null
                if(tasks.none { it.running }) {
                    if(!foregroundUnavailable)app.stopService(service)
                    foregroundUnavailable=false
                }
            }
        }
        return true
    }
}
