package dev.tavern.nativechat

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

internal class CardTranslationDraft {
    val translations=linkedMapOf<TranslationBlock,String>()
    val names=linkedMapOf<String,String>()
    val prefixes=linkedMapOf<TranslationBlock,PassagePrefix>()
    val failed=linkedMapOf<String,String>()
    var title:String?=null
    var retries=0
    var save:(Boolean)->Unit={}
    var report:(String)->Unit={}
    var wait:suspend (Long)->Unit={kotlinx.coroutines.delay(it)}
}

private fun TranslationBlock.json()=JSONObject().put("label",label).put("source",source)
    .put("html",insideHtmlFence).put("part",partOfLongSection)
private fun JSONObject.block()=TranslationBlock(getString("label"),getString("source"),optBoolean("html"),optBoolean("part"))

// Keep only role text and validated translations in the app-private database. Requests,
// authentication headers, reasoning and conversation history never enter a checkpoint.
internal class TranslationStore(app:Context):SQLiteOpenHelper(app.applicationContext,"card_translation.db",null,1) {
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE jobs(id TEXT, slot TEXT, seq INTEGER, data BLOB NOT NULL, PRIMARY KEY(id,slot,seq))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=Unit

    // Chunk large embedded books so a single row never has to fit a whole card in CursorWindow.
    private fun SQLiteDatabase.put(id:String,slot:String,value:JSONObject) {
        delete("jobs","id=? AND slot=?",arrayOf(id,slot))
        val bytes=value.toString().encodeToByteArray()
        val size=128*1024
        for(start in bytes.indices step size)execSQL("INSERT INTO jobs VALUES(?,?,?,?)",
            arrayOf(id,slot,start/size,bytes.copyOfRange(start,minOf(bytes.size,start+size))))
    }

    private fun read(id:String,slot:String):JSONObject? {
        val buf=ByteArrayOutputStream()
        readableDatabase.rawQuery("SELECT data FROM jobs WHERE id=? AND slot=? ORDER BY seq",arrayOf(id,slot)).use { rows->
            while(rows.moveToNext())buf.write(rows.getBlob(0))
        }
        return if(buf.size()==0)null else JSONObject(buf.toByteArray().decodeToString())
    }

    @Synchronized fun delete(id:String) {
        writableDatabase.delete("jobs","id=?",arrayOf(id))
    }

    @Synchronized fun save(task:CardTranslationTask,liveOnly:Boolean=false) {
        if(task.removed)return
        val d=task.draft
        val opts=task.options
        writableDatabase.transaction {
            if(!task.stored) {
                put(task.id,"input",JSONObject().put("original",task.original).put("saved",task.saved)
                    .put("model",opts.model).put("source",opts.source).put("target",opts.target))
            }
            if(!liveOnly) {
                val blocks=JSONArray()
                d.translations.forEach { (block,value)->blocks.put(block.json().put("value",value)) }
                put(task.id,"draft",JSONObject().put("blocks",blocks).put("title",d.title)
                    .put("names",JSONObject(d.names.toMap())).put("failed",JSONObject(d.failed.toMap())))
                task.result?.let { put(task.id,"result",it) }
            }
            val prefixes=JSONArray()
            d.prefixes.forEach { (block,p)->prefixes.put(block.json().put("offset",p.offset).put("value",p.text)) }
            put(task.id,"status",JSONObject().put("prefixes",prefixes).put("progress",task.progress)
                .put("error",task.error).put("retries",d.retries))
        }
        task.stored=true
    }

    @Synchronized fun load(validIds:Set<String>):List<CardTranslationTask> {
        val ids=readableDatabase.rawQuery("SELECT DISTINCT id FROM jobs",null).use { rows->
            buildList { while(rows.moveToNext())add(rows.getString(0)) }
        }
        return ids.mapNotNull { id->
            if(id !in validIds) { delete(id);return@mapNotNull null }
            try {
                val input=read(id,"input") ?: return@mapNotNull null
                val draft=read(id,"draft") ?: return@mapNotNull null
                val status=read(id,"status") ?: return@mapNotNull null
                val options=TranslationOptions(false,input.str("model"),input.str("source"),input.str("target"))
                val task=CardTranslationTask(id,input.getJSONObject("original"),input.getString("saved"),options)
                task.original.name()
                task.stored=true
                task.paused=true
                task.progress=status.str("progress")
                task.error=status.str("error")
                task.result=read(id,"result")
                val d=task.draft
                d.retries=status.optInt("retries")
                d.title=draft.str("title").ifBlank { null }
                draft.list("blocks").forEach { d.translations[it.block()]=it.getString("value") }
                status.list("prefixes").forEach {
                    val block=it.block()
                    val offset=it.getInt("offset")
                    if(offset in 1 until block.source.length && block !in d.translations)
                        d.prefixes[block]=PassagePrefix(offset,it.getString("value"))
                }
                draft.getJSONObject("names").let { obj->obj.keys().forEach { d.names[it]=obj.str(it) } }
                draft.getJSONObject("failed").let { obj->obj.keys().forEach { d.failed[it]=obj.str(it) } }
                task
            } catch(_:org.json.JSONException) { null }
        }
    }
}
