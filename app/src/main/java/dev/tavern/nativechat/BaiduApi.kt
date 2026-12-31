package dev.tavern.nativechat

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

// Stored separately from task snapshots and cache keys.
internal class BaiduCredentials(val appId:String="",val encrypted:String="",
    private val decrypt:(String)->String=Vault::decrypt) {
    val configured get()=appId.isNotBlank() && encrypted.isNotBlank()
    fun signature(query:String,salt:String):String {
        if(!configured)throw TranslationFailure("请在翻译设置中填写百度 APP ID 和密钥。")
        val key=try { decrypt(encrypted) } catch(_:Exception) {
            throw TranslationFailure("无法读取百度密钥，请重新填写。")
        }
        // Sign raw UTF-8 before JSON escaping, as required by product/133.
        return (appId+query+salt+key).encodeUtf8().md5().hex()
    }
}

private val baiduCodes=mapOf(
    "en" to "en","ja" to "jp","ko" to "kor","fr" to "fra","de" to "de","es" to "spa",
    "ru" to "ru","pt" to "pt","it" to "it","ar" to "ara","th" to "th","vi" to "vie",
    "id" to "id","in" to "id","ms" to "may","nl" to "nl","pl" to "pl","tr" to "tr",
    "sv" to "swe","el" to "el","hu" to "hu","cs" to "cs","da" to "dan","fi" to "fin",
    "ro" to "rom","bg" to "bul","hi" to "hi","uk" to "ukr","he" to "heb","iw" to "heb",
    "fa" to "per","bn" to "ben","ta" to "tam","km" to "hkm","my" to "bur","lo" to "lao",
    "no" to "nor","nb" to "nob","sk" to "sk","sl" to "slo","hr" to "hrv","sr" to "srp",
    "ur" to "urd","tl" to "tgl","ca" to "cat","et" to "est","lv" to "lav","lt" to "lit"
)

internal fun baiduLanguage(tag:String):String? {
    val locale=Locale.forLanguageTag(tag)
    return when(locale.language) {
        "zh"->if(locale.script=="Hant" || locale.script.isEmpty() && locale.country in setOf("HK","MO","TW"))"cht" else "zh"
        else->baiduCodes[locale.language]
    }
}

private const val ENDPOINT="https://fanyi-api.baidu.com/ait/api/aiTextTranslate"
internal const val BAIDU_LIMIT=1800
internal class Misaligned:TranslationFailure("百度返回的译文与原文分段不符，已保留原文。")

private fun baiduError(code:Int):Exception {
    val hint=when(code) {
        52001,52002->return Model.ResponseError(503,"百度翻译暂时不可用（$code）")
        54003,54005,59004->return Model.ResponseError(429,"百度翻译请求频繁（$code）",3000L)
        52003,58002->"请检查 APP ID 并确认已开通大模型文本翻译服务"
        53001->"请求参数格式不正确，请检查应用版本"
        54001->"签名错误，请核对 APP ID 和密钥"
        54004->"余额不足，请检查额度"
        58000,58003->"当前网络地址受限，请检查百度控制台"
        58001->"不支持该语言组合，请更换语言或检查服务版本"
        90107->"认证未通过或尚未生效"
        20003->"服务拒绝翻译该段内容"
        59002,59003->"文本或指令过长"
        else->"请求未成功，请检查百度翻译设置"
    }
    return TranslationFailure("百度翻译（$code）· $hint")
}

// Accept either several rows or a single row with several matching lines.
internal fun readBaidu(raw:String,lines:List<String>):List<String> {
    val response=try { JSONObject(raw) } catch(_:JSONException) { throw TranslationFailure("百度翻译返回了无法解析的响应。") }
    if(response.has("error_code")) {
        val code=response.optInt("error_code",-1)
        if(code!=52000 && code!=0)throw baiduError(code)
    }
    val rows=response.optJSONArray("trans_result") ?: throw TranslationFailure("百度翻译未返回译文，请检查服务设置。")
    val result=mutableListOf<String>()
    for(i in 0 until rows.length()) {
        val row=rows.optJSONObject(i) ?: throw Misaligned()
        val src=(row.opt("src") as? String)?.lines() ?: throw Misaligned()
        val dst=(row.opt("dst") as? String)?.lines() ?: throw Misaligned()
        if(src.size!=dst.size)throw Misaligned()
        for(j in src.indices) {
            if(src[j]!=lines.getOrNull(result.size) || dst[j].isBlank())throw Misaligned()
            result.add(dst[j])
        }
    }
    if(result.size!=lines.size)throw Misaligned()
    return result
}

// https://fanyi-api.baidu.com/product/133
internal class BaiduApi(private val options:TranslationOptions,private val http:OkHttpClient,
    private val credentials:BaiduCredentials) {
    companion object {
        // Share request pacing between tag, preview and background card jobs.
        private val gate=Mutex()
        private val random=SecureRandom()
        private var lastStart=0L
    }

    suspend fun send(lines:List<String>,rules:String):List<String> = withContext(Dispatchers.IO) {
        val from=if(options.source.isBlank())"auto" else baiduLanguage(options.source)
        val to=baiduLanguage(options.target)
        if(from==null || to==null)throw TranslationFailure("百度翻译不支持当前语言，请在翻译设置中重新选择。")
        val q=lines.joinToString("\n")
        require(q.length in 1..BAIDU_LIMIT)
        // The JSON endpoint reads an unsigned integer (53001 for a JSON string).
        // Use the same decimal digits in the signature and the numeric wire value.
        val salt=random.nextInt(2_000_000_000)+100_000_000
        val body=JSONObject().put("appid",credentials.appId).put("from",from).put("to",to)
            .put("model_type",options.engine.baiduModel).put("q",q)
            .put("salt",salt).put("sign",credentials.signature(q,salt.toString()))
        if(options.engine==TranslationEngine.BAIDU_LLM)body.put("reference",rules)
        val request=Request.Builder().url(ENDPOINT)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        val call=http.newCall(request)
        call.timeout().timeout(90,TimeUnit.SECONDS)
        gate.withLock {
            if(lastStart!=0L)delay(1050L-(System.nanoTime()-lastStart)/1_000_000)
            lastStart=System.nanoTime()
        }
        suspendCancellableCoroutine { continuation->
            continuation.invokeOnCancellation { call.cancel() }
            continuation.resumeWith(runCatching {
                call.execute().use { response->
                    if(!response.isSuccessful)throw Model.ResponseError(response.code,"百度翻译请求失败")
                    readBaidu(response.body?.string().orEmpty(),lines)
                }
            })
        }
    }
}
