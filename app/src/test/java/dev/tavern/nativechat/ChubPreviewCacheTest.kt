package dev.tavern.nativechat

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class ChubPreviewCacheTest {
    private val options=TranslationOptions(true,"modelA","en","zh-Hans")
    private val source=ChubEntry("author/demo","Alice","Hello",likes="10")
    private fun openCache()=ChubPreviewCache(RuntimeEnvironment.getApplication())

    @Test fun reuseAcrossSessionsAndTranslateOnlyChangedFields()=runBlocking {
        val calls=mutableListOf<List<String>>()
        val translator=ChubTranslator(options){_,request->
            val parts=JSONObject(request).getJSONObject("texts")
            val strings=(0 until parts.length()).map { parts.getString(it.toString()) }
            calls.add(strings)
            val result=JSONObject()
            strings.forEachIndexed { i,value->result.put(i.toString(),"译$value") }
            JSONObject().put("texts",result).toString()
        }
        openCache().use { cache->
            translator.listing(listOf(source),cache){_,result->assertEquals("译Hello",result.description)}
        }
        openCache().use { cache->
            cache.refreshCount()
            assertEquals(1L,cache.count)
            val linked=checkNotNull(cache.byPath(options,source.path))
            assertEquals("Alice",linked.first.title)
            assertEquals("Hello",linked.first.description)
            assertEquals("译Alice",linked.second.title)
            assertEquals("译Hello",linked.second.description)
            assertNull(cache.byPath(options.copy(target="fr"),source.path))
            val updated=source.copy(likes="25",tags=listOf("Fantasy"),downloads="16")
            var preview:ChubEntry?=null
            translator.listing(listOf(updated),cache,{fail("cache miss")}){_,row->preview=row}
            assertEquals(updated.copy(title="译Alice",description="译Hello"),preview)
            val change=updated.copy(description="Welcome")
            translator.listing(listOf(change),cache){_,row->preview=row}
            assertEquals(change.copy(title="译Alice",description="译Welcome"),preview)
            translator.listing(listOf(change.copy(title="David")),cache){_,row->preview=row}
            assertEquals("译David",preview!!.title)
            assertEquals(listOf(listOf("Alice","Hello"),listOf("Welcome"),listOf("David")),calls)
            assertEquals(1L,cache.count)
            for(other in listOf(options.copy(target="fr"),options.copy(model="modelB"),options.copy(source=""))) {
                assertTrue(cache.lookup(other,listOf(source)).isEmpty())
            }
            assertTrue(cache.lookup(options,listOf(source.copy(path="author/demo2"))).isEmpty())
            cache.clearCache()
            assertNull(cache.byPath(options,source.path))
            assertEquals(0L,cache.count)
        }
        openCache().use { cache->
            assertTrue(cache.lookup(options,listOf(source)).isEmpty())
            translator.listing(listOf(source),cache){_,_->}
            assertEquals(4,calls.size)
        }
    }

    @Test fun failedAndInFlightRepliesCannotPoisonCache()=runBlocking {
        openCache().use { cache->
            val broken=ChubTranslator(options){_,_->"""{"texts":{}}"""}
            assertTrue(runCatching {broken.listing(listOf(source),cache){_,_->}}.isFailure)
            assertTrue(cache.lookup(options,listOf(source)).isEmpty())
            val slow=ChubTranslator(options){_,_->
                cache.clearCache()
                """{"texts":{"0":"爱丽丝","1":"你好"}}"""
            }
            slow.listing(listOf(source),cache){_,_->fail("stale result")}
            assertTrue(cache.lookup(options,listOf(source)).isEmpty())
        }
    }
}
