package dev.tavern.nativechat

import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.core.content.edit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

internal val LocalChubLabels=staticCompositionLocalOf<ChubLabels> { error("Missing tag dictionary") }

internal class ChubLabels(private val cache:SharedPreferences,private val translateBatch:suspend (List<String>)->String) {
    private val lock=Mutex()
    private val names=mutableStateMapOf<String,String>().apply {
        cache.all.forEach { (key,value)->if(value is String)put(key,value) }
    }
    var status by mutableStateOf("")
        private set

    fun display(tag:String)=common[tag.lowercase()] ?: names[tag.lowercase()] ?: tag

    fun original(input:String):String {
        val text=input.trim().removePrefix("#").trim()
        if(!chinese.containsMatchIn(text))return text
        return common.entries.find { it.value==text }?.key ?: names.entries.find { it.value==text }?.key ?: text
    }

    suspend fun translate(tags:List<String>) {
        lock.withLock {
            val pending=tags.distinctBy { it.lowercase() }.filter {
                it.isNotBlank() && it.any(Char::isLetter) && !chinese.containsMatchIn(it) &&
                    it.lowercase() !in common && it.lowercase() !in names
            }
            if(pending.isEmpty())return
            status="正在翻译标签…"
            var failed=false
            try {
                for(batch in pending.chunked(40)) {
                    currentCoroutineContext().ensureActive()
                    // A page switch may cancel the next batch. Cache the reply already paid for.
                    val raw=withContext(NonCancellable){translateBatch(batch)}
                    val json=JSONObject(raw.substring(raw.indexOf('{'),raw.lastIndexOf('}')+1))
                    cache.edit {
                        batch.forEachIndexed { index,tag->
                            val value=(json.opt(index.toString()) as? String)?.trim().orEmpty()
                            if(value.length in 1..48 && chinese.containsMatchIn(value) && value.none(Char::isISOControl)) {
                                names[tag.lowercase()]=value
                                putString(tag.lowercase(),value)
                            } else failed=true
                        }
                    }
                }
            } catch(e:CancellationException){throw e}
            catch(_:Exception){failed=true}
            finally { status=if(failed)"部分标签未能翻译，已保留原文。请检查翻译设置或刷新重试。" else "" }
        }
    }

    companion object {
        private val chinese=Regex("[一-鿿]")
        private val common="""
            female=女性|male=男性|human=人类|oc=原创角色|original character=原创角色|roleplay=角色扮演|rpg=角色扮演游戏
            fantasy=奇幻|romance=恋爱|love=爱情|scenario=情景|adventure=冒险|slice of life=日常|drama=剧情|comedy=喜剧
            anime=动漫|game=游戏|video game=电子游戏|action=动作|mystery=悬疑|horror=恐怖|sci-fi=科幻|magic=魔法
            sfw=全年龄|nsfw=成人向|nsfl=重口味|anypov=任意视角|malepov=男性视角|fempov=女性视角|multiple=多角色
            english=英语|chinese=中文|japanese=日语|korean=韩语|spanish=西班牙语|russian=俄语|non-human=非人类
            dominant=主导|submissive=顺从|switch=可攻可受|cute=可爱|shy=害羞|friend=朋友|family=家庭|roommate=室友
            girlfriend=女友|boyfriend=男友|wife=妻子|husband=丈夫|sister=姐妹|brother=兄弟|mother=母亲|father=父亲
            helpers=辅助工具|meta=元设定|simulator=模拟器|assistant=助手|ai=人工智能|bot=机器人|school=校园
            historical=历史|modern=现代|isekai=异世界|medieval=中世纪|monster=怪物|elf=精灵|vampire=吸血鬼
            demon=恶魔|angel=天使|furry=兽人|wholesome=温馨|fluff=甜文|angst=虐心|slowburn=慢热|yandere=病娇
            tsundere=傲娇|tomboy=假小子|village=村庄|ocean=海洋|journey=旅程|dark=黑暗|villain=反派|hero=英雄
        """.trimIndent().split('|','\n').associate { it.substringBefore('=') to it.substringAfter('=') }

        suspend fun request(settings:JSONObject,transport:OkHttpClient,tags:List<String>,model:String):String {
            val config=JSONObject().put("url",settings.str("url")).put("model",model.ifBlank { settings.str("model") })
                .put("api",CompletionApi.from(settings).id).put("stream",false).put("temperature",0).put("max_tokens",2048)
            val secret=settings.str("secret")
            val data=JSONObject()
            tags.forEachIndexed { i,name->data.put(i.toString(),name) }
            val rows=JSONArray()
                .put(JSONObject().put("role","system").put("content",CardTranslationSkill.tags))
                .put(JSONObject().put("role","user").put("content",data.toString()))
            return withContext(Dispatchers.IO) {
                val call=Model.request(config,Vault.decrypt(secret),rows,transport)
                call.timeout().timeout(35,java.util.concurrent.TimeUnit.SECONDS)
                Model.read(call){}
            }
        }
    }
}
