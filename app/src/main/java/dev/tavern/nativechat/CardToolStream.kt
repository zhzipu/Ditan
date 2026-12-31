package dev.tavern.nativechat

import okhttp3.ResponseBody
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONException
import org.json.JSONObject
import java.io.EOFException

// Chat Completions interleaves deltas by tool index. Only a complete argument
// object can invoke a tool. A cut-off call never invalidates a completed sibling.
internal class CardToolStream(private val emit:(JSONObject)->Unit) {
    private class Call {
        var id=""
        var name=""
        var type=""
        val arguments=StringBuilder()
        var delivered=false
    }
    private val calls=mutableMapOf<Int,Call>()
    private var finished=false
    private var interrupted=false

    private fun accept(frame:String) {
        val root=JSONObject(frame)
        if(root.has("error"))throw TranslationFailure("模型服务返回错误，请检查参数或额度。")
        val choice=root.list("choices").firstOrNull { it.optInt("index",0)==0 } ?: return
        val reason=choice.str("finish_reason")
        if(reason=="content_filter")throw TranslationFailure("接口拒绝返回译文，原卡已保留。")
        if(reason.isNotEmpty())finished=true
        if(reason in setOf("length","max_tokens","error","aborted","insufficient_system_resource"))interrupted=true
        val message=choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: return
        message.list("tool_calls").forEachIndexed { position,part->
            val index=part.optInt("index",position)
            if(index !in 0..31)throw JSONException("Invalid call index")
            val call=calls.getOrPut(index){Call()}
            if(call.delivered)return@forEachIndexed
            val id=part.str("id")
            if(id.isNotEmpty()) {
                if(call.id.isNotEmpty() && call.id!=id)throw JSONException("Conflicting tool id")
                call.id=id
            }
            if(part.has("type"))call.type=part.str("type")
            if(call.type!="" && call.type!="function")throw JSONException("Invalid tool type")
            val fn=part.optJSONObject("function") ?: return@forEachIndexed
            val name=fn.str("name")
            if(name.isNotEmpty() && name!=call.name)call.name+=name
            if(!fn.isNull("arguments"))call.arguments.append(fn.opt("arguments") as? String ?: throw JSONException("Invalid arguments"))
            if(call.name.length>128 || call.arguments.length>65536)throw JSONException("Tool response too long")
            if(call.name.isBlank() || call.arguments.lastOrNull { !it.isWhitespace() }!='}')return@forEachIndexed
            val raw=call.arguments.toString()
            if(parseCardArguments(raw)==null)return@forEachIndexed
            call.delivered=true
            emit(JSONObject().put("type","function").put("id",call.id)
                .put("function",JSONObject().put("name",call.name).put("arguments",raw)))
        }
    }

    fun read(body:ResponseBody) {
        val source=body.source()
        if(body.contentType()?.subtype!="event-stream" && !source.rangeEquals(0,"data:".encodeUtf8())) {
            if(source.request(4L*1024*1024))throw JSONException("Response too long")
            accept(body.string())
        } else {
            var bytes=0L
            while(!finished && !source.exhausted()) {
                val line=source.readUtf8LineStrict(1024L*1024)
                bytes+=line.length
                if(bytes>4L*1024*1024)throw JSONException("Stream too long")
                if(!line.startsWith("data:"))continue
                val data=line.substring(5).trim()
                if(data=="[DONE]"){ finished=true;break }
                if(data.isNotEmpty())accept(data)
            }
            if(!finished)throw EOFException("Incomplete tool stream")
        }
        if(interrupted || calls.values.any { !it.delivered })throw EOFException("Incomplete tool call")
    }
}
