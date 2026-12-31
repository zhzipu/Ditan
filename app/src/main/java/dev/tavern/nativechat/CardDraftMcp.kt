package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal fun parseCardArguments(raw:String):JSONObject? {
    if(raw.length>65536)return null
    return try {
        val parser=JSONTokener(raw)
        val obj=parser.nextValue() as? JSONObject ?: return null
        if(parser.nextClean()!='\u0000')null else obj
    } catch(_:org.json.JSONException){ null }
}

internal data class AgentField(val block:TranslationBlock,val ranges:List<IntRange>)
internal data class AgentFeedback(val issue:String,val candidate:String?=null)
internal typealias AgentIssues=MutableMap<Pair<TranslationBlock,Int>,AgentFeedback>

// A session only grants access to the selected, visible prose. IDs expire when
// the pending set is refreshed. No tool writes to the library or creates a chat.
internal class CardDraftMcp(
    private val fields:Map<String,AgentField>,private val draft:CardTranslationDraft,
    private val issues:AgentIssues=mutableMapOf(),private val target:String="",
    private val context:(TranslationBlock)->String={""},
    private val progress:()->JSONObject={JSONObject()}
) {
    constructor(blocks:List<TranslationBlock>,draft:CardTranslationDraft):
        this(blocks.mapIndexed { i,b->"f$i" to AgentField(b,b.agentRanges()) }.toMap(),draft)

    companion object {
        const val VERSION="2025-11-25"
        private fun tool(name:String,description:String,properties:JSONObject=JSONObject(),vararg required:String)=
            JSONObject().put("name",name).put("description",description).put("inputSchema",JSONObject()
                .put("type","object").put("properties",properties).put("additionalProperties",false)
                .put("required",JSONArray(required.toList())))
        private val tools by lazy {
            val string=JSONObject().put("type","string")
            val field=JSONObject().put("field",string)
            val names=JSONObject().put("names",JSONObject().put("type","object").put("additionalProperties",string))
            val write=names.copyJson().put("field",string).put("texts",JSONObject().put("type","array")
                .put("items",string).put("minItems",1))
            JSONArray().put(tool("submit_translation","Submit one pending field in order.",write,"field","texts"))
                .put(tool("repair_translation","Replace only the listed rejected texts.",write,"field","texts"))
                .put(tool("get_context","Read surrounding prose for a field.",field,"field"))
                .put(tool("get_progress","Read selected task progress."))
                .put(tool("get_pending","List outstanding batch IDs."))
                .put(tool("get_glossary","Read relevant names."))
                .put(tool("add_glossary","Record terms present in accepted translations.",names,"names"))
                .put(tool("get_errors","Read batch validation errors."))
                .put(tool("validate_card","Check if selected work is complete."))
                .put(tool("finish_task","Check completion. Never applies edits."))
        }
    }

    private var initialized=false
    private var ready=false
    private val touched=mutableSetOf<String>()
    private val results=JSONArray()
    val hasQuery get()=results.length()>0
    val pending get()=fields.filterValues { (block,ranges)->
        block !in draft.translations && ranges.any { it.first !in draft.fragments[block].orEmpty() }
    }
    private fun glossary()=JSONObject(draft.names.filterKeys { key->
        fields.values.any { (block,ranges)->ranges.any { key in block.source.substring(it) } }
    })
    private fun errors()=JSONObject().also { all->
        for((id,field) in pending) {
            val errors=JSONObject()
            field.ranges.forEachIndexed { i,range->
                issues[field.block to range.first]?.let { feedback->
                    errors.put(i.toString(),JSONObject().put("issue",feedback.issue).put("draft",feedback.candidate))
                }
            }
            if(errors.length()>0)all.put(id,errors)
        }
    }
    fun input(sample:String,previous:JSONArray=JSONArray()):String {
        val items=JSONArray()
        val errors=errors()
        for((id,field) in pending) {
            val texts=field.ranges.map { field.block.source.substring(it) }
            items.put(JSONObject().put("field",id).put("section",field.block.label).put("texts",JSONArray(texts))
                .put("correction",errors.opt(id)))
        }
        return JSONObject().put("pending",items).put("glossary",glossary())
            .put("context",sample.takeIf { it.isNotBlank() })
            .put("tool_results",previous.takeIf { it.length()>0 }).toString()
    }
    fun replies()=results

    fun receive(request:JSONObject):JSONObject? {
        val id=request.opt("id")
        val response=JSONObject().put("jsonrpc","2.0").put("id",id ?: JSONObject.NULL)
        fun error(code:Int,message:String)=response.put("error",JSONObject().put("code",code).put("message",message))
        if(request.str("jsonrpc")!="2.0")return error(-32600,"Invalid request")
        val method=request.str("method")
        if(id==null) {
            if(method=="notifications/initialized" && initialized)ready=true
            return null
        }
        val params=request.optJSONObject("params")
        val result=when {
            method=="initialize" && !initialized->{
                initialized=true
                JSONObject().put("protocolVersion",VERSION)
                    .put("serverInfo",JSONObject().put("name","ditan-card-draft").put("version","2"))
                    .put("capabilities",JSONObject().put("tools",JSONObject()))
            }
            method=="ping"->JSONObject()
            !ready->return error(-32600,"Initialize first")
            method=="tools/list"->JSONObject().put("tools",tools)
            method=="tools/call"->{
                val name=params?.str("name") ?: return error(-32602,"Unknown tool")
                val args=params.optJSONObject("arguments") ?: return error(-32602,"Invalid arguments")
                var problem:String?=null
                val answer:Any=when(name) {
                    "submit_translation","repair_translation","fill_card_field"->{
                        problem=fill(args,name=="repair_translation")
                        problem ?: "Saved"
                    }
                    "add_glossary"->{
                        val terms=args.optJSONObject("names") ?: return error(-32602,"Missing names")
                        for(field in fields.values)learn(field,terms)
                        glossary()
                    }
                    "get_context"->{
                        val field=fields[args.str("field")] ?: return error(-32602,"Unknown field")
                        JSONObject().put("field",args.str("field")).put("prose",context(field.block))
                    }
                    "get_glossary"->glossary()
                    "get_progress"->progress()
                    "get_pending"->JSONArray(pending.keys.toList())
                    "get_errors"->errors()
                    "validate_card","finish_task"->{
                        val state=progress()
                        val done=pending.isEmpty() && state.optInt("remaining",0)==0 && draft.failed.isEmpty()
                        if(!done && name=="finish_task")problem="Unfinished work"
                        state.put("complete",done).put("errors",errors())
                    }
                    else->return error(-32602,"Unknown tool")
                }
                if(name !in setOf("submit_translation","repair_translation","fill_card_field") && results.length()<3)
                    results.put(JSONObject().put("tool",name).put("result",answer))
                JSONObject().put("isError",problem!=null).put("content",JSONArray().put(JSONObject()
                    .put("type","text").put("text",answer.toString())))
            }
            else->return error(-32601,"Unknown method")
        }
        return response.put("result",result)
    }

    private fun learn(field:AgentField,terms:JSONObject) {
        val block=field.block
        for(key in terms.keys()) {
            if(draft.names.size>=48)break
            val term=cleanTranslation(terms.opt(key)) ?: continue
            if(key.length !in 2..80 || term.length>80 || key in draft.names || key.isBlank() ||
                structure.containsMatchIn(key))continue
            if(field.ranges.any { span->
                key in block.source.substring(span) &&
                    term in (draft.fragments[block]?.get(span.first) ?: draft.translations[block].orEmpty())
            })draft.names[key]=term
        }
    }

    private fun fill(args:JSONObject,repair:Boolean):String? {
        val id=args.opt("field") as? String ?: return "Missing field id"
        val field=fields[id] ?: return "Unknown field"
        val (block,spans)=field
        if(block in draft.translations || id in touched)return "Already submitted"
        if(repair && spans.none { (block to it.first) in issues })return "No repair requested"
        if(args.keys().asSequence().any { it !in setOf("field","texts","names") })return "Unexpected argument"
        val texts=args.optJSONArray("texts") ?: return "Missing texts"
        if(args.has("names") && args.optJSONObject("names")==null)return "Expected a names object"
        // A count mismatch cannot be aligned safely. Individual bad strings in
        // an aligned list do not invalidate their siblings.
        if(texts.length()!=spans.size || spans.isEmpty()) {
            for(span in spans)issues[block to span.first]=AgentFeedback("Return exactly one translation per input")
            return "Expected "+spans.size+" texts"
        }
        val values=draft.fragments.getOrPut(block){linkedMapOf()}
        var problem:String?=null
        for((i,span) in spans.withIndex()) {
            if(span.first in values)continue
            val key=block to span.first
            val source=block.source.substring(span)
            val text=cleanTranslation(texts.opt(i))
            val error=segmentProblem(source,text,draft.requiredNames)
                ?: if(block.isName && text!=null && !validCharacterName(target,source,text))CHINESE_NAME_REQUIRED else null
            if(error!=null || text==null) {
                problem=error ?: "Missing text"
                issues[key]=AgentFeedback(problem)
                continue
            }
            val concern=translationConcern(source,text,target)
            if(concern!=null && issues[key]?.candidate==null) {
                problem=concern
                issues[key]=AgentFeedback(concern,text)
                continue
            }
            values[span.first]=text
            issues.remove(key)
        }
        args.optJSONObject("names")?.let { learn(field,it) }
        if(values.isEmpty())draft.fragments.remove(block)
        else {
            touched.add(id)
            val joint=draft.joinSegments(block,block.agentRanges())
            if(joint!=null) {
                for(span in spans)issues[block to span.first]=AgentFeedback(joint)
                problem=joint
            }
            draft.updateProgress(listOf(block))
            draft.checkpoint(block)
        }
        return problem
    }
}

// Adapt the local MCP server's tool schema and responses to Chat Completions.
internal class CardDraftClient(private val server:CardDraftMcp) {
    private var sequence=0
    private fun message(method:String)=JSONObject().put("jsonrpc","2.0").put("method",method)
    private fun request(method:String,params:JSONObject=JSONObject()):JSONObject {
        val response=checkNotNull(server.receive(message(method).put("id",++sequence).put("params",params)))
        check(response.getInt("id")==sequence)
        return response
    }

    fun connect():JSONArray {
        val init=request("initialize",JSONObject().put("protocolVersion",CardDraftMcp.VERSION)
            .put("clientInfo",JSONObject().put("name","ditan-agent").put("version","1")).put("capabilities",JSONObject()))
        check(init.getJSONObject("result").str("protocolVersion")==CardDraftMcp.VERSION)
        server.receive(message("notifications/initialized"))
        val tools=request("tools/list").getJSONObject("result").list("tools")
        return JSONArray(tools.map { tool->
            val fn=JSONObject().put("name",tool.str("name")).put("description",tool.str("description"))
                .put("parameters",tool.getJSONObject("inputSchema"))
            JSONObject().put("type","function").put("function",fn)
        })
    }

    fun submit(call:JSONObject):Boolean {
        if(call.str("type")!="function")return false
        val fn=call.optJSONObject("function") ?: return false
        val raw=fn.opt("arguments") as? String ?: return false
        val args=parseCardArguments(raw) ?: return false
        val response=request("tools/call",JSONObject().put("name",fn.str("name")).put("arguments",args))
        val result=response.optJSONObject("result") ?: return false
        return !result.optBoolean("isError")
    }
}
