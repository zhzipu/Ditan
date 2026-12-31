package dev.tavern.nativechat

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CardFillAgentTest {
    private val options=TranslationOptions(model="example",target="zh")

    @Test fun agentRejectsForeignNamesAndCanRepairWithPhoneticChinese() {
        val draft=CardTranslationDraft()
        val block=TranslationBlock("角色名称","**Lina**")
        val fields=mapOf("f0" to AgentField(block,block.agentRanges()))
        val client=CardDraftClient(CardDraftMcp(fields,draft,target="zh-Hans"))
        client.connect()
        assertTrue("transliterate" in CardTranslationSkill.agent(options))
        assertFalse(client.submit(call("f0","Lina")))
        assertTrue(draft.translations.isEmpty())
        assertTrue(client.submit(call("f0","莉娜").also { it.getJSONObject("function").put("name","repair_translation") }))
        assertEquals("**莉娜**",draft.translations[block])
    }

    @Test fun secondaryGlossaryTermsCanBeReviewedWithoutInvalidatingAnEntireCard()=runBlocking {
        val role=Cards.parse("""{"name":"Miyabi","description":"Miyabi explores Hollow Zero with {{user}}."}""".encodeToByteArray(),"u")
        val task=CardTranslationTask("id",role,role.toString(),options)
        task.draft.names.putAll(mapOf("Hollow" to "空洞","Hollow Zero" to "零号空洞"))
        var calls=0
        val translator=mock {
            calls++
            reply(JSONObject().put("tool_calls",JSONArray().put(call(it.firstField(),"星见雅一起探索零区"))))
        }
        task.result=translator.card(role,"星见雅",task.draft){}
        assertEquals(1,calls)
        assertTrue(task.reviewTerms().getValue("角色设定").contains("Hollow"))
        assertTrue(task.result!!.profile().str("description").contains("{{user}}"))
        assertNotNull(TranslationBlock("角色设定","Miyabi explores").problem("小明探索",task.draft.requiredNames))
    }

    @Test fun timedOutToolsSwitchToStreamingAndKeepValidatedSegments()=runBlocking {
        val text="Hello {{user}}.\r\n".repeat(100)
        val role=Cards.parse(JSONObject().put("name","Lina").put("description",text).toString().encodeToByteArray(),"visitor")
        val pieces=TranslationBlock("角色设定",text).agentPieces()
        assertTrue(pieces.size>1)
        assertTrue(pieces.all { it.source.length<=600 })
        var tools=0
        val sent=mutableListOf<String>()
        val translator=ChubTranslator(options,streaming={_,input,_->
            val source=input.substringAfter("---SOURCE---\n")
            sent.add(source)
            source.replace("Hello","你好")
        },agent=CardFillAgent(options){_,_,_->
            tools++
            throw java.net.SocketTimeoutException()
        }){_,_->error("unexpected call")}
        val draft=CardTranslationDraft()
        draft.wait={error("do not repeat the timed out tool call")}
        draft.translations[pieces.first()]=pieces.first().source.replace("Hello","你好")
        val result=translator.card(role,"莉娜",draft){}
        assertEquals(1,tools)
        assertEquals(pieces.drop(1).map { it.source },sent)
        assertEquals(text.replace("Hello","你好"),result.profile().str("description"))
        assertEquals(1,draft.translations.size)
    }

    @Test fun completedSubsectionsRecoverAfterAnUnrelatedInterruption() {
        val text="Before {{user}} and after.\n".repeat(70)
        val role=Cards.parse(JSONObject().put("name","Lina").put("description",text).put("scenario","A park").toString().encodeToByteArray(),"visitor")
        val task=CardTranslationTask("id",role,role.toString(),options,setOf(CardPart.DESCRIPTION,CardPart.SCENARIO))
        val pieces=TranslationBlock("角色设定",text).agentPieces()
        pieces.forEach { task.draft.translations[it]=it.source.replace("Before","之前") }
        task.recover()
        assertEquals(setOf(CardPart.SCENARIO),task.remaining)
        assertEquals(text.replace("Before","之前"),task.ready!!.profile().str("description"))
    }
    private fun JSONObject.firstField()=JSONObject(list("messages").last().str("content")).list("pending").first().str("field")
    private fun call(id:String,vararg texts:String):JSONObject {
        val args=JSONObject().put("field",id).put("texts",JSONArray(texts.toList()))
        return JSONObject().put("type","function").put("function",JSONObject()
            .put("name","submit_translation").put("arguments",args.toString()))
    }
    private fun mock(response:(JSONObject)->Pair<Int,JSONObject>):ChubTranslator {
        val http=OkHttpClient.Builder().addInterceptor { chain->
            val buffer=okio.Buffer()
            chain.request().body!!.writeTo(buffer)
            val (status,body)=response(JSONObject(buffer.readUtf8()))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("mock")
                .body(body.toString().toResponseBody("application/json".toMediaType())).build()
        }.build()
        return ChubTranslator.create(options,JSONObject().put("url","https://example.invalid/v1"),http,true)
    }
    private fun reply(message:JSONObject)=200 to JSONObject().put("choices",JSONArray().put(JSONObject()
        .put("message",message).put("finish_reason",if(message.has("tool_calls"))"tool_calls" else "stop")))

    @Test fun agentOnlyReceivesEditableTextAndRetriesOnlyRejectedFields()=runBlocking {
        val text="  1. **Lina** {{user}}!\r\n<b id=\"X\">Hello</b><script>hidden()</script>"
        val profile=JSONObject().put("name","Lina").put("description",text).put("scenario","A city")
            .put("personality","private")
        val role=Cards.parse(profile.toString().encodeToByteArray(),"visitor")
        var count=0
        val translator=mock { body->
            assertTrue(body.getBoolean("stream"))
            assertEquals("required",body.str("tool_choice"))
            assertTrue("submit_translation" in body.list("tools").map { it.getJSONObject("function").str("name") })
            val user=body.list("messages").last().str("content")
            assertFalse(listOf("hidden","{{user}}","private","<b","visitor").any { it in user })
            val pending=JSONObject(user).list("pending")
            val calls=when(++count) {
                1->{
                    assertEquals("角色名称",pending.single().str("section"))
                    JSONArray().put(call(body.firstField(),"莉娜"))
                }
                2->{
                    assertEquals(listOf("Lina","Hello"),pending.first().getJSONArray("texts").let { listOf(it.getString(0),it.getString(1)) })
                    assertEquals("莉娜",JSONObject(user).getJSONObject("glossary").str("Lina"))
                    JSONArray().put(call(body.firstField(),"莉娜","你好")).put(call(pending.last().str("field"),"{{char}}"))
                }
                else->{
                    assertEquals("场景",pending.single().str("section"))
                    assertTrue(pending.single().str("correction").isNotBlank())
                    assertFalse(user.contains("Hello"))
                    JSONArray().put(call(body.firstField(),"一座城市"))
                }
            }
            reply(JSONObject().put("tool_calls",calls))
        }
        val result=translator.card(role,selection=setOf(CardPart.NAME,CardPart.DESCRIPTION,CardPart.SCENARIO)){}
        assertEquals(3,count)
        assertEquals(text.replace("Lina","莉娜").replace("Hello","你好"),result.profile().str("description"))
        assertEquals("一座城市",result.profile().str("scenario"))
        assertEquals("private",result.profile().str("personality"))
        assertEquals(text,role.profile().str("description"))
    }

    @Test fun toolCannotWriteUnknownDuplicateOrMalformedFields() {
        val draft=CardTranslationDraft()
        val block=TranslationBlock("开场白","Hello {{user}}")
        val server=CardDraftMcp(listOf(block),draft)
        val list=JSONObject().put("jsonrpc","2.0").put("id",1).put("method","tools/list")
        assertTrue(server.receive(list)!!.has("error"))
        val client=CardDraftClient(server)
        client.connect()
        assertFalse(client.submit(call("profile.name","陌生人")))
        assertFalse(client.submit(call("f0","<script>foo</script>")))
        assertFalse(client.submit(call("f0","一","二")))
        assertFalse(client.submit(call("f0","错误").also { it.getJSONObject("function").put("name","delete_role") }))
        assertFalse(client.submit(call("f0","错误").also { it.getJSONObject("function").put("arguments","{\"incomplete") }))
        assertTrue(draft.translations.isEmpty())
        assertTrue(client.submit(call("f0","你好")))
        assertFalse(client.submit(call("f0","覆盖")))
        assertEquals("你好 {{user}}",draft.translations[block])
    }

    @Test fun unsupportedToolsFallBackOnceAndQuotaErrorsStop()=runBlocking {
        val role=Cards.parse("""{"name":"Lina","first_mes":"Hello"}""".encodeToByteArray(),"u")
        var toolCalls=0
        var regular=0
        val translator=mock { body->
            if(body.has("tools")) {
                toolCalls++
                400 to JSONObject()
            } else {
                regular++
                val answer=if(regular==1)"莉娜" else "你好"
                reply(JSONObject().put("content","""{"texts":{"0":"$answer"}}"""))
            }
        }
        assertEquals("你好",translator.card(role){}.profile().str("first_mes"))
        assertEquals(1,toolCalls)
        assertEquals(2,regular)
        var quota=0
        val stopped=mock { quota++;402 to JSONObject() }
        assertTrue(runCatching { stopped.card(role){} }.exceptionOrNull() is Model.ResponseError)
        assertEquals(1,quota)
    }

    @Test fun interruptionRetainsSuccessfulDraftAndMalformedCallsFallBackOnlyForMissingItems()=runBlocking {
        val role=Cards.parse("""{"name":"Lina","first_mes":"Hello","scenario":"A park"}""".encodeToByteArray(),"u")
        val draft=CardTranslationDraft()
        var calls=0
        val translator=mock {
            if(++calls==1)reply(JSONObject().put("tool_calls",JSONArray().put(call(it.firstField(),"你好"))))
            else 402 to JSONObject()
        }
        assertTrue(runCatching { translator.card(role,"莉娜",draft){} }.exceptionOrNull() is Model.ResponseError)
        assertEquals("你好",draft.translations.values.single())
        val retry=mock { body->
            assertFalse(body.toString().contains("Hello"))
            if(body.has("tools"))reply(JSONObject().put("tool_calls",JSONArray().put(call(body.firstField(),"bad","length"))))
            else reply(JSONObject().put("content","""{"texts":{"0":"公园"}}"""))
        }
        val card=retry.card(role,draft=draft){}
        assertEquals("你好",card.profile().str("first_mes"))
        assertEquals("公园",card.profile().str("scenario"))
    }
}
