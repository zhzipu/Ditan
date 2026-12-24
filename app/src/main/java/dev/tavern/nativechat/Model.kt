package dev.tavern.nativechat

import okio.ByteString.Companion.encodeUtf8
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object Model {
    val client = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(20,TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(5,TimeUnit.MINUTES).build()

    fun endpoint(base: String, api:CompletionApi=CompletionApi.CHAT): HttpUrl {
        val url = base.trim().trimEnd('/').toHttpUrlOrNull()
        require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty()
                && url.fragment == null && url.query == null) { "请输入 HTTPS 接口地址，不要附带参数或密钥" }
        val path = url.encodedPath.trimEnd('/')
        val suffix = CompletionApi.entries.firstOrNull { path.endsWith(it.suffix) }?.suffix.orEmpty()
        return url.newBuilder().encodedPath(path.removeSuffix(suffix) + api.suffix).build()
    }

    fun modelsUrl(base: String): HttpUrl {
        val target = endpoint(base)
        return target.newBuilder()
            .encodedPath(target.encodedPath.removeSuffix(CompletionApi.CHAT.suffix) + "/models").build()
    }

    private fun authorized(url:HttpUrl, key:String): Request.Builder {
        val req=Request.Builder().url(url)
        if(key.isNotBlank()) req.header("Authorization","Bearer "+key.trim().removePrefix("Bearer ").trim())
        return req
    }

    fun models(base:String, key:String, transport:OkHttpClient=client) = transport.newCall(authorized(modelsUrl(base),key).build())

    fun parseModels(raw:String):List<String> {
        val obj=JSONObject(raw)
        val records=obj.optJSONArray("data") ?: obj.optJSONArray("models")
            ?: error("接口未提供模型列表，请手动填写模型名")
        return (0 until records.length()).mapNotNull { i ->
            when(val m=records.opt(i)) {
                is String -> m
                is JSONObject -> m.str("id").ifBlank { m.str("name") }
                else -> null
            }
        }.filter { it.isNotBlank() }.distinct().sortedBy { it.lowercase() }
            .also { check(it.isNotEmpty()) { "没有可用模型，请检查密钥或手动输入" } }
    }

    private fun requireSuccess(code:Int) {
        check(code in 200..299) {
            when(code) {
                in 300..399 -> "接口要求重定向，请直接填写最终 HTTPS 地址"
                400,422 -> "接口拒绝了参数，请检查模型名、上下文和采样参数"
                401,403 -> "鉴权失败，请检查密钥和模型权限"
                404 -> "未找到接口或模型，请核对地址路径和模型名"
                429 -> "请求过多或额度不足"
                else -> "模型请求失败（HTTP ${code}）"
            }
        }
    }

    fun readModels(call:Call) = call.execute().use { response ->
        requireSuccess(response.code)
        parseModels(response.body?.string() ?: error("未返回模型列表"))
    }

    fun probe(base:String,model:String,key:String,transport:OkHttpClient=client,api:CompletionApi=CompletionApi.CHAT):Call {
        require(model.isNotBlank()) { "请先选择或填写模型" }
        val data=JSONObject().put("model",model.trim()).put("stream",false)
        api.putPrompt(data,JSONArray().put(JSONObject().put("role","user").put("content","Reply with OK only.")))
        if(api==CompletionApi.TEXT) data.put("max_tokens",8)
        return transport.newCall(authorized(endpoint(base,api),key)
            .post(data.toString().toRequestBody("application/json".toMediaType())).build())
    }

    fun request(config: JSONObject, key: String, rows: JSONArray, transport:OkHttpClient=client): Call {
        val api = CompletionApi.from(config)
        val body = api.putPrompt(JSONObject(),rows).put("model",config.getString("model"))
            .put("temperature",config.optDouble("temperature",0.8))
            .put("stream", config.optBoolean("stream", true))
        for (field in listOf("max_tokens","top_p","frequency_penalty","presence_penalty","stop")) {
            if (!config.isNull(field)) body.put(field,config.get(field))
        }
        for(k in listOf("top_k","min_p","top_a","repetition_penalty","seed","n")) {
            val default=when(k){"seed" -> -1.0;"repetition_penalty","n"->1.0;else->0.0}
            if(config.optDouble(k,default)!=default) body.put(k,config.get(k))
        }
        if(api==CompletionApi.CHAT) {
            for(k in listOf("reasoning_effort","verbosity")) if(config.str(k) !in listOf("","auto","default")) body.put(k,config.str(k))
            if(config.optBoolean("enable_web_search"))body.put("web_search_options",JSONObject())
        } else if(!body.has("max_tokens")) body.put("max_tokens",CompletionApi.defaultTextLimit)
        val bias=Tokens.bias(config)
        if(bias.length()>0)body.put("logit_bias",bias)
        val req = authorized(endpoint(config.getString("url"),api),key)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
        return transport.newCall(req.build())
    }

    fun part(raw: String): String {
        val obj = JSONObject(raw)
        check(!obj.has("error")) { "模型返回错误，请检查模型名和额度" }
        val first = obj.optJSONArray("choices")?.optJSONObject(0) ?: return ""
        return parseChoice(first)?.content.orEmpty()
    }

    data class Reply(val content:String,val reasoning:String)
    private fun parseChoice(choice:JSONObject):Reply? {
        val message=choice.optJSONObject("delta") ?: choice.optJSONObject("message")
        if(message==null && choice.isNull("text")) return null
        val thought=message?.let { it.str("reasoning_content").ifEmpty { it.str("reasoning") } }.orEmpty()
        return Reply(message?.str("content").orEmpty().ifEmpty { choice.str("text") },thought)
    }

    fun read(call:Call,update:(String)->Unit)=readAll(call,update).first().content
    fun readAll(call: Call, update: (String) -> Unit): List<Reply> = call.execute().use { response ->
        requireSuccess(response.code)
        val body = response.body ?: error("模型没有响应内容")
        val choices=sortedMapOf<Int,Pair<StringBuilder,StringBuilder>>()
        fun accept(data:String) {
            val root=JSONObject(data)
            check(!root.has("error")){"模型服务返回错误，请检查参数"}
            root.list("choices").forEachIndexed { i,choice ->
                val index=choice.optInt("index",i)
                require(index in 0..127)
                val part=parseChoice(choice) ?: return@forEachIndexed
                val (text,thought)=choices.getOrPut(index){StringBuilder() to StringBuilder()}
                text.append(part.content)
                thought.append(part.reasoning)
                check(text.length+thought.length<1048576){"回复过长"}
            }
        }
        if (body.contentType()?.subtype == "event-stream" ||
            body.source().rangeEquals(0,"data:".encodeUtf8())) {
            val stream = body.source()
            var previous = 0L
            while (true) {
                val line = stream.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val s = line.substring(5).trim()
                if (s == "[DONE]") break
                if (s.isBlank()) continue
                accept(s)
                if (System.nanoTime() - previous > 60_000_000L) {
                    update(choices[0]?.first?.toString().orEmpty())
                    previous = System.nanoTime()
                }
            }
        } else accept(body.string())
        choices.values.map {Reply(it.first.toString(),it.second.toString())}.filter { it.content.isNotBlank() }
            .also {check(it.isNotEmpty()){"未收到文本回复，请检查模型和接口类型"}}
    }
}
