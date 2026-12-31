package dev.tavern.nativechat

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.EOFException
import java.io.InterruptedIOException

internal class CardFillAgent(private val options:TranslationOptions,
    private val invoke:suspend (messages:JSONArray,tools:JSONArray,emit:(JSONObject)->Unit)->Unit) {
    private var unsupported=false
    private var sequence=0
    private var width=4

    suspend fun fill(blocks:List<TranslationBlock>,sample:String,draft:CardTranslationDraft) {
        if(unsupported)return
        val todo=blocks.distinct().filter { it !in draft.translations && it !in draft.prefixes && it.needsTranslation() }
        var start=0
        while(start<todo.size && !unsupported) {
            currentCoroutineContext().ensureActive()
            val from=start
            var length=0
            while(start<todo.size && start-from<width) {
                val size=todo[start].source.length
                if(start>from && length+size>AGENT_LIMIT)break
                length+=size
                start++
            }
            val group=todo.subList(from,start)
            val ranges=group.associateWith { it.agentRanges() }
            for((block,spans) in ranges) {
                if(spans.isEmpty())draft.translations[block]=block.source
                else draft.fragments[block]?.let { saved->
                    for(range in spans) {
                        val value=saved[range.first] ?: continue
                        if(segmentProblem(block.source.substring(range),value,draft.requiredNames)!=null)saved.remove(range.first)
                    }
                    draft.joinSegments(block,spans)
                }
            }
            fun context(block:TranslationBlock):String {
                val index=todo.indexOf(block)
                return listOfNotNull(todo.getOrNull(index-1)?.safeContext()?.takeLast(180),
                    block.safeContext().take(480),todo.getOrNull(index+1)?.safeContext()?.take(180)).joinToString("\n")
            }
            runGroup(ranges,sample,draft,::context)
            if(group.any { it !in draft.translations })draft.report("未填完的项目转为普通翻译")
        }
    }

    private suspend fun runGroup(ranges:Map<TranslationBlock,List<IntRange>>,sample:String,
        draft:CardTranslationDraft,context:(TranslationBlock)->String) {
        val issues:AgentIssues=mutableMapOf()
        val attempts=mutableMapOf<Pair<TranslationBlock,Int>,Int>()
        var previous=JSONArray()
        var queries=0
        var stalled=0
        var spanLimit=8
        var networkRetries=0
        var queryPrefix:String?=null
        val job=currentCoroutineContext()
        fun count()=ranges.entries.sumOf { (block,spans)->
            if(block in draft.translations)spans.size else draft.fragments[block]?.size ?: 0
        }
        while(!unsupported) {
            job.ensureActive()
            val fields=linkedMapOf<String,AgentField>()
            val prefix=queryPrefix ?: ((++sequence).toString(36)+".")
            queryPrefix=null
            for((block,spans) in ranges) {
                if(block in draft.translations)continue
                val pending=spans.filter { it.first !in draft.fragments[block].orEmpty() &&
                    (attempts[block to it.first] ?: 0)<3 }
                for(chunk in pending.chunked(spanLimit)) {
                    if(fields.size>=width)break
                    fields[prefix+fields.size]=AgentField(block,chunk)
                }
            }
            if(fields.isEmpty())break
            val first=fields.values.first().block
            val before=count()
            fun report() {
                draft.updateProgress(ranges.keys)
                draft.report("Agent · "+first.label+" · 已校验 "+count()+"/"+ranges.values.sumOf { it.size }+" 片段")
            }
            report()
            val server=CardDraftMcp(fields,draft,issues,options.target,context) { draft.progressJson() }
            val client=CardDraftClient(server)
            val tools=client.connect()
            val messages=JSONArray().put(JSONObject().put("role","system").put("content",CardTranslationSkill.agent(options)))
                .put(JSONObject().put("role","user").put("content",server.input(sample,previous)))
            var received=0
            var truncated=false
            try {
                invoke(messages,tools) { call->
                    job.ensureActive()
                    if(++received<=fields.size*2+3) {
                        client.submit(call)
                        report()
                    }
                }
            } catch(e:Exception) {
                job.ensureActive()
                when {
                    e is Model.ResponseError && e.quota->throw e
                    e is Model.ResponseError && e.contextLimit->truncated=true
                    e is Model.ResponseError && e.code in setOf(400,422)->unsupported=true
                    e is InterruptedIOException && count()==before->unsupported=true
                    e is EOFException || e is JSONException || e is InterruptedIOException->truncated=true
                    else->{
                        val delay=reconnectDelay(e,++networkRetries) ?: throw e
                        if(server.pending.isEmpty())continue
                        draft.retries++
                        draft.report("Agent 等待重连 · $networkRetries/$MAX_RECONNECTS")
                        draft.wait(delay)
                        continue // Build a fresh request excluding already committed calls.
                    }
                }
            }
            if(unsupported)break
            networkRetries=0
            previous=JSONArray()
            if(received==0 && !truncated) { unsupported=true;break }
            if(server.pending.isEmpty()) {
                width=minOf(4,width+1)
                stalled=0
                continue
            }
            if(server.hasQuery && count()==before && queries++<2) {
                // A read-only turn keeps the exact same IDs. After a write the
                // next batch gets new IDs and no stale pending/error results.
                previous=server.replies()
                queryPrefix=prefix
                continue
            }
            for((block,spans) in server.pending.values)for(span in spans) {
                val key=block to span.first
                if(key in issues || count()==before)attempts[key]=(attempts[key] ?: 0)+1
            }
            if(count()==before || truncated) {
                width=maxOf(1,width/2)
                spanLimit=if(++stalled>=2)1 else (fields.values.maxOf { it.ranges.size }+1)/2
                draft.retries++
                draft.report("Agent 正在缩小批次，仅修复待译片段")
                if(stalled>=3) {
                    // Do not repeat the same unusable tool protocol for every
                    // later entry of a large book.
                    if(count()==0)unsupported=true
                    break
                }
            } else stalled=0
        }
    }
}
