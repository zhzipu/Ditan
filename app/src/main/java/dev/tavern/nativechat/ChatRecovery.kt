package dev.tavern.nativechat

import android.util.AtomicFile
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import okhttp3.Call
import okhttp3.OkHttpClient
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

// Only unfinished response text is written. A change to the final turn invalidates its draft.
internal class ReplyDrafts(private val folder:File) {
    private val entries=mutableStateMapOf<String,String>()

    fun key(role:JSONObject,chat:JSONObject,settings:JSONObject):String? {
        val rows=chat.rows()
        val user=rows.optJSONObject(rows.length()-1) ?: return null
        if(user.str("role")!="user")return null
        return JSONArray(listOf(role.str("id"),chat.str("id"),rows.length(),user.optLong("time"),
            user.str("content"),settings.str("url"),settings.str("model"),CompletionApi.from(settings).name))
            .toString().encodeUtf8().sha256().hex()
    }

    operator fun get(key:String?)=key?.let { entries[it] }.orEmpty()

    fun restore(library:JSONObject) {
        folder.listFiles()?.map { it.name.removeSuffix(".bak").removeSuffix(".new") }?.distinct()
            ?.filter { it.matches(Regex("[0-9a-f]{64}")) }?.forEach { id->
                try { entries[id]=AtomicFile(File(folder,id)).readFully().decodeToString() }
                catch(_:IOException) { AtomicFile(File(folder,id)).delete() }
            }
        prune(library)
    }

    fun prune(library:JSONObject) {
        if(entries.isEmpty())return
        val obsolete=entries.keys.toMutableSet()
        val settings=library.getJSONObject("settings")
        for(role in library.list("roles"))for(chat in role.list("chats"))
            key(role,chat,settings)?.let { obsolete.remove(it) }
        for(id in obsolete)save(id,"")
    }

    fun save(id:String,text:String) {
        val file=AtomicFile(File(folder,id))
        if(text.isBlank()) {
            entries.remove(id)
            file.delete()
            return
        }
        if(entries[id]==text)return
        entries[id]=text
        try {
            folder.mkdirs()
            val out=file.startWrite()
            try {
                out.write(text.encodeToByteArray())
                file.finishWrite(out)
            } catch(e:IOException) { file.failWrite(out);throw e }
        } catch(_:IOException) { /* Continue in memory when local storage is unavailable. */ }
    }
}

internal fun joinContinuation(prefix:String,tail:String):String {
    if(prefix.isEmpty() || tail.startsWith(prefix))return tail
    if(tail.length>=8 && prefix.endsWith(tail))return prefix
    for(size in minOf(2048,prefix.length,tail.length) downTo 8) {
        if(prefix.regionMatches(prefix.length-size,tail,0,size))return prefix+tail.drop(size)
    }
    return prefix+tail
}

private fun continuation(prompt:JSONArray,prefix:String):JSONArray {
    if(prefix.isEmpty())return prompt
    val result=JSONArray()
    for(index in 0 until prompt.length())result.put(prompt.get(index))
    val start=(prefix.length-2048).coerceAtLeast(0)
    val end=prefix.substring(if(prefix[start].isLowSurrogate())start+1 else start)
    return result.put(JSONObject().put("role","assistant").put("content",end))
        .put(JSONObject().put("role","user").put("content",
            "Continue the interrupted assistant reply exactly from the cut. Output only the missing text. Keep the same language and formatting. Do not repeat or summarize."))
}

// Called on IO. The outer conversation commits the answer and fires MESSAGE_RECEIVED only once.
internal suspend fun generateReply(config:JSONObject,key:String,prompt:JSONArray,transport:OkHttpClient,
    initial:String,stopped:()->Boolean,register:(Call)->Unit,update:(String)->Unit,save:(String)->Unit,
    wait:suspend(Long)->Unit,progress:(String)->Unit):List<Model.Reply> {
    var prefix=initial
    var attempts=0
    var extensions=0
    val reasoning=StringBuilder()
    if(prefix.isNotEmpty())update(prefix)
    var status=if(prefix.isNotEmpty())"正在继续生成…" else ""
    while(true) {
        if(stopped())throw CancellationException()
        val call=Model.request(config,key,continuation(prompt,prefix),transport)
        register(call)
        progress(status)
        if(stopped())throw CancellationException()
        var reason=""
        var current=prefix
        var lastWrite=0L
        val reply=try {
            Model.readAll(call,onFinish={reason=it},strictStream=true) { part->
                current=joinContinuation(prefix,part)
                update(current)
                val now=System.nanoTime()
                if(current.isNotBlank() && (lastWrite==0L || now-lastWrite>750_000_000L)) {
                    save(current)
                    lastWrite=now
                }
            }.first()
        } catch(e:Exception) {
            if(reason=="content_filter") { save("");error("模型未允许输出此回复") }
            if(current.isNotBlank())save(current)
            // OkHttp also cancels a call that reaches its deadline. Only an explicit stop
            // should suppress recovery for a timeout.
            if(stopped())throw CancellationException()
            val ms=reconnectDelay(e,++attempts) ?: throw e
            prefix=current.takeIf { it.isNotBlank() } ?: prefix
            progress("连接中断，${(ms+999)/1000} 秒后重连 · $attempts/$MAX_RECONNECTS")
            wait(ms)
            status=if(prefix.isEmpty())"正在重新请求…" else "已重新请求，正在续写…"
            continue
        }
        if(stopped())throw CancellationException()
        if(reason=="content_filter") { save("");error("模型未允许输出此回复") }
        val joined=joinContinuation(prefix,reply.content)
        check(joined!=prefix) { "模型重复了上次回复，已暂停续写" }
        reasoning.append(reply.reasoning)
        if(reason !in setOf("length","max_tokens"))return listOf(Model.Reply(joined,reasoning.toString()))
        prefix=joined
        save(prefix)
        check(++extensions<=2) { "已自动续写两次，可手动继续生成" }
        status="达到长度上限，正在续写 · $extensions/2"
    }
}
