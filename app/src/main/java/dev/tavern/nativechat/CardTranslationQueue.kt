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
    val options:TranslationOptions) {
    fun matches(current:JSONObject):Boolean {
        val snapshot=current.toString()
        return snapshot==original.toString() || snapshot==saved
    }
    val draft=CardTranslationDraft()
    @Volatile var removed=false
    var stored=false
    var paused by mutableStateOf(false)
    var running by mutableStateOf(false)
    var progress by mutableStateOf("")
    var error by mutableStateOf("")
    var result by mutableStateOf<JSONObject?>(null)
    var job:Job?=null
    fun cancel() { paused=true;job?.cancel() }
    val title get()=result?.name() ?: original.name()
    val status get()=when {
        running->progress
        result!=null->"翻译完成"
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
        if(!task.running)discard(setOf(task.id))
    }

    fun discard(ids:Set<String>) {
        tasks.filter { it.id in ids }.forEach {
            it.removed=true
            it.cancel()
            tasks.remove(it)
            store.delete(it.id)
        }
    }

    fun start(role:JSONObject,profile:JSONObject,translator:ChubTranslator,resume:Boolean=false):Boolean {
        val id=role.getString("id")
        val existing=find(id)
        if(existing?.running==true || existing?.result!=null)return true
        val options=translator.options.copy(enabled=false)
        val source=translationSource(role,profile)
        val path=role.str("chubPath")
        if(existing==null && tasks.size>=4)return false
        val task=if(existing!=null && existing.options==options &&
            (existing.original.toString()==source.toString() || resume && existing.matches(source)))
            existing
        else {
            if(existing!=null)remove(existing)
            CardTranslationTask(id,source,translationSource(role).toString(),options).also { tasks.add(it) }
        }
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
        task.draft.wait={ms->waitForConnection(app,ms,{task.paused}){task.progress="网络断开，正在等待恢复…"}}
        task.job=scope.launch {
            try {
                val saved=async(Dispatchers.IO){runCatching { store.save(task) }}
                worker.withLock {
                    saved.await().getOrThrow()
                    task.progress="正在准备翻译…"
                    val cached=if(path.isBlank())null else try {
                        cache?.byPath(options,path)?.takeIf { it.first.title==task.original.name() }?.second?.title
                    } catch(_:android.database.sqlite.SQLiteException){null}
                    task.result=withContext(Dispatchers.Default) {
                        translator.card(task.original,cached,task.draft){task.progress=it}
                    }
                }
            } catch(e:CancellationException){throw e}
            catch(e:Exception){task.error=translationMessage(e)}
            finally {
                withContext(NonCancellable) {
                    try { withContext(Dispatchers.IO) { store.save(task) } }
                    catch(_:android.database.sqlite.SQLiteException) { task.error="无法保存进度，请检查本机存储空间。" }
                }
                task.draft.report={}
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
