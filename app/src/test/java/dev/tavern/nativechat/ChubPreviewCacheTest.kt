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

    @Test fun oldForeignNameIsRetranslatedWithoutSendingTheCachedDescription()=runBlocking {
        openCache().use { cache->
            cache.store(options,mapOf(source to source.copy(description="你好")),cache.generation)
            assertNull(cache.byPath(options,source.path))
            val t=ChubTranslator(options){_,input->
                val texts=JSONObject(input).getJSONObject("texts")
                assertEquals(1,texts.length())
                assertEquals("Alice",texts.str("0"))
                """{"texts":{"0":"爱丽丝"}}"""
            }
            t.listing(listOf(source),cache){_,row->assertEquals("你好",row.description)}
            assertEquals("爱丽丝",cache.byPath(options,source.path)?.second?.title)
        }
    }

    @Test fun baiduModesHaveIndependentCachesAndKeepTheCompatibleModel()=runBlocking {
        val prefs=RuntimeEnvironment.getApplication().getSharedPreferences("translation_test",0)
        assertEquals(TranslationEngine.MODEL,TranslationOptions.load(prefs).engine)
        val llm=options.copy(engine=TranslationEngine.BAIDU_LLM)
        llm.save(prefs)
        assertEquals(llm,TranslationOptions.load(prefs))
        openCache().use { cache->
            cache.store(llm,mapOf(source to source.copy(title="爱丽丝")),cache.generation)
            assertNull(cache.byPath(options,source.path))
            assertNull(cache.byPath(llm.copy(engine=TranslationEngine.BAIDU_NMT),source.path))
            assertEquals("爱丽丝",cache.lookup(llm,listOf(source))[source.path]?.title)
        }
    }

    @Test fun reuseAcrossSessionsAndTranslateOnlyChangedFields()=runBlocking {
        val calls=mutableListOf<List<String>>()
        val translator=ChubTranslator(options){_,request->
            val parts=JSONObject(request).getJSONObject("texts")
            val strings=(0 until parts.length()).map { parts.getString(it.toString()) }
            calls.add(strings)
            val result=JSONObject()
            strings.forEachIndexed { i,value->result.put(i.toString(),when(value){
                "Alice"->"爱丽丝"
                "David"->"大卫"
                else->"译$value"
            }) }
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
            assertEquals("爱丽丝",linked.second.title)
            assertEquals("译Hello",linked.second.description)
            assertNull(cache.byPath(options.copy(target="fr"),source.path))
            val updated=source.copy(likes="25",tags=listOf("Fantasy"),downloads="16")
            var preview:ChubEntry?=null
            translator.listing(listOf(updated),cache,{fail("cache miss")}){_,row->preview=row}
            assertEquals(updated.copy(title="爱丽丝",description="译Hello"),preview)
            val change=updated.copy(description="Welcome")
            translator.listing(listOf(change),cache){_,row->preview=row}
            assertEquals(change.copy(title="爱丽丝",description="译Welcome"),preview)
            translator.listing(listOf(change.copy(title="David")),cache){_,row->preview=row}
            assertEquals("大卫",preview!!.title)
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
