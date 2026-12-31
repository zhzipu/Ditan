package dev.tavern.nativechat

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.compose.runtime.*
import androidx.core.database.sqlite.transaction
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

internal class CardTranslationDraft {
    val translations=linkedMapOf<TranslationBlock,String>()
    val fragments=linkedMapOf<TranslationBlock,MutableMap<Int,String>>()
    val memory=mutableMapOf<TranslationBlock,Pair<String,String>>()
    var counts by mutableStateOf<Map<CardPart,SegmentCount>>(emptyMap())
    val units=mutableMapOf<TranslationBlock,SegmentUnit>()
    val names=linkedMapOf<String,String>()
    // Model-suggested terms may be ordinary words or overlap a longer name.
    // Only the actual character's name is a hard constraint.
    var characterKey=""
    // A partially applied card can have a translated title while unfinished
    // fields still refer to the original name. Only accept an unambiguous pair.
    fun useOriginalName() {
        names.entries.singleOrNull { it.value==characterKey && it.key!=characterKey && it.key.isNotBlank() }
            ?.let { characterKey=it.key }
    }
    val requiredNames:Map<String,String> get() {
        val term=names[characterKey] ?: return emptyMap()
        return mapOf(characterKey to term)
    }
    val prefixes=linkedMapOf<TranslationBlock,PassagePrefix>()
    val failed=linkedMapOf<String,String>()
    var title:String?=null
    var retries=0
    var save:(Boolean)->Unit={}
    var checkpoint:(TranslationBlock)->Unit={save(false)}
    var report:(String)->Unit={}
    var wait:suspend (Long)->Unit={kotlinx.coroutines.delay(it)}
}

internal fun TranslationBlock.json()=JSONObject().put("label",label).put("source",source)
    .put("html",insideHtmlFence).put("part",partOfLongSection)
internal fun JSONObject.block()=TranslationBlock(getString("label"),getString("source"),optBoolean("html"),optBoolean("part"))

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

    @Synchronized fun save(task:CardTranslationTask,liveOnly:Boolean=false,segment:TranslationBlock?=null) {
        if(task.removed)return
        val d=task.draft
        val opts=task.options
        writableDatabase.transaction {
            if(!task.stored) {
                delete("jobs","id=? AND slot=?",arrayOf(task.id,"result"))
                put(task.id,"input",JSONObject().put("original",task.original).put("saved",task.saved)
                    .put("selection",JSONArray(task.selection.map { it.name }))
                    .put("requested",JSONArray(task.requested.map { it.name }))
                    .put("model",opts.model).put("source",opts.source).put("target",opts.target).put("engine",opts.engine.name))
            }
            // While streaming a large book, write only the affected block. The
            // next full snapshot atomically folds these rows into the draft.
            if(segment!=null && task.stored) {
                put(task.id,"agent/"+segment.label,segment.json().put("value",d.translations[segment])
                    .put("fragments",d.fragmentJson(setOf(segment))))
            } else if(!liveOnly || !task.stored) {
                delete("jobs","id=? AND slot LIKE 'agent/%'",arrayOf(task.id))
                val blocks=JSONArray()
                d.translations.forEach { (block,value)->blocks.put(block.json().put("value",value)) }
                put(task.id,"draft",JSONObject().put("blocks",blocks).put("title",d.title)
                    .put("fragments",d.fragmentJson())
                    .put("names",JSONObject(d.names.toMap())).put("failed",JSONObject(d.failed.toMap())))
                task.result?.let { put(task.id,"result",it) }
            }
            val prefixes=JSONArray()
            d.prefixes.forEach { (block,p)->prefixes.put(block.json().put("offset",p.offset).put("value",p.text)) }
            put(task.id,"status",JSONObject().put("prefixes",prefixes).put("progress",task.progress)
                .put("names",JSONObject(d.names.toMap()))
                .put("counts",d.progressJson().getJSONObject("parts"))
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
                val options=TranslationOptions(false,input.str("model"),input.str("source"),input.str("target"),
                    TranslationEngine.read(input.str("engine")))
                val original=input.getJSONObject("original")
                val available=availableCardParts(original)
                // Older jobs always translated the whole card.
                fun parts(key:String,defaults:Set<CardPart>):Set<CardPart> {
                    val items=input.optJSONArray(key) ?: return defaults
                    val keys=(0 until items.length()).map { items.getString(it) }.toSet()
                    return defaults.filterTo(linkedSetOf()) { it.name in keys }
                }
                val selected=parts("selection",available)
                if(selected.isEmpty())return@mapNotNull null
                val task=CardTranslationTask(id,original,input.getString("saved"),options,selected,parts("requested",selected))
                task.original.name()
                task.stored=true
                task.paused=true
                task.progress=status.str("progress")
                task.error=status.str("error")
                task.result=read(id,"result")
                val d=task.draft
                status.optJSONObject("counts")?.let { counts->
                    d.counts=buildMap {
                        for(part in selected)counts.optJSONObject(part.name)?.let {
                            put(part,SegmentCount(it.optInt("done"),it.optInt("total")))
                        }
                    }
                }
                d.retries=status.optInt("retries")
                d.title=draft.str("title").ifBlank { null }
                draft.list("blocks").forEach { d.translations[it.block()]=it.getString("value") }
                status.list("prefixes").forEach {
                    val block=it.block()
                    val offset=it.getInt("offset")
                    if(offset in 1 until block.source.length && block !in d.translations)
                        d.prefixes[block]=PassagePrefix(offset,it.getString("value"))
                }
                (status.optJSONObject("names") ?: draft.getJSONObject("names")).let { obj->
                    obj.keys().forEach { d.names[it]=obj.str(it) }
                }
                d.characterKey=original.name().plainCardName()
                d.restoreFragments(draft)
                draft.getJSONObject("failed").let { obj->obj.keys().forEach { d.failed[it]=obj.str(it) } }
                val updates=readableDatabase.rawQuery(
                    "SELECT DISTINCT slot FROM jobs WHERE id=? AND slot LIKE 'agent/%'",arrayOf(id)).use { rows->
                    buildList { while(rows.moveToNext())add(rows.getString(0)) }
                }
                for(slot in updates) {
                    val entry=read(id,slot) ?: continue
                    val block=entry.block()
                    d.fragments.remove(block)
                    if(entry.has("value")) {
                        d.translations[block]=entry.getString("value")
                        d.failed.remove(block.label)
                    } else d.restoreFragments(entry)
                }
                if(CardPart.NAME in selected) {
                    d.checkName(options.target,original.name())
                    task.result=task.result?.takeIf { validCharacterName(options.target,original.name(),it.name()) }
                }
                if(task.result==null)task.recover()
                task
            } catch(_:org.json.JSONException) { null }
        }
    }
}
