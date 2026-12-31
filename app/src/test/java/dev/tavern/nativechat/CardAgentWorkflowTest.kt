package dev.tavern.nativechat

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CardAgentWorkflowTest {
    private val options=TranslationOptions(model="mock",target="zh-Hans")
    private fun role(text:String)=Cards.parseRole(JSONObject().put("name","Lina").put("description",text)
        .toString().encodeToByteArray()).put("chubPath","test/role")
    private fun call(name:String,args:JSONObject)=JSONObject().put("type","function")
        .put("function",JSONObject().put("name",name).put("arguments",args.toString()))
    private fun fill(id:String,vararg values:String,repair:Boolean=false)=
        call(if(repair)"repair_translation" else "submit_translation",
            JSONObject().put("field",id).put("texts",JSONArray(values.toList())))
    private fun input(messages:JSONArray)=JSONObject(messages.getJSONObject(1).str("content"))
    private fun stream(index:Int,raw:String,initial:Boolean):String {
        val fn=JSONObject().put("arguments",raw)
        if(initial)fn.put("name","submit_translation")
        val part=JSONObject().put("index",index).put("function",fn)
        val delta=JSONObject().put("tool_calls",JSONArray().put(part))
        return "data: "+JSONObject().put("choices",JSONArray().put(JSONObject().put("delta",delta)))+"\n\n"
    }
    private fun body(data:String)=data.toResponseBody("text/event-stream".toMediaType())
    private fun translate(agent:CardFillAgent)=ChubTranslator(options,agent=agent){_,_->error("Unexpected fallback")}

    @Test fun interleavedToolCallsSurviveAResponseCutMidArgument()=runBlocking {
        val card=role("First").also { it.profile().put("scenario","Second") }
        val draft=CardTranslationDraft()
        var requests=0
        val agent=CardFillAgent(options) { messages,_,emit->
            val items=input(messages).list("pending")
            if(++requests==1) {
                assertEquals(2,items.size)
                val args=fill(items.first().str("field"),"第一").getJSONObject("function").str("arguments")
                val data=stream(0,args.take(6),true)+stream(1,"{\"field\":\"",true)+stream(0,args.drop(6),false)
                CardToolStream(emit).read(body(data)) // no [DONE]
            } else {
                assertFalse("First" in messages.toString())
                assertEquals("第一",draft.translations.values.single())
                val args=fill(items.single().str("field"),"第二").getJSONObject("function").str("arguments")
                CardToolStream(emit).read(body(stream(0,args,true)+"data: [DONE]\n\n"))
            }
        }
        val result=translate(agent).card(card,"莉娜",draft){}
        assertEquals(2,requests)
        assertEquals("第一",result.profile().str("description"))
        assertEquals("第二",result.profile().str("scenario"))
        assertEquals(0,draft.progressJson().getInt("remaining"))
    }

    @Test fun repairOnlyInvalidSentenceAndKeepTheOtherTwo()=runBlocking {
        val card=role("Hello. Be still. Look!\r\n{{user}}")
        val draft=CardTranslationDraft()
        var requests=0
        val agent=CardFillAgent(options) { messages,_,emit->
            val field=input(messages).list("pending").single()
            if(++requests==1) {
                assertEquals(3,field.getJSONArray("texts").length())
                emit(fill(field.str("field"),"你好。","<script>bad()</script>","快看！"))
                assertEquals(2,draft.fragments.values.single().size)
            } else {
                assertEquals("Be still.",field.getJSONArray("texts").getString(0))
                assertEquals(1,field.getJSONArray("texts").length())
                assertTrue(field.has("correction"))
                emit(fill(field.str("field"),"别动。",repair=true))
            }
        }
        val result=translate(agent).card(card,"莉娜",draft){}
        assertEquals("你好。 别动。 快看！\r\n{{user}}",result.profile().str("description"))
        assertTrue(draft.fragments.isEmpty())
        assertEquals(2,requests)
    }

    @Test fun qualityReviewIsTargetedAndBounded()=runBlocking {
        assertNull(translationConcern("Room 207","房间号是207。","zh"))
        assertNotNull(translationConcern("Room 207","房间号是2070。","zh"))
        val card=role("Her room number is 207. Hello.")
        var requests=0
        val agent=CardFillAgent(options) { messages,_,emit->
            val field=input(messages).list("pending").single()
            if(++requests==1)emit(fill(field.str("field"),"她的房间号是270。","你好。"))
            else {
                assertTrue("270" in field.str("correction"))
                assertFalse("Hello" in field.toString())
                emit(fill(field.str("field"),"她的房间号是207。",repair=true))
            }
        }
        val result=translate(agent).card(card,"莉娜"){}
        assertEquals("她的房间号是207。 你好。",result.profile().str("description"))
        assertEquals(2,requests)
    }

    @Test fun failedBatchShrinksAndIsolatesOnlyBadContent()=runBlocking {
        val card=role("A. B. C. D.")
        val attempts=mutableListOf<Int>()
        val agent=CardFillAgent(options) { messages,_,emit->
            val pending=input(messages).list("pending")
            attempts.add(pending.first().getJSONArray("texts").length())
            for(field in pending) {
                val id=field.str("field")
                val items=field.getJSONArray("texts")
                if(attempts.size==1)emit(fill(id,"无法对齐"))
                else emit(fill(id,*(0 until items.length()).map { "译"+items.getString(it) }.toTypedArray()))
            }
        }
        val result=translate(agent).card(card,"莉娜"){}
        assertEquals(listOf(4,2),attempts)
        assertEquals("译A. 译B. 译C. 译D.",result.profile().str("description"))
    }

    @Test fun prematureFinishCannotSkipWorkOrWriteToTheCard() {
        val draft=CardTranslationDraft()
        val block=TranslationBlock("场景","Harbor")
        val client=CardDraftClient(CardDraftMcp(listOf(block),draft))
        client.connect()
        assertFalse(client.submit(call("finish_task",JSONObject())))
        assertTrue(draft.translations.isEmpty())
        assertTrue(client.submit(fill("f0","港口")))
        assertTrue(client.submit(call("add_glossary",JSONObject().put("names",JSONObject()
            .put("Harbor","港口").put("unknown","秘密")))))
        assertEquals(mapOf("Harbor" to "港口"),draft.names)
        assertTrue(client.submit(call("finish_task",JSONObject())))
    }

    @Test fun queryingContextCannotExposeUnselectedOrExecutableMaterial()=runBlocking {
        val card=role("<script>PRIVATE</script>Hello {{user}}").also { it.profile().put("scenario","HIDDEN") }
        var requests=0
        val agent=CardFillAgent(options) { messages,tools,emit->
            val data=input(messages)
            assertFalse(listOf("PRIVATE","HIDDEN","{{user}}").any { it in data.toString() })
            val id=data.list("pending").single().str("field")
            assertEquals(10,tools.length())
            if(++requests==1)emit(call("get_context",JSONObject().put("field",id)))
            else {
                assertTrue("Hello" in data.list("tool_results").single().str("result"))
                emit(fill(id,"你好"))
            }
        }
        val result=translate(agent).card(card,selection=setOf(CardPart.DESCRIPTION)){}
        assertEquals("<script>PRIVATE</script>你好 {{user}}",result.profile().str("description"))
        assertEquals(2,requests)
    }

    @Test fun stalledOrStaleCallsDoNotLoopOrOverwriteSuccessfulSegments()=runBlocking {
        val card=role("First. Next.")
        val counts=mutableListOf<Int>()
        var old=""
        val agent=CardFillAgent(options) { messages,_,emit->
            val items=input(messages).list("pending")
            counts.add(items.size)
            if(old.isBlank()) {
                old=items.first().str("field")
                emit(fill(old,"第一。","{{user}}"))
            } else emit(fill(old,"过期的译文"))
        }
        var ordinary=0
        val result=ChubTranslator(options,agent=agent){_,input->
            ordinary++
            assertFalse("First" in input)
            assertTrue("Next." in input)
            "下一条。"
        }.card(card,"莉娜"){}
        assertEquals("第一。 下一条。",result.profile().str("description"))
        assertTrue(counts.size in 2..4)
        assertEquals(1,ordinary)
    }

    @Test fun memoryRequiresSameIdentityScopeSourceAndUnmodifiedApproval()=runBlocking {
        val original=role("Hello")
        val task=CardTranslationTask("id",translationSource(original),"",options)
        task.result=translate(CardFillAgent(options) { messages,_,emit->
            emit(fill(input(messages).list("pending").first().str("field"),"你好"))
        }).card(original,"莉娜",task.draft){}
        task.recordOn(original)
        original.put("profile",task.applyProfile(original.profile()))
        val next=role("Hello").also { it.profile().put("scenario","New") }
        fun recall(card:JSONObject,opts:TranslationOptions=options)=CardTranslationTask("next",translationSource(card),"",opts)
            .apply { readApproved(card,listOf(original)) }
        val cached=recall(next)
        assertEquals("莉娜",cached.draft.title)
        assertEquals(1,cached.draft.memory.size)
        var requests=0
        val result=translate(CardFillAgent(options) { messages,_,emit->
            requests++
            val field=input(messages).list("pending").single()
            assertFalse("Hello" in messages.toString())
            emit(fill(field.str("field"),"新增"))
        }).card(next,draft=cached.draft){}
        assertEquals(1,requests)
        assertEquals("你好",result.profile().str("description"))
        assertTrue(recall(role("Changed")).draft.memory.isEmpty())
        assertTrue(recall(role("Hello").put("chubPath","other")).draft.memory.isEmpty())
        assertTrue(recall(next,options.copy(target="fr")).draft.memory.isEmpty())
        original.profile().put("description","手动修改")
        assertTrue(recall(next).draft.memory.isEmpty())
    }

    @Test fun aLargeBookUpdateOnlyRequestsOneChangedEntry()=runBlocking {
        val card=role("Unselected")
        val rows=(0..408).map { i->JSONObject().put("key","keyword-$i").put("content","Place $i {{user}} <b>small town</b>.") }
        card.put("world",JSONArray(rows))
        val second=card.copyJson()
        val selection=setOf(CardPart.WORLD)
        var turns=0
        fun translator()=translate(CardFillAgent(options){ messages,_,emit->
            assertTrue(++turns<=120)
            assertFalse("Unselected" in messages.toString() || "keyword-" in messages.toString())
            for(field in input(messages).list("pending")) {
                val texts=field.getJSONArray("texts")
                emit(fill(field.str("field"),*(0 until texts.length()).map { "译"+texts.getString(it) }.toTypedArray()))
            }
        })
        val task=CardTranslationTask("v1",translationSource(card),"",options,selection)
        task.result=translator().card(card,draft=task.draft,selection=selection){}
        task.recordOn(card)
        assertEquals(409,card.list("world").size)
        second.list("world")[8].put("content","New town")
        turns=0
        val next=CardTranslationTask("v2",translationSource(second),"",options,selection)
        next.readApproved(second,listOf(card))
        assertEquals(408,next.draft.memory.size)
        val translated=translator().card(second,draft=next.draft,selection=selection){}
        assertEquals(1,turns)
        assertEquals("keyword-8",translated.list("world")[8].str("key"))
        assertEquals("译New town",translated.list("world")[8].str("content"))
    }
}
