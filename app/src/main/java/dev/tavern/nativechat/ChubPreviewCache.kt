package dev.tavern.nativechat

import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import androidx.compose.runtime.*
import androidx.core.database.sqlite.transaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

// One row per card and translation configuration. Never store the API key, card body or ranking data.
internal class ChubPreviewCache(context:Context):SQLiteOpenHelper(context.applicationContext,"chub_previews.db",null,1) {
    var generation by mutableIntStateOf(0)
        private set
    var count by mutableLongStateOf(-1L)
        private set
    var writeFailed by mutableStateOf(false)
        private set

    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE previews (
            path TEXT NOT NULL, source TEXT NOT NULL, target TEXT NOT NULL, model TEXT NOT NULL,
            title TEXT NOT NULL, description TEXT NOT NULL, translatedTitle TEXT NOT NULL, translatedDescription TEXT NOT NULL,
            PRIMARY KEY(path, source, target, model))""")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) {
        db.execSQL("DROP TABLE IF EXISTS previews")
        onCreate(db)
    }

    // Serialize reads, committed batches and clears, never a network request.
    private suspend fun <T> access(block:()->T):T=withContext(Dispatchers.IO) {
        synchronized(this@ChubPreviewCache) { block() }
    }

    suspend fun refreshCount()=access {
        count=DatabaseUtils.queryNumEntries(readableDatabase,"previews")
    }

    data class Hit(val title:String?,val description:String?)

    // A pasted link has no listing text. Restore both versions so "查看原文" still works.
    suspend fun byPath(options:TranslationOptions,path:String):Pair<ChubEntry,ChubEntry>? = access {
        readableDatabase.rawQuery("""SELECT title,description,translatedTitle,translatedDescription
            FROM previews WHERE path=? AND source=? AND target=? AND model=?""",
            arrayOf(path,options.source,options.target,options.cacheKey)).use { cursor->
            if(!cursor.moveToFirst())return@use null
            val original=ChubEntry(path,cursor.getString(0),cursor.getString(1))
            val title=cursor.getString(2)
            if(!validCharacterName(options.target,original.title,title))return@use null
            original to original.copy(title=title,description=cursor.getString(3))
        }
    }

    suspend fun lookup(options:TranslationOptions,rows:List<ChubEntry>):Map<String,Hit> = access {
        val originals=rows.associateBy { it.path }
        val found=mutableMapOf<String,Hit>()
        if(originals.isNotEmpty()) {
            val paths=originals.keys.joinToString(","){"?"}
            val args=arrayOf(options.source,options.target,options.cacheKey,*originals.keys.toTypedArray())
            readableDatabase.rawQuery("""SELECT path,title,description,translatedTitle,translatedDescription
                FROM previews WHERE source=? AND target=? AND model=? AND path IN ($paths)""",args).use { cursor->
                while(cursor.moveToNext()) {
                    val entry=originals.getValue(cursor.getString(0))
                    found[entry.path]=Hit(cursor.getString(3).takeIf {
                        cursor.getString(1)==entry.title && validCharacterName(options.target,entry.title,it)
                    },
                        cursor.getString(4).takeIf { cursor.getString(2)==entry.description })
                }
            }
        }
        found
    }

    suspend fun store(options:TranslationOptions,batch:Map<ChubEntry,ChubEntry>,expected:Int)=withContext(NonCancellable) {
        access {
            // A reply that was already in flight when the cache was cleared must not repopulate it.
            if(expected!=generation)return@access
            try {
                val db=writableDatabase
                db.transaction {
                    for((original,translated) in batch) {
                        execSQL("INSERT OR REPLACE INTO previews VALUES (?,?,?,?,?,?,?,?)",
                            arrayOf(original.path,options.source,options.target,options.cacheKey,original.title,
                                original.description,translated.title,translated.description))
                    }
                }
                if(count>=0)count=DatabaseUtils.queryNumEntries(db,"previews")
                writeFailed=false
            } catch(_:SQLiteException){writeFailed=true}
        }
    }

    suspend fun clearCache()=withContext(NonCancellable) {
        access {
            writableDatabase.delete("previews",null,null)
            generation++
            count=0
            writeFailed=false
        }
    }
}
