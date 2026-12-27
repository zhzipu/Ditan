package dev.tavern.nativechat

import com.knuddels.jtokkit.Encodings
import com.knuddels.jtokkit.api.EncodingType
import org.json.JSONArray
import org.json.JSONObject

object Tokens {
    private val registry by lazy { Encodings.newLazyEncodingRegistry() }
    private fun encoding(model:String)=registry.getEncoding(
        if(model.lowercase().startsWith("gpt-4o") || model.startsWith("gpt-5") || model.startsWith("gpt-4.1"))
            EncodingType.O200K_BASE else EncodingType.CL100K_BASE)

    private val worldCache=object:LinkedHashMap<Pair<String,String>,Int>(256,0.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<Pair<String,String>,Int>)=size>512
    }
    @Synchronized fun worldSize(text:String,model:String):Int {
        val key=model to text
        if(text.length<=4096) worldCache[key]?.let{return it}
        val count=try{encoding(model).countTokensOrdinary(text+"\n")}catch(_:Exception){text.encodeToByteArray().size/2+1}
        if(text.length<=4096)worldCache[key]=count
        return count
    }

    fun budget(out:JSONObject,cfg:JSONObject,character:String="") {
        val max=cfg.optInt("openai_max_context")
        val textApi=CompletionApi.from(cfg)==CompletionApi.TEXT
        val reserve=cfg.optInt("max_tokens",if(textApi) CompletionApi.defaultTextLimit else 0)
        val rows=out.list("prompt")
        val history=out.optJSONArray("historyIndices") ?: JSONArray()
        val capacity=max-reserve
        var approx=false
        fun count(text:String)=try { encoding(cfg.str("model")).countTokensOrdinary(text) }
            catch(_:Exception){approx=true;text.encodeToByteArray().size/2+1}
        val tokens=rows.map { count(it.str("content"))+4 }
        val counts=JSONObject()
        fun add(id:String,n:Int){counts.put(id,n+counts.optInt(id))}
        for(part in out.list("trace")) {
            val index=part.getInt("index")
            val text=rows[index].str("content")
            val offset=part.optInt("offset")
            val length=part.optInt("chars")
            val size=if(length==text.length)tokens[index] else count(text.substring(offset,offset+length))+(if(offset==0)4 else 0)
            add(part.str("id"),size)
        }
        val mode=PromptProcessing.mode(cfg)
        val indices=(0 until history.length()).map(history::getInt)
        fun positions(name:String)=out.optJSONArray(name)?.let { a->(0 until a.length()).map(a::getInt) }.orEmpty()
        val pinned=positions("pinnedIndices").toSet()
        val recall=positions("recallIndices")
        // Lose optional excerpts first. Keep the latest turn even when a pin is very long.
        val droppable=recall+indices.dropLast(1).filterNot { it in pinned }+pinned.filterNot { it==indices.lastOrNull() }
        fun prepare(drop:Int):Pair<List<JSONObject>,Int> {
            val skipped=droppable.take(drop).toHashSet()
            val selected=rows.filterIndexed {i,_->i !in skipped}
            val processed=PromptProcessing.process(selected,mode,cfg.str("user"),character)
            if(textApi) return processed to count(CompletionApi.textPrompt(processed))
            val size=if(processed===selected) tokens.sum()-skipped.sumOf { tokens[it] }
                else processed.sumOf {count(it.str("content"))+4}
            return processed to size+3
        }
        // Trim only complete history messages, then count the final wire format.
        var trimmed=0
        var result=prepare(0)
        if(max>0 && result.second>capacity && droppable.isNotEmpty()) {
            var low=1
            var high=droppable.size
            while(low<high) {
                val mid=(low+high)/2
                if(prepare(mid).second>capacity)low=mid+1 else high=mid
            }
            trimmed=low
            result=prepare(trimmed)
        }
        val skipped=droppable.take(trimmed).toSet()
        for(i in indices)if(i !in skipped)add("chatHistory",tokens[i])
        val recalled=recall.count { it !in skipped }
        val omitted=pinned.count { it in skipped }
        if(omitted>0)out.put("notice",listOf(out.str("notice"),"上下文不足，已略过 $omitted 条永久记忆").filter(String::isNotEmpty).joinToString("\n"))
        out.put("recalled",recalled).put("pinned",pinned.size-omitted)
        out.put("tokenCounts",counts)
        out.put("prompt",JSONArray(result.first)).put("tokenCount",result.second)
            .put("trimmed",indices.count { it in skipped }).put("estimate",approx).put("overBudget",max>0 && result.second>capacity)
            .put("budget",capacity)
    }

    fun bias(cfg:JSONObject):JSONObject {
        val map=cfg.optJSONObject("logit_bias")?.copyJson() ?: JSONObject()
        for(row in cfg.list("_bias")){
            val text=row.str("text")
            if(text.isEmpty()) continue
            val ids=if(text.startsWith("[") && text.endsWith("]")){
                val a=JSONArray(text)
                IntArray(a.length()){a.getInt(it)}
            } else encoding(cfg.str("model")).encodeOrdinary(text).toArray()
            ids.forEach {id->require(id>=0){"Token ID 不能为负数"};map.put(id.toString(),row.optDouble("value",0.0).coerceIn(-100.0,100.0))}
        }
        return map
    }
}
