package dev.tavern.nativechat

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class BaiduTranslationTest {
    private val opts=TranslationOptions(engine=TranslationEngine.BAIDU_LLM).resolved(JSONObject(),Locale.CHINA)
    private val credentials=BaiduCredentials("123","encrypted") { "test-key" }
    private fun translator(send:suspend (List<String>,String)->List<String>)=
        ChubTranslator(opts,baidu=BaiduTranslation(send)){_,_->error("unexpected model request")}

    @Test fun namesAreRetriedInChineseWithoutSendingTheWholeCardAgain()=runBlocking {
        var count=0
        val t=translator { lines,rules->
            assertTrue("音译" in rules && "汉字" in rules)
            assertEquals(listOf("Lina"),lines)
            listOf(if(++count==1)"Lina" else "莉娜")
        }
        val role=Cards.parseRole("""{"name":"Lina","description":"private"}""".encodeToByteArray())
        assertEquals("莉娜",t.card(role,selection=setOf(CardPart.NAME)){}.name())
        assertEquals(2,count)
    }

    @Test fun signatureAndLanguageCodes() {
        assertEquals("d9b082b672ba0399b36cb3231af58d9b",credentials.signature("A&B\n你好","456"))
        assertEquals("zh",baiduLanguage(opts.target))
        assertEquals("cht",baiduLanguage("zh-TW"))
        assertEquals("cht",baiduLanguage("zh-Hant"))
        assertEquals("zh",baiduLanguage("zh-Hans-HK"))
        assertEquals("jp",baiduLanguage("ja-JP"))
        assertEquals("kor",baiduLanguage("ko"))
        assertNull(baiduLanguage("unknown"))
        assertNotEquals(opts.cacheKey,opts.copy(engine=TranslationEngine.BAIDU_NMT).cacheKey)
        assertNotEquals(opts.cacheKey,opts.copy(engine=TranslationEngine.MODEL).cacheKey)
        assertFalse(opts.toString().contains("test-key"))
    }

    @Test fun officialEndpointAndModesNeverUseChatAuthentication()=runBlocking {
        for(engine in listOf(TranslationEngine.BAIDU_LLM,TranslationEngine.BAIDU_NMT)) {
            val http=OkHttpClient.Builder().addInterceptor { chain->
                val req=chain.request()
                assertEquals("https://fanyi-api.baidu.com/ait/api/aiTextTranslate",req.url.toString())
                assertEquals("POST",req.method)
                assertNull(req.header("Authorization"))
                val raw=Buffer().also { req.body!!.writeTo(it) }.readUtf8()
                val data=JSONObject(raw)
                assertFalse(raw.contains("test-key") || raw.contains("encrypted"))
                assertEquals("auto",data.str("from"))
                assertEquals("zh",data.str("to"))
                assertEquals("123",data.str("appid"))
                assertEquals(engine.baiduModel,data.str("model_type"))
                assertEquals(engine==TranslationEngine.BAIDU_LLM,data.has("reference"))
                assertEquals("Lina\nHello",data.str("q"))
                assertTrue(data.get("salt") is Number)
                assertTrue(data.getLong("salt")>0)
                assertEquals(credentials.signature(data.str("q"),data.getLong("salt").toString()),data.str("sign"))
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("""{"trans_result":[{"src":"Lina","dst":"莉娜"},{"src":"Hello","dst":"你好"}]}""".toResponseBody()).build()
            }.build()
            val t=ChubTranslator.create(opts.copy(engine=engine),JSONObject().put("secret","chat-secret"),http,true,credentials)
            assertEquals(listOf("莉娜","**你好**, {{user}}!"),t.previews(listOf("Lina","**Hello**, {{user}}!")))
        }
    }

    @Test fun onlySelectedProseIsSentAndTheNameIsFilledLocally()=runBlocking {
        val input="  - **Lina**: <b>Hello</b>, {{user}}!\r\n{{setvar::test::{{char}}}} [Home](https://a/b)\nLina smiles.<script>private()</script>"
        val role=Cards.parse("""{"name":"Lina","description":"private desc"}""".encodeToByteArray(),"u")
        role.profile().put("first_mes",input)
        role.put("world",JSONArray().put(JSONObject().put("content","private lore")))
        val before=role.toString()
        val t=translator { lines,rules->
            if(lines==listOf("Lina")) {
                assertTrue("角色名" in rules)
                listOf("莉娜")
            } else {
                assertTrue("角色卡" in rules)
                assertEquals(listOf("Hello","Home","smiles"),lines)
                listOf("你好","家","微笑")
            }
        }
        val result=t.card(role,selection=setOf(CardPart.NAME,CardPart.GREETING)){}
        assertEquals("莉娜",result.name())
        assertEquals(input.replace("Lina","莉娜").replace("Hello","你好").replace("Home","家").replace("smiles","微笑"),
            result.profile().str("first_mes"))
        assertEquals(before,role.toString())
    }

    @Test fun missingOrReorderedLinesDoNotOverwriteTheWrongField()=runBlocking {
        val expected=listOf("One","Two")
        assertEquals(listOf("一","二"),readBaidu("""{"trans_result":[{"src":"One\nTwo","dst":"一\n二"}]}""",expected))
        assertThrows(Misaligned::class.java){readBaidu("""{"trans_result":[{"src":"Two","dst":"二"}]}""",expected)}
        assertThrows(Misaligned::class.java){readBaidu("""{"trans_result":[{"src":"One\nTwo","dst":"二"}]}""",expected)}
        val t=translator { lines,_->
            if(lines.size>1)throw Misaligned()
            listOf(if(lines.single()=="One")"一" else "二")
        }
        assertEquals(listOf("一","二"),t.previews(expected))
    }

    @Test fun appliedTitleStillProtectsOriginalNameOnRetry()=runBlocking {
        val role=Cards.parse("""{"name":"莉娜","first_mes":"Lina: Hello {{user}}"}""".encodeToByteArray(),"u")
        val draft=CardTranslationDraft().apply { names["Lina"]="莉娜" }
        val t=translator { lines,_->
            assertEquals(listOf("Hello"),lines)
            listOf("你好")
        }
        val result=t.card(role,draft=draft,selection=setOf(CardPart.GREETING)){}
        assertEquals("莉娜: 你好 {{user}}",result.profile().str("first_mes"))
    }

    @Test fun badMarkupCannotReplaceTheCardAndRetryOnlySendsTheFailedItem()=runBlocking {
        val role=Cards.parse("""{"name":"Lina","first_mes":"Hello {{user}}","description":"Calm"}""".encodeToByteArray(),"u")
        val draft=CardTranslationDraft()
        val selected=setOf(CardPart.GREETING,CardPart.DESCRIPTION)
        val t=translator { lines,_-> lines.map { if(it=="Hello")"你好" else "篡改{{user}}" } }
        assertTrue(runCatching { t.card(role,draft=draft,selection=selected){} }.exceptionOrNull() is TranslationFailure)
        assertEquals(setOf(CardPart.GREETING),draft.assemble(translationSource(role),selected))
        assertEquals("Hello {{user}}",role.profile().str("first_mes"))
        val retry=translator { lines,_->
            assertEquals(listOf("Calm"),lines)
            listOf("平静")
        }.card(role,draft=draft,selection=selected){}
        assertEquals("你好 {{user}}",retry.profile().str("first_mes"))
        assertEquals("平静",retry.profile().str("description"))
    }

    @Test fun errorsDoNotLeakResponseOrRetryCredentials() {
        for(code in listOf(53001,54001,54004,52003,58001,20003)) {
            val e=assertThrows(TranslationFailure::class.java) {
                readBaidu("""{"error_code":"$code","error_msg":"secret data"}""",listOf("x"))
            }
            assertNull(reconnectDelay(e,1))
            assertFalse(translationMessage(e).contains("secret"))
            assertTrue(code.toString() in e.hint)
        }
        val rate=assertThrows(Model.ResponseError::class.java) {
            readBaidu("""{"error_code":59004}""",listOf("x"))
        }
        assertEquals(3000L,reconnectDelay(rate,1))
    }

    @Test fun longCardKeepsVerifiedBlocksAfterFailureAndResumes()=runBlocking {
        val role=Cards.parse("""{"name":"Lina","description":""}""".encodeToByteArray(),"u")
        val text="Start "+"First ".repeat(450)+"Second ".repeat(410)
        role.profile().put("description",text)
        val draft=CardTranslationDraft()
        var calls=0
        var first=""
        val t=translator { lines,_->
            assertTrue(lines.joinToString("\n").length<=1800)
            calls++
            if(calls==1)first=lines.first()
            if(calls==2)throw TranslationFailure("额度不足")
            lines.map { it.replace("First","第一").replace("Second","第二") }
        }
        val selected=setOf(CardPart.DESCRIPTION)
        assertTrue(runCatching { t.card(role,draft=draft,selection=selected){} }.exceptionOrNull() is TranslationFailure)
        assertTrue(draft.translations.keys.any { it.source.trim()==first })
        val resumed=translator { lines,_->
            assertFalse(first in lines)
            assertTrue(lines.joinToString("\n").length<=1800)
            lines.map { it.replace("First","第一").replace("Second","第二") }
        }.card(role,draft=draft,selection=selected){}
        assertEquals(text.replace("First","第一").replace("Second","第二"),resumed.profile().str("description"))
    }
}
