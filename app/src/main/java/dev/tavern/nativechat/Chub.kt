package dev.tavern.nativechat

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal enum class ChubSort(val title:String,val param:String,val siteLabel:String) {
    HOT("近期热门","trending","Trending"),
    POPULAR("人气","star_count","Popularity"),
    RECENT("最新更新","last_activity_at","Timeline"),
    DEFAULT("站点默认","default","User Default")
}

internal data class ChubTags(val include:List<String> = emptyList(),val exclude:List<String> = emptyList(),
    val any:Boolean=false):java.io.Serializable {
    val count get()=include.size+exclude.size
    fun select(raw:String,negative:Boolean=false,toggle:Boolean=true):ChubTags {
        val name=raw.trim().removePrefix("#").trim()
        if(name.isBlank() || name.length>80 || name.any { it==',' || it=='，' || it.isISOControl() })return this
        val positiveTags=include.filterNot { it.equals(name,true) }
        val negativeTags=exclude.filterNot { it.equals(name,true) }
        val remove=toggle && (if(negative)negativeTags.size<exclude.size else positiveTags.size<include.size)
        return copy(include=if(remove || negative)positiveTags else positiveTags+name,
            exclude=if(remove || !negative)negativeTags else negativeTags+name)
    }
}

internal data class ChubFilters(val minTokens:Int=50,val maxTokens:Int=100000,val days:Int?=null,
    val includeForks:Boolean=true,val lore:Boolean=false,val examples:Boolean=false,
    val greetings:Boolean=false,val recommended:Boolean=false,val ascending:Boolean=false):java.io.Serializable {
    fun summary()=buildList {
        if(minTokens!=50 || maxTokens!=100000)add("$minTokens–$maxTokens tokens")
        if(days!=null)add("近 ${days} 天")
        if(!includeForks)add("仅原创")
        if(lore)add("世界书")
        if(examples)add("示例对话")
        if(greetings)add("多个开场白")
        if(recommended)add("站点推荐")
        if(ascending)add("升序")
    }
}

internal data class ChubQuery(val search:String="",val sort:ChubSort=ChubSort.HOT,val page:Int=1,
    val filters:ChubFilters=ChubFilters(),val tags:ChubTags=ChubTags(),val tagDirectory:Boolean=false) {
    val url:String get()="${Chub.origin}/characters".toHttpUrl().newBuilder()
        .addQueryParameter("namespace",if(tagDirectory)"tags" else "characters").addQueryParameter("first","20")
        .addQueryParameter("page",page.toString()).addQueryParameter("search",search.trim())
        .addQueryParameter("sort",sort.param).addQueryParameter("asc",filters.ascending.toString())
        // Leave nsfw and nsfw_only to Chub's signed-in or guest defaults.
        // NSFL is a separate filter and remains off.
        .addQueryParameter("nsfl","false").addQueryParameter("chub","true")
        .addQueryParameter("include_forks",filters.includeForks.toString()).addQueryParameter("min_tags","2")
        .addQueryParameter("min_tokens",filters.minTokens.toString())
        .addQueryParameter("max_tokens",filters.maxTokens.toString())
        .addQueryParameter("require_lore",filters.lore.toString())
        .addQueryParameter("require_example_dialogues",filters.examples.toString())
        .addQueryParameter("require_alternate_greetings",filters.greetings.toString())
        .addQueryParameter("recommended_verified",filters.recommended.toString())
        .addQueryParameter("topics",tags.include.joinToString(","))
        .addQueryParameter("excludetopics",tags.exclude.joinToString(","))
        .addQueryParameter("inclusive_or",(tags.any && tags.include.size>1).toString())
        .apply { filters.days?.let { addQueryParameter("max_days_ago",it.toString()) } }.build().toString()
}

internal data class ChubEntry(val path:String,val title:String,val description:String="",
    val tags:List<String> = emptyList(),val likes:String="",val downloads:String="",val tokens:String="") {
    val author get()=path.substringBefore('/')
    val link get()="https://chub.ai/characters/$path"
    val avatar get()="https://avatars.charhub.io/avatars/$path/avatar.webp"
    val png get()="https://avatars.charhub.io/avatars/$path/chara_card_v2.png"
}

internal data class ChubResults(val rows:List<ChubEntry>,val next:Boolean,val sort:String,val accountVisible:Boolean=false,
    val topics:List<String> = emptyList())
internal data class ChubDownload(val role:JSONObject,val png:ByteArray)

internal object Chub {
    const val origin="https://chat.chub.ai"
    const val login="$origin/login"
    fun accountHost(link:String):String? {
        val url=link.toHttpUrlOrNull() ?: return null
        if(!url.isHttps || url.port!=443 || url.username.isNotEmpty() || url.password.isNotEmpty())return null
        return url.host.takeIf { it=="chat.chub.ai" || it=="chub.ai" }
    }
    private val hosts=setOf("chub.ai","www.chub.ai","chat.chub.ai","venus.chub.ai")
    private val id=Regex("""[\p{L}\p{M}\p{N}_.~-]{1,200}""")
    private fun safe(value:String)=value.matches(id) && value!="." && value!=".."

    fun path(link:String):String? {
        val url=link.trim().toHttpUrlOrNull() ?: return null
        if(!url.isHttps || url.host !in hosts || url.port!=443 || url.username!="" || url.password!="")return null
        val parts=url.pathSegments.dropLastWhile(String::isEmpty)
        if(parts.size!=3 || parts[0]!="characters" || !safe(parts[1]) || !safe(parts[2]))return null
        return parts.drop(1).joinToString("/")
    }

    fun labels(data:JSONObject,key:String="tags"):List<String> {
        val array=data.optJSONArray(key) ?: return emptyList()
        return (0 until minOf(array.length(),40)).mapNotNull { (array.opt(it) as? String)?.trim() }
            .filter { it.length in 1..80 && ',' !in it && '，' !in it && it.none(Char::isISOControl) }
            .distinctBy { it.lowercase() }
    }

    fun results(json:JSONObject):ChubResults {
        val rows=json.list("cards").take(40).mapNotNull { row->
            val path=path(row.str("url")) ?: return@mapNotNull null
            val name=row.str("title").trim().take(160).ifBlank { return@mapNotNull null }
            ChubEntry(path,name,row.str("desc").take(800),labels(row,"tags"),
                row.str("likes").take(12),row.str("downloads").take(12),row.str("tokens").take(12))
        }.distinctBy { it.path }
        return ChubResults(rows,json.optBoolean("next"),json.str("sort").take(48),json.optBoolean("accountVisible"),labels(json,"topics"))
    }

    // Read rendered public elements only. No JS bridge, login token, or private service API.
    val extract="""
        (function(){
          if(location.origin!=='$origin'||location.pathname.replace(/\/$/,'')!=='/characters')return null;
          const main=document.querySelector('main')||document.body;
          const text=e=>(e?.innerText||e?.textContent||'').trim();
          const cards=Array.from(main.querySelectorAll('.char-card-class,.ant-card')).slice(0,40).map(card=>{
            const a=card.closest('a[href*="/characters/"]');
            if(!a)return null;
            const stat=id=>text(card.querySelector('[aria-label="'+id+'"]')?.parentElement);
            return {url:a.href,title:text(card.querySelector('.card-title-row span,.ant-card-head-title span')),
              desc:text(card.querySelector('.ant-card-meta-description')).slice(0,800),
              tags:Array.from(card.querySelectorAll('.ant-tag')).slice(0,40).map(text),
              likes:stat('heart'),downloads:stat('download'),tokens:stat('gold')};
          }).filter(Boolean);
          const topics=Array.from(main.querySelectorAll('a[href*="/tags/"]')).slice(0,40)
            .filter(a=>a.pathname.startsWith('/tags/')).map(a=>text(a.querySelector('p')||a)).filter(Boolean);
          const next=Array.from(main.querySelectorAll('button')).find(b=>text(b)==='Next');
          const accountVisible=!document.querySelector('header a[href^="/login"]') &&
            !!document.querySelector('header .ant-avatar,header a[href^="/users/"],header a[href^="/logout"]');
          return {cards,topics,accountVisible,next:next?!next.disabled:Math.max(cards.length,topics.length)>=20,sort:text(main.querySelector('.ant-select-selection-item')),
             empty:!main.querySelector('.ant-spin-spinning,[aria-busy=true]') &&
               (!!main.querySelector('.ant-empty')||/no (data|results|characters|matches)\b/i.test(text(main).slice(0,300))),
             denied:/^Blocked\.|access denied|verify you are human|just a moment/i.test(text(main).slice(0,150))};
        })()
    """.trimIndent()

    private val http by lazy { OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(40,TimeUnit.SECONDS).build() }

    suspend fun download(entry:ChubEntry,client:OkHttpClient=http):ChubDownload =
        suspendCancellableCoroutine { continuation ->
            val call=client.newCall(Request.Builder().url(entry.png).build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object:Callback {
                override fun onFailure(call:Call,e:IOException) {
                    continuation.resumeWithException(IOException("下载失败，请检查网络后重试",e))
                }
                override fun onResponse(call:Call,response:Response) {
                    try {
                        val bytes=response.use {
                            require(it.isSuccessful) { "公开角色卡不可用（HTTP ${it.code}）" }
                            val source=requireNotNull(it.body).source()
                            require(!source.request(Cards.LIMIT+1L)){"角色卡超过 24 MB"}
                            source.readByteArray()
                        }
                        if(!continuation.isActive)return
                        require(Cards.isPng(bytes)){"下载内容不是 PNG 角色卡"}
                        val role=Cards.parseRole(bytes).put("chubPath",entry.path).put("scriptsOn",false)
                        role.list("scripts").forEach { it.put("enabled",false) }
                        continuation.resume(ChubDownload(role,bytes))
                    } catch(e:Exception) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }
}
