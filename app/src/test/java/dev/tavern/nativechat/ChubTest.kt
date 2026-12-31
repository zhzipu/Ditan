package dev.tavern.nativechat

import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.zip.CRC32

class ChubTest {
    @Test fun sendsOnlyTagValuesToTranslationModel()=runBlocking {
        val settings=JSONObject().put("url","https://example.org/v1").put("model","test-model")
            .put("user","private-user").put("persona","private-profile").put("enable_web_search",true)
        val http=OkHttpClient.Builder().addInterceptor { chain->
            val buffer=okio.Buffer()
            chain.request().body!!.writeTo(buffer)
            val input=buffer.readUtf8()
            assertFalse(input.contains("private-"))
            val body=JSONObject(input)
            assertEquals("browser-model",body.str("model"))
            assertFalse(body.has("web_search_options"))
            val messages=body.getJSONArray("messages")
            assertEquals(2,messages.length())
            assertTrue(messages.getJSONObject(0).str("content").contains("Simplified Chinese"))
            assertEquals("""{"0":"Starlight"}""",messages.getJSONObject(1).getString("content"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"choices":[{"message":{"content":"ok"}}]}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        assertEquals("ok",ChubLabels.request(settings,http,listOf("Starlight"),"browser-model"))
    }

    @Test fun tagSearchFiltersAndPages() {
        val tags=ChubTags(any=true).select(" Fantasy ").select("Slice of Life").select("Horror",true)
        val filters=ChubFilters(300,4200,30,includeForks=false,lore=true,examples=true,greetings=true,
            recommended=true,ascending=true)
        val query=ChubQuery("甲 + B",ChubSort.RECENT,2,filters,tags)
        val url=query.url.toHttpUrl()
        for((key,value) in mapOf("topics" to "Fantasy,Slice of Life","excludetopics" to "Horror",
            "min_tokens" to "300","max_tokens" to "4200","max_days_ago" to "30","page" to "2",
            "search" to "甲 + B","include_forks" to "false","namespace" to "characters"))
            assertEquals(key,value,url.queryParameter(key))
        for(key in listOf("inclusive_or","require_example_dialogues","require_alternate_greetings","recommended_verified","require_lore","asc"))
            assertEquals(key,"true",url.queryParameter(key))
        val moved=tags.select("fantasy",true)
        assertEquals(listOf("Slice of Life"),moved.include)
        assertEquals(listOf("Horror","fantasy"),moved.exclude)
        assertEquals(listOf("Horror"),moved.select("Fantasy",true).exclude)
        assertEquals(tags,tags.select("A,B"))
        val directory=ChubQuery("fantasy",ChubSort.POPULAR,3,tagDirectory=true).url.toHttpUrl()
        assertEquals("tags",directory.queryParameter("namespace"))
        assertEquals("fantasy",directory.queryParameter("search"))
        val result=Chub.results(JSONObject("""{"topics":[" OC ","oc","","Fantasy"],"next":true}"""))
        assertEquals(listOf("OC","Fantasy"),result.topics)
        assertTrue(result.next)
    }

    @Test fun catalogUsesSiteVisibilityAcrossRankingsSearchAndTagDirectory() {
        for(sort in ChubSort.entries)for(query in listOf(
            ChubQuery(sort=sort),
            ChubQuery("port &nsfw=true",sort,3,ChubFilters(lore=true),ChubTags().select("Fantasy")),
            ChubQuery("fantasy",sort,2,tagDirectory=true)
        )) {
            val url=query.url.toHttpUrl()
            assertEquals("chat.chub.ai",url.host)
            assertEquals(query.search,url.queryParameter("search"))
            assertFalse("nsfw" in url.queryParameterNames)
            assertFalse("nsfw_only" in url.queryParameterNames)
            assertEquals("false",url.queryParameter("nsfl"))
        }
    }

    @Test fun accountAndCatalogShareOrigin() {
        assertEquals("https://chat.chub.ai/login",Chub.login)
        assertEquals("chat.chub.ai",Chub.accountHost(Chub.login))
        assertEquals("chat.chub.ai",ChubQuery().url.toHttpUrl().host)
        assertEquals("chub.ai",Chub.accountHost("https://chub.ai/login"))
        for(url in listOf("http://chat.chub.ai/login","https://chat.chub.ai.evil.example/",
            "https://chat.chub.ai@evil.example/","https://example.org@chat.chub.ai/",
            "https://chat.chub.ai:8080/","file:///android_asset/login","javascript:void(0)")) {
            assertNull(url,Chub.accountHost(url))
        }
        assertFalse(Chub.results(JSONObject()).accountVisible)
        assertTrue(Chub.results(JSONObject().put("accountVisible",true)).accountVisible)
    }

    @Test fun linksAndSearch() {
        assertEquals("demo/a-b",Chub.path("https://chub.ai/characters/demo/a-b/?ref=xx#info"))
        assertEquals("demo/海边",Chub.path("https://chub.ai/characters/demo/%E6%B5%B7%E8%BE%B9"))
        for(link in listOf("https://example.org/characters/me/one","https://chub.ai:8888/characters/me/one",
            "https://chub.ai/characters/me/a%2Fb","https://chub.ai/lorebooks/me/one",
            "https://chub.ai/characters/me/","http://chub.ai/characters/me/one")) assertNull(Chub.path(link))
        val query=ChubQuery("雨 & 海+岸",ChubSort.POPULAR,3).url.toHttpUrl()
        assertEquals("雨 & 海+岸",query.queryParameter("search"))
        assertEquals("3",query.queryParameter("page"))
        assertEquals("star_count",query.queryParameter("sort"))
        assertEquals("trending",ChubQuery().url.toHttpUrl().queryParameter("sort"))
    }

    @Test fun parsePublicList() {
        val result=Chub.results(JSONObject("""{"cards":[
            {"title":"海岸","url":"https://chub.ai/characters/Author/song","tokens":"780","likes":"12","tags":["海边"]},
            {"title":"重复","url":"https://chub.ai/characters/Author/song"},
            {"title":"排除","url":"https://other.com/characters/demo/test"},
            {"title":"星空","url":"https://chub.ai/characters/author/star"}
            ],"next":true,"sort":"Trending"}"""))
        assertTrue(result.next)
        assertEquals(listOf("海岸","星空"),result.rows.map { it.title })
        val first=result.rows.first()
        assertEquals(listOf("海边"),first.tags)
        assertEquals("Author",first.author)
        assertEquals("https://avatars.charhub.io/avatars/Author/song/chara_card_v2.png",first.png)
    }

    @Test fun downloadPublicCard() = runBlocking {
        val entry=ChubEntry("slaykyh/character-card-builder-8927c8a0","Character Card Builder")
        if(System.getenv("DITAN_LIVE_CHUB")=="1") {
            val sample=Chub.download(entry)
            assertTrue(sample.role.name().isNotBlank())
            assertTrue(Cards.isPng(sample.png))
        }
        val payload="""{"name":"海风","first_mes":"你好，{{user}}","extensions":{"tavern_helper":{"scripts":[{"content":"test","enabled":true}]}}}"""
        val chunk=("tEXtchara\u0000"+Base64.getEncoder().encodeToString(payload.encodeToByteArray())).encodeToByteArray()
        val bytes=ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.write(byteArrayOf(-119,80,78,71,13,10,26,10))
            out.writeInt(chunk.size-4)
            out.write(chunk)
            out.writeInt(CRC32().apply{update(chunk)}.value.toInt())
        }
        var status=200
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            check(chain.request().url.toString()==entry.png)
            check(chain.request().header("Authorization")==null)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("test")
                .body(bytes.toByteArray().toResponseBody()).build()
        }.build()
        val card=Chub.download(entry,http).role
        assertEquals(entry.path,card.str("chubPath"))
        assertFalse(card.optBoolean("scriptsOn",true))
        assertFalse(card.list("scripts").single().getBoolean("enabled"))
        assertEquals(0,card.getJSONArray("chats").length())
        assertEquals("你好，{{user}}",card.profile().str("first_mes"))
        status=403
        assertTrue(runCatching { Chub.download(entry,http) }.exceptionOrNull()?.message.orEmpty().contains("403"))
    }
}
