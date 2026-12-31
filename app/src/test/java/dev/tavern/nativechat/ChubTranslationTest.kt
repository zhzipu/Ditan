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
import java.util.Locale

class ChubTranslationTest {
    @Test fun chineseNamesAllowEditionsAndProtectedMarkupButNotForeignAliases() {
        for(target in listOf("zh","zh-Hans","zh-Hant","zh-CN","zh-TW")) {
            for(value in listOf("Alice","爱丽丝 (Alice)","アリス","앨리스","Алиса","Alice 的冒险"))
                assertFalse(value,validCharacterName(target,"Alice",value))
            assertTrue(validCharacterName(target,"**Alice** v2","**艾莉丝** v2"))
            assertTrue(validCharacterName(target,"<b>Alice</b> {{user}}","<b>愛麗絲</b> {{user}}"))
            assertTrue(validCharacterName(target,"{{char}}","{{char}}"))
        }
        assertTrue(validCharacterName("en","爱丽丝","Alice"))
    }

    @Test fun staleNameAndFirstForeignReplyAreReplacedBeforeTheGreeting()=runBlocking {
        val role=Cards.parse("""{"name":"Lina","first_mes":"Lina: Hello {{user}}"}""".encodeToByteArray(),"visitor")
        val draft=CardTranslationDraft().apply {
            title="Lina"
            translations[TranslationBlock("角色名称","Lina")]="Lina"
            names["Lina"]="Lina"
        }
        var calls=0
        val translator=ChubTranslator(TranslationOptions(target="zh")){system,input->
            assertTrue("transliterate" in system)
            val data=JSONObject(input)
            when(++calls) {
                1->"""{"texts":{"0":"Lina"}}"""
                2->{
                    assertEquals(CHINESE_NAME_REQUIRED,data.getJSONObject("corrections").str("0"))
                    """{"texts":{"0":"莉娜"}}"""
                }
                else->{
                    assertEquals("莉娜",data.getJSONObject("glossary").str("Lina"))
                    """{"texts":{"0":"莉娜：你好 {{user}}"}}"""
                }
            }
        }
        val result=translator.card(role,"Lina",draft){}
        assertEquals(3,calls)
        assertEquals("莉娜",result.name())
        assertEquals("莉娜：你好 {{user}}",result.profile().str("first_mes"))
    }

    @Test fun invalidTitleDoesNotBlockOtherPreviewsOrBecomeACompletedName()=runBlocking {
        val good=ChubEntry("a/good","Alice")
        val bad=ChubEntry("a/bad","Lina")
        val t=ChubTranslator(TranslationOptions(target="zh")){_,input->
            val obj=JSONObject(input)
            if(obj.getJSONObject("texts").length()==2) {
                assertEquals("[0,1]",obj.getJSONArray("titleIds").toString())
                """{"texts":{"0":"爱丽丝","1":"Lina"}}"""
            } else """{"texts":{"0":"莉娜 (Lina)"}}"""
        }
        val received=mutableListOf<String>()
        val error=runCatching { t.listing(listOf(good,bad)){_,row->received.add(row.title)} }.exceptionOrNull()
        assertTrue(error is TranslationFailure)
        assertEquals(listOf("爱丽丝"),received)
        val role=Cards.parseRole("""{"name":"Lina","description":""}""".encodeToByteArray())
        val draft=CardTranslationDraft()
        val failure=runCatching { t.card(role,draft=draft){} }.exceptionOrNull()
        assertTrue(failure is TranslationFailure && CHINESE_NAME_REQUIRED in failure.hint)
        assertNull(draft.title)
        assertEquals("Lina",role.name())
    }

    @Test fun selectionRestrictsInputAndNameContextAndLeavesOtherFieldsIntact()=runBlocking {
        val role=Cards.parse("""{"name":"Lina","description":"private description","first_mes":"Hello {{user}}",
            "alternate_greetings":["private alternate"],"personality":"private personality","scenario":"private scenario",
            "mes_example":"private example","system_prompt":"private prompt","creator_notes":"private note"}"""
            .encodeToByteArray(),"visitor")
        role.put("world",JSONArray().put(JSONObject().put("content","private lore").put("key","secret")))
        val requests=mutableListOf<String>()
        val translator=ChubTranslator(TranslationOptions(target="zh")){_,input->
            requests.add(input)
            assertFalse(input.contains("private"))
            if(input.contains("Hello"))"""{"texts":{"0":"你好 {{user}}"}}""" else """{"texts":{"0":"莉娜"}}"""
        }
        val onlyGreeting=translator.card(role,"缓存名称",selection=setOf(CardPart.GREETING)){}
        assertEquals("Lina",onlyGreeting.name())
        assertFalse(requests.single().contains("Lina"))
        assertFalse(requests.single().contains("缓存名称"))
        assertEquals("你好 {{user}}",onlyGreeting.profile().str("first_mes"))
        assertEquals(role.list("world").toString(),onlyGreeting.list("world").toString())
        val onlyName=translator.card(role,selection=setOf(CardPart.NAME)){}
        assertEquals("莉娜",onlyName.name())
        assertEquals("Hello {{user}}",onlyName.profile().str("first_mes"))
        assertFalse(requests.last().contains("Hello"))
        assertTrue(runCatching { translator.card(role,selection=emptySet()){} }.exceptionOrNull() is TranslationFailure)
        assertEquals(2,requests.size)
    }

    @Test fun worldOnlyTranslatesTextAndKeepsKeysAndProfile()=runBlocking {
        val source=Cards.parse("""{"name":"Lina","description":"Untouched"}""".encodeToByteArray(),"visitor")
        source.put("world",JSONArray().put(JSONObject().put("comment","City").put("content","A port").put("key","PORT_KEY")))
        val translator=ChubTranslator(TranslationOptions(target="zh")){_,input->
            assertFalse(input.contains("PORT_KEY"))
            assertFalse(input.contains("Untouched"))
            assertFalse(input.contains("Lina"))
            """{"texts":{"0":"城市","1":"港口"}}"""
        }
        val result=translator.card(source,selection=setOf(CardPart.WORLD)){}
        assertEquals(source.profile().toString(),result.profile().toString())
        val row=result.list("world").single()
        assertEquals("城市",row.str("comment"))
        assertEquals("港口",row.str("content"))
        assertEquals("PORT_KEY",row.str("key"))
    }

    @Test fun malformedSectionDoesNotBlockOthersOrOverwriteOriginal()=runBlocking {
        val source=Cards.parse("""{"name":"Lina","first_mes":"Hello {{user}}","description":"At the beach"}"""
            .encodeToByteArray(),"u")
        val draft=CardTranslationDraft()
        var count=0
        val translator=ChubTranslator(TranslationOptions(target="zh")){_,input->
            when(++count) {
                1->"""{"texts":{"0":"半"""
                2->"你好"
                3->{
                    assertTrue(input.contains("At the beach"))
                    "在海边"
                }
                else->{
                    assertFalse(input.contains("At the beach"))
                    """{"texts":{"0":"你好 {{user}}"}}"""
                }
            }
        }
        val error=runCatching { translator.card(source,"莉娜",draft){} }.exceptionOrNull()
        assertTrue(error is TranslationFailure)
        assertEquals(setOf("开场白"),draft.failed.keys)
        assertEquals("在海边",draft.translations.values.single())
        assertEquals("At the beach",source.profile().str("description"))
        val result=translator.card(source,draft=draft){}
        assertEquals("在海边",result.profile().str("description"))
        assertEquals("你好 {{user}}",result.profile().str("first_mes"))
        assertEquals(4,count)
    }

    @Test fun automaticResumeKeepsOnlyCompleteVerifiedLines()=runBlocking {
        val text="Hello {{user}}\r\n"+"A long paragraph. ".repeat(62)
        val source=Cards.parse(JSONObject().put("name","Lina").put("description",text)
            .toString().encodeToByteArray(),"u")
        val draft=CardTranslationDraft()
        draft.wait={assertEquals(1000L,it)}
        var calls=0
        val translator=ChubTranslator(TranslationOptions(target="zh"),streaming={_,input,emit->
            if(++calls==1) {
                emit("你好 {{user}}\n这行断了")
                throw java.io.EOFException()
            }
            assertFalse(input.contains("这行断了"))
            assertTrue(input.contains("你好 {{user}}"))
            assertEquals(text.substringAfter("\n"),input.substringAfter("---SOURCE---\n"))
            "长段落。".repeat(62)
        }){_,_->error("expected stream")}
        val result=translator.card(source,"莉娜",draft){}
        assertEquals(2,calls)
        assertEquals("你好 {{user}}\r\n"+"长段落。".repeat(62)+" ",result.profile().str("description"))
        assertTrue(draft.prefixes.isEmpty())
    }

    @Test fun brokenShortJsonFallsBackToLiteralPassageAndKeepsEscapes()=runBlocking {
        val text="He said \"Hello\" to {{user}}.\n**Welcome**"
        val profile=JSONObject().put("name","Lina").put("description",text)
        val original=Cards.parse(profile.toString().encodeToByteArray(),"u")
        var calls=0
        val t=ChubTranslator(TranslationOptions(target="zh")){system,input->
            if(++calls==1) {
                assertEquals(text,JSONObject(input).getJSONObject("texts").getString("0"))
                "{\"texts\":{\"0\":\"她说 \"Hello\""
            } else {
                assertTrue(system.contains("plain text"))
                assertFalse(system.contains("valid JSON"))
                assertEquals(text,input.substringAfter("---SOURCE---\n"))
                "她对 {{user}} 说 \"你好\"。\n**欢迎**"
            }
        }
        val result=t.card(original,"莉娜"){}
        assertEquals("她对 {{user}} 说 \"你好\"。\n**欢迎**",result.profile().str("description"))
        assertEquals(2,calls)
        assertEquals(text,original.profile().str("description"))
    }

    @Test fun thirdLongPassageRetriesOnlyTruncatedBlockWithSmallerInputs()=runBlocking {
        val text=(1..340).joinToString("\r\n") { "Line $it: \"Hello\" {{user}}!" }
        val blocks=cardBlocks("角色设定",text)
        assertTrue(blocks.size>=3)
        val profile=JSONObject().put("name","Lina").put("description",text)
        val original=Cards.parse(profile.toString().encodeToByteArray(),"u")
        val sent=mutableListOf<String>()
        val http=OkHttpClient.Builder().addInterceptor { chain->
            val buffer=okio.Buffer()
            chain.request().body!!.writeTo(buffer)
            val messages=JSONObject(buffer.readUtf8()).getJSONArray("messages")
            val system=messages.getJSONObject(0).str("content")
            assertTrue(system.contains("plain text"))
            assertFalse(system.contains("## Batch"))
            val passage=messages.getJSONObject(1).str("content").substringAfter("---SOURCE---\n")
            sent.add(passage)
            val truncated=sent.size==3
            val result=if(truncated)"不完整的前半句" else passage.replace("Hello","你好")
            val choice=JSONObject().put("finish_reason",if(truncated)"length" else "stop")
                .put("message",JSONObject().put("content",result))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(JSONObject().put("choices",JSONArray().put(choice)).toString().toResponseBody("application/json".toMediaType())).build()
        }.build()
        val t=ChubTranslator.create(TranslationOptions(model="test",target="zh"),JSONObject().put("url","https://example.invalid/v1"),http)
        val result=t.card(original,"莉娜"){}
        assertEquals(text.replace("Hello","你好"),result.profile().str("description"))
        assertEquals(blocks.take(3).map { it.source },sent.take(3))
        assertTrue(sent[3].length<sent[2].length)
        assertEquals(text,sent.filterIndexed { index,_->index!=2 }.joinToString(""))
    }

    @Test fun boundedReconnectsThenManualRetryResumes()=runBlocking {
        val profile=JSONObject().put("name","Lina").put("description",(1..450).joinToString("\n") { "Line $it" })
        val source=Cards.parse(profile.toString().encodeToByteArray(),"user")
        val draft=CardTranslationDraft()
        val delays=mutableListOf<Long>()
        draft.wait={delays.add(it)}
        val requests=mutableListOf<Int>()
        val t=ChubTranslator(TranslationOptions(target="zh-Hans")) { _,input->
            requests.add(1)
            if(requests.size in 3..6)throw java.net.SocketTimeoutException("sensitive information")
            if(requests.size==1)"""{"texts":{"0":"莉娜"}}"""
            else input.substringAfter("---SOURCE---\n").replace("Line","段")
        }
        val error=runCatching { t.card(source,draft=draft){} }.exceptionOrNull() as Exception
        assertTrue(translationMessage(error).contains("超时"))
        assertFalse(translationMessage(error).contains("sensitive"))
        assertEquals(6,requests.size)
        assertEquals(listOf(1000L,2000L,4000L),delays)
        val translated=t.card(source,draft=draft){}
        assertEquals(7,requests.size)
        assertEquals("莉娜",translated.name())
        assertEquals(profile.str("description").replace("Line","段"),translated.profile().str("description"))
    }

    @Test fun brokenJsonIsSplitOnceAndWrongIndicesCannotShiftTranslations()=runBlocking {
        val calls=mutableListOf<Int>()
        val t=ChubTranslator(TranslationOptions(target="zh")) { _,input->
            calls.add(JSONObject(input).getJSONObject("texts").length())
            when(calls.size) {
                1->"""{"texts":{"0":"错位""""
                2->"""{"0":"莉娜"}"""
                else->"""["海边"]"""
            }
        }
        t.listing(listOf(ChubEntry("demo/lina","Lina","Beach"))){_,result->
            assertEquals("莉娜",result.title)
            assertEquals("海边",result.description)
        }
        assertEquals(listOf(2,1,1),calls)
        val wrong=ChubTranslator(TranslationOptions(target="zh")){_,_->"""{"texts":{"1":"甲","2":"乙"}}"""}
        val err=runCatching { wrong.listing(listOf(ChubEntry("demo/lina","Lina","Beach"))){_,_->fail()} }.exceptionOrNull()
        assertTrue(err is TranslationFailure && err.hint.contains("编号"))
    }

    @Test fun quotationAndExtraFormattingAreNotLost()=runBlocking {
        val t=ChubTranslator(TranslationOptions(target="zh-Hans")) { _,_->
            """```json
            {"texts":{"0":"莉娜","1":"她说「你好」  然后读了《春天》"}}
            ```"""
        }
        var row:ChubEntry?=null
        t.listing(listOf(ChubEntry("a/b","Lina","**She said hello** {{user}}"))){_,entry->row=entry}
        assertEquals("**她说「你好」 然后读了《春天》** {{user}}",row?.description)
    }

    @Test fun missingSectionsOnlyAreRetried()=runBlocking {
        val source=Cards.parse("""{"name":"Lina","first_mes":"Hello, {{user}}!","description":"Description","scenario":"Scene"}""".encodeToByteArray(),"user")
        val requests=mutableListOf<List<String>>()
        val t=ChubTranslator(TranslationOptions(target="zh-Hans")) { _,input->
            val parts=JSONObject(input).getJSONObject("texts")
            requests.add((0 until parts.length()).map { parts.getString(it.toString()) })
            when(requests.size) {
                1->"""{"texts":{"0":"莉娜"}}"""
                2->"""{"texts":{"0":"你好, {{user}}!","2":"场景"}}"""
                else->"""{"0":"设定"}"""
            }
        }
        val result=t.card(source){}
        assertEquals(listOf("Description"),requests.last())
        assertEquals(3,requests.size)
        assertEquals("你好, {{user}}!",result.profile().str("first_mes"))
        assertEquals("设定",result.profile().str("description"))
        assertEquals("场景",result.profile().str("scenario"))
        assertEquals("Hello, {{user}}!",source.profile().str("first_mes"))
    }

    @Test fun manualTranslationReusesCachedListingAndKeepsOriginal()=runBlocking {
        val source=Cards.parse("""{"name":"Alice","first_mes":"Alice: Hello {{user}}!"}""".encodeToByteArray(),"Visitor")
        val preview=ChubPreviewCache.Hit("爱丽丝","海边之旅")
        val translator=ChubTranslator(TranslationOptions(target="zh-Hans")){_,body->
            val input=JSONObject(body)
            assertEquals("爱丽丝",input.getJSONObject("glossary").getString("Alice"))
            assertEquals("Alice: Hello {{user}}!",input.getJSONObject("texts").getString("0"))
            assertEquals("开场白",input.getJSONObject("sections").getString("0"))
            """{"texts":{"0":"爱丽丝: 你好 {{user}}!"}}"""
        }
        val translated=translator.card(source,preview.title){}
        assertEquals("爱丽丝",translated.name())
        assertEquals("爱丽丝: 你好 {{user}}!",translated.profile().str("first_mes"))
        assertEquals("Alice",source.name())
        assertEquals("Alice: Hello {{user}}!",source.profile().str("first_mes"))
    }

    @Test fun listingPreservesEveryBracePlaceholder()=runBlocking {
        val markers="{name} ${'$'}{user.id} {{char}} {{random::{{user}}::{{char}}}}"
        val entry=ChubEntry("sample/alice","Alice","Hello $markers")
        val translator=ChubTranslator(TranslationOptions(target="zh-CN")) { _,input->
            val texts=JSONObject(input).getJSONObject("texts")
            assertEquals(2,texts.length())
            assertEquals("Hello",texts.getString("1"))
            """{"texts":{"0":"爱丽丝","1":"你好"}}"""
        }
        var result:ChubEntry?=null
        translator.listing(listOf(entry)){_,row->result=row}
        assertEquals("你好 $markers",result?.description)
    }

    @Test fun optionsAndListing()=runBlocking {
        val settings=JSONObject().put("model","default-model")
        val defaults=TranslationOptions().resolved(settings,Locale.JAPAN)
        assertFalse(defaults.enabled)
        assertEquals("ja-JP",defaults.target)
        assertEquals("",defaults.source)
        assertEquals("default-model",defaults.model)
        val options=TranslationOptions(true,"small-model","en","zh-Hans").resolved(settings,Locale.JAPAN)
        assertEquals("small-model",options.model)
        val translator=ChubTranslator(options){system,input->
            assertTrue(system.contains("from en to zh-Hans."))
            assertTrue(system.all { it.code<128 })
            assertFalse(input.contains("{{user}}"))
            """{"texts":{"0":"莉娜","1":"你好"}}"""
        }
        val original=ChubEntry("author/lina","Lina","**Hello**, {{user}}!",listOf("Fantasy"))
        translator.listing(listOf(original)){ source,result->
            assertSame(original,source)
            assertEquals(original.copy(title="莉娜",description="**你好**, {{user}}!"),result)
        }
    }

    @Test fun translationProtectsCardAndExcludesConversations()=runBlocking {
        val profile=JSONObject().put("name","Lina")
            .put("description","**Lina** · [Mina](https://example.com/Lina)\r\n  <b class=\"Lina\">Hello</b>")
            .put("first_mes","*Lina* **{{user}}** — {{char}}!\n{{random::Lina::Mina}}")
            .put("personality","Calm").put("mes_example","<START>\n{{user}}: Hello\n{{char}}: Hello")
            .put("creator_notes","<script>noTranslate()</script>\n```js\nnoTranslate()\n```")
            .put("alternate_greetings",JSONArray().put("Hello, {{user}}!"))
            .put("system_prompt","Lina").put("scenario","Lina and Mina")
            .put("post_history_instructions","Hello").put("creator","Author")
            .put("extensions",JSONObject().put("depth_prompt",JSONObject().put("prompt","Lina")))
        val role=Cards.parse(profile.toString().encodeToByteArray(),"private-name")
        role.put("world",JSONArray().put(JSONObject().put("content","Lina and Mina").put("key",JSONArray().put("Lina"))))
        role.put("scripts",JSONArray().put(JSONObject().put("content","noTranslate()")))
        val before=role.toString()
        val original=role
        var sawFullSections=false
        val translator=ChubTranslator(TranslationOptions(target="zh-Hans")){_,body->
            val data=JSONObject(body)
            assertFalse(body.contains("private-name"))
            assertFalse(data.toString().contains("noTranslate"))
            val texts=data.getJSONObject("texts")
            val result=JSONObject()
            val labels=data.getJSONObject("sections")
            for(k in texts.keys()) {
                val text=texts.getString(k)
                if(labels.str(k)=="角色设定") {
                    assertEquals(profile.str("description"),text)
                    assertEquals("米娜",data.getJSONObject("glossary").str("Mina"))
                    sawFullSections=true
                }
                result.put(k,when(text) {
                    profile.str("description")->"**莉娜** · [米娜](https://example.com/Lina)\n  <b class=\"Lina\">你好</b>"
                    profile.str("first_mes")->"*莉娜* **{{user}}** — {{char}}!\n{{random::Lina::Mina}}"
                    else->text.replace("Lina","莉娜").replace("Mina","米娜").replace("and","与")
                        .replace("Hello","你好").replace("Calm","冷静")
                })
            }
            JSONObject().put("texts",result).put("names",JSONObject().put("Mina","米娜")).toString()
        }
        val translated=translator.card(original){}
        assertTrue(sawFullSections)
        val card=translated
        val p=card.profile()
        assertEquals(before,role.toString())
        assertEquals("莉娜",card.name())
        assertEquals("*莉娜* **{{user}}** — {{char}}!\n{{random::Lina::Mina}}",p.str("first_mes"))
        assertEquals("**莉娜** · [米娜](https://example.com/Lina)\r\n  <b class=\"Lina\">你好</b>",p.str("description"))
        assertEquals("<START>\n{{user}}: 你好\n{{char}}: 你好",p.str("mes_example"))
        assertEquals("你好, {{user}}!",p.getJSONArray("alternate_greetings").getString(0))
        assertEquals("莉娜",p.getJSONObject("depth_prompt").str("prompt"))
        assertEquals("莉娜 与 米娜",card.list("world").single().str("content"))
        assertEquals("Lina",card.list("world").single().getJSONArray("key").getString(0))
        assertEquals("Author",p.str("creator"))
        assertEquals(profile.str("creator_notes"),p.str("creator_notes"))
        assertFalse(card.has("scripts"))
        assertFalse(card.has("chats"))
        assertEquals(1,original.list("chats").size)
    }

    @Test fun longCardPreservesNestedMacrosAndHtmlAcrossBatches()=runBlocking {
        val macro="{{random::{{user}}::{{getvar::friend}}}}"
        val decorated="**Lina**"
        val html="```html\n<div title=\"Reference\">Lina <i>Hello</i><style>.test{margin:0}</style></div>\n```\nHello"
        val notes=(1..410).joinToString("\r\n") { "Lina: Line $it" }
        val profile=JSONObject().put("name",decorated).put("first_mes",html).put("description",notes)
            .put("post_history_instructions","**$macro**")
        val source=Cards.parse(profile.toString().encodeToByteArray(),"visitor")
        var requests=0
        val translator=ChubTranslator(TranslationOptions(target="zh-CN")){_,body->
            assertFalse(body.contains("getvar"))
            if(!body.startsWith("{")) {
                requests++
                assertTrue(body.contains("Lina = 莉娜"))
                val passage=body.substringAfter("---SOURCE---\n")
                return@ChubTranslator passage.replace("Line","行").replace("Lina","莉娜")
            }
            val data=JSONObject(body)
            val texts=data.getJSONObject("texts")
            if(requests++>0)assertEquals("莉娜",data.getJSONObject("glossary").str("Lina"))
            val result=JSONObject()
            for(k in texts.keys()){
                val v=texts.str(k)
                if(v.startsWith("```html"))assertEquals(html,v)
                if(v.startsWith("Lina:"))assertTrue(v.lines().size>10)
                result.put(k,v.replace("Lina","莉娜").replace("Hello","你好").replace("Line","行"))
            }
            JSONObject().put("texts",result).toString()
        }
        val role=translator.card(source){}
        assertTrue(requests>=4)
        assertEquals("**莉娜**",role.name())
        assertEquals(notes.replace("Lina","莉娜").replace("Line","行"),role.profile().str("description"))
        assertEquals(html.replace("Lina","莉娜").replace("Hello","你好"),role.profile().str("first_mes"))
        assertEquals("**$macro**",role.profile().str("post_history_instructions"))
    }

    @Test fun invalidOrMissingOutputNeverReplacesOriginal()=runBlocking {
        val source=Cards.parse("""{"name":"Lina","first_mes":"Hello"}""".encodeToByteArray(),"user")
        for(reply in listOf("""{"texts":{}}""","""{"texts":{"0":"{{user}}"}}""","""{"texts":{"0":"<script>oops</script>"}}""")) {
            val bad=ChubTranslator(TranslationOptions(target="fr")){_,_->reply}
            assertTrue(runCatching { bad.card(source){} }.isFailure)
            assertEquals("Lina",source.name())
        }
    }

    @Test fun fullBlocksGetSpecificCorrectionsAndOnlyFailuresAreResent()=runBlocking {
        val hello="**Lina**: Hello, {{random::{{user}}::{{char}}}}!\r\n  Welcome."
        val p=JSONObject().put("name","Lina").put("first_mes",hello).put("description","A long journey.")
            .put("scenario","<b>Lina</b> walks home.")
        val original=Cards.parse(p.toString().encodeToByteArray(),"visitor")
        var calls=0
        val translator=ChubTranslator(TranslationOptions(target="zh-Hans")){system,body->
            val data=JSONObject(body)
            assertTrue(system.contains("{{user}}"))
            assertTrue(system.contains("from the detected language to zh-Hans."))
            assertTrue(system.all { it.code<128 })
            assertEquals(data.has("corrections"),system.contains("corrections"))
            val texts=data.getJSONObject("texts")
            val out=JSONObject()
            if(calls++==0) {
                assertEquals(hello,texts.getString("0"))
                assertEquals(3,texts.length())
                out.put("0","**莉娜**: 你好!\n欢迎。").put("1","一段漫长的旅程。").put("2","<b>丽娜</b> 走回家。")
            } else {
                assertEquals(2,texts.length())
                assertEquals(hello,texts.getString("0"))
                assertEquals(p.str("scenario"),texts.getString("1"))
                assertTrue(data.getJSONObject("corrections").str("0").contains("变量"))
                assertTrue(data.getJSONObject("corrections").str("1").contains("术语表"))
                out.put("0","**莉娜**: 你好，{{random::{{user}}::{{char}}}}!\n欢迎。").put("1","<b>莉娜</b> 走回家。")
            }
            JSONObject().put("texts",out).toString()
        }
        val result=translator.card(original,"莉娜"){}
        assertEquals(2,calls)
        assertEquals("**莉娜**: 你好，{{random::{{user}}::{{char}}}}!\r\n  欢迎。",result.profile().str("first_mes"))
        assertEquals("一段漫长的旅程。",result.profile().str("description"))
        assertEquals(hello,original.profile().str("first_mes"))
    }

    @Test fun repeatedCodeChangesFailClosedAndManualRetryReusesOtherBlocks()=runBlocking {
        val html="<div class=\"main\">Hello</div><style>.main{color:red}</style><script>show()</script>"
        val source=Cards.parse(JSONObject().put("name","Lina").put("first_mes","Hello").put("description",html)
            .toString().encodeToByteArray(),"visitor")
        val original=source
        val before=source.toString()
        val draft=CardTranslationDraft()
        val cache="莉娜"
        var requests=0
        val t=ChubTranslator(TranslationOptions(target="zh")){_,body->
            val input=JSONObject(body)
            val texts=input.getJSONObject("texts")
            val reply=JSONObject()
            when(++requests) {
                1->reply.put("0","你好").put("1",html.replace("red","blue"))
                2->{
                    assertEquals(1,texts.length())
                    assertTrue(input.getJSONObject("corrections").str("0").contains("代码"))
                    reply.put("0",html.replace("show()","hide()"))
                }
                else->{
                    assertEquals(1,texts.length())
                    assertEquals(html,texts.str("0"))
                    reply.put("0",html.replace("Hello","你好"))
                }
            }
            JSONObject().put("texts",reply).toString()
        }
        val error=runCatching { t.card(original,cache,draft){} }.exceptionOrNull()
        assertTrue(error is TranslationFailure && error.hint.contains("角色设定"))
        assertEquals(before,source.toString())
        assertEquals(2,requests)
        val result=t.card(original,cache,draft){}
        assertEquals(3,requests)
        assertEquals("你好",result.profile().str("first_mes"))
        assertEquals(html.replace("Hello","你好"),result.profile().str("description"))
    }

    @Test fun glossaryPersistsAcrossLongSectionsAndControlsAreChecked()=runBlocking {
        val a="Mina says hello. ".repeat(100)
        val b="Mina says goodnight. ".repeat(90)
        val role=Cards.parse(JSONObject().put("name","Lina").put("first_mes",a).put("description",b)
            .toString().encodeToByteArray(),"visitor")
        var requests=0
        val t=ChubTranslator(TranslationOptions(target="zh")){_,input->
            val expected=if(requests++==0)a else b
            assertEquals(expected,input.substringAfter("---SOURCE---\n"))
            if(expected==b)assertTrue(input.contains("Mina = 米娜"))
            expected.replace("Mina","米娜")+"\n---NAMES---\nMina = 米娜"
        }
        t.card(role,"莉娜"){}
        assertEquals(2,requests)
        val src="![A](https://example.org/p.png) **Hi** {{user}}"
        val block=TranslationBlock("开场白",src)
        for(token in listOf("https://example.org/p.png","**","{{user}}","!")) {
            assertNotNull(token,block.problem(src.replace(token,""),emptyMap()))
        }
        assertNotNull(block.problem("$src<script>bad()</script>",emptyMap()))
        assertNull(block.problem(src.replace("Hi","「你好」"),emptyMap()))
    }

    @Test fun textAfterLongHtmlFenceIsStillTranslated()=runBlocking {
        val html="```html\n"+"<p>Hello</p>\n".repeat(410)+"```\nGoodbye"
        val source=Cards.parse(JSONObject().put("name","Lina").put("description",html)
            .toString().encodeToByteArray(),"visitor")
        val t=ChubTranslator(TranslationOptions(target="zh")){_,input->
            input.substringAfter("---SOURCE---\n").replace("Hello","你好").replace("Goodbye","再见")
        }
        val result=t.card(source,"莉娜"){}
        assertEquals(html.replace("Hello","你好").replace("Goodbye","再见"),result.profile().str("description"))
    }

    @Test fun longTextNeverSplitsProtectedTokens() {
        for(token in listOf("{{random::{{user}}::{{char}}}}","<span class=\"hi\">","👋","\r\n","<script>"+"x".repeat(3000)+"</script>")) {
            val source="a".repeat(2599)+token+"world"
            val blocks=cardBlocks("简介",source)
            assertEquals(source,blocks.joinToString("") { it.source })
            assertTrue(blocks.any { token in it.source })
            assertFalse(blocks.any { it.needsTranslation() && it.source.length>BLOCK_LIMIT })
        }
    }
}
