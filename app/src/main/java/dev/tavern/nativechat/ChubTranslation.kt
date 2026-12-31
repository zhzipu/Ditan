package dev.tavern.nativechat

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale
import java.util.concurrent.TimeUnit

internal enum class TranslationScope(val title:String) {
    BROWSER("浏览器翻译设置"), CARD("整卡翻译设置")
}

internal enum class TranslationEngine(val label:String,val baiduModel:String="") {
    MODEL("兼容接口"), BAIDU_LLM("百度大模型翻译","llm"), BAIDU_NMT("百度机器翻译","nmt");

    companion object {
        fun read(value:String?)=entries.firstOrNull { it.name==value } ?: MODEL
    }
}

internal data class TranslationOptions(
    val enabled:Boolean=false,val model:String="",val source:String="",val target:String="",
    val engine:TranslationEngine=TranslationEngine.MODEL
):java.io.Serializable {
    val baidu get()=engine!=TranslationEngine.MODEL
    val cacheKey get()=if(baidu)"baidu:aiTextTranslate:"+engine.baiduModel else model
    fun resolved(settings:JSONObject,locale:Locale)=copy(
        model=if(baidu)engine.label else model.trim().ifEmpty { settings.str("model") },
        target=target.ifEmpty { locale.toLanguageTag() }
    )
    fun save(prefs:SharedPreferences)=prefs.edit {
        putBoolean("enabled",enabled)
        putString("model",model.trim())
        putString("source",source)
        putString("target",target)
        putString("engine",engine.name)
    }
    companion object {
        fun load(prefs:SharedPreferences)=TranslationOptions(prefs.getBoolean("enabled",false),
            prefs.getString("model","").orEmpty(),prefs.getString("source","").orEmpty(),prefs.getString("target","").orEmpty(),
            TranslationEngine.read(prefs.getString("engine",null)))
    }
}

internal enum class CardPart(val key:String,val label:String,val section:String=label) {
    NAME("name","角色名称"),
    GREETING("first_mes","开场白"),
    ALTERNATES("alternate_greetings","备用开场白"),
    DESCRIPTION("description","角色描述","角色设定"),
    PERSONALITY("personality","性格"),
    SCENARIO("scenario","场景"),
    EXAMPLES("mes_example","对话示例","示例对话"),
    NOTES("creator_notes","作者说明"),
    SYSTEM("system_prompt","系统提示词"),
    HISTORY("post_history_instructions","历史记录后指令"),
    DEPTH("depth_prompt","深度提示词"),
    WORLD("world","世界书")
}

internal data class CardSection(val part:CardPart,val title:String,val text:String,val write:(String)->Unit)

// Only the profile and embedded lore are editable here. Never copy chats or executable extensions.
internal fun translationSource(role:JSONObject,profile:JSONObject=role.profile()):JSONObject =
    JSONObject().put("profile",profile).put("world",role.optJSONArray("world") ?: JSONArray()).copyJson()

internal fun cardSections(role:JSONObject):List<CardSection> = buildList {
    fun field(part:CardPart,data:JSONObject?,key:String=part.key,title:String=part.section) {
        val value=data?.opt(key) as? String ?: return
        if(value.isNotBlank())add(CardSection(part,title,value){data.put(key,it)})
    }
    val p=role.profile()
    for(part in CardPart.entries)when(part) {
        CardPart.NAME->Unit // Translated separately to seed the glossary.
        CardPart.ALTERNATES->p.optJSONArray(part.key)?.let { greetings->
            for(i in 0 until greetings.length()) {
                val value=greetings.opt(i) as? String ?: continue
                if(value.isNotBlank())add(CardSection(part,"备选开场白 ${i+1}",value){greetings.put(i,it)})
            }
        }
        CardPart.DEPTH->field(part,p.optJSONObject(part.key),"prompt")
        CardPart.WORLD->role.list(part.key).forEachIndexed { i,row->
            field(part,row,"comment","世界书 ${i+1} · 标题")
            field(part,row,"name","世界书 ${i+1} · 名称")
            field(part,row,"content","世界书 ${i+1} · 内容")
        }
        else->field(part,p)
    }
}

internal fun availableCardParts(role:JSONObject):Set<CardPart> =
    cardSections(role).mapTo(linkedSetOf(CardPart.NAME)) { it.part }

internal open class TranslationFailure(val hint:String):Exception(hint)

// Never display raw exception text, response bodies, URLs or fragments of the card.
internal fun translationMessage(error:Exception):String=when(error) {
    is TranslationFailure->error.hint
    is Model.ResponseError->"HTTP ${error.code} · ${error.message}"
    is java.net.SocketTimeoutException,is java.io.InterruptedIOException->"翻译请求超时，请重试或换用响应更快的模型。"
    is java.net.UnknownHostException->"无法解析翻译接口地址，请检查网络和接口地址。"
    is javax.net.ssl.SSLException->"无法与翻译接口建立安全连接，请检查接口地址。"
    is java.io.IOException->"翻译请求中断，请检查网络后重试。"
    is JSONException->"接口响应无法解析，请检查模型和接口类型。"
    is java.security.GeneralSecurityException->"无法读取已保存的密钥，请重新设置密钥。"
    is android.database.sqlite.SQLiteException->"无法读取本地译文缓存，请检查设备存储空间。"
    else->"处理角色卡时出错，请重试。"
}

// The listing isolates these spans before translation. Full cards use them for validation only.
// Android ICU requires escaped literal closing braces. Compile on first use so a pattern
// error can be handled by the translation UI instead of breaking file initialization.
internal val structure by lazy { Regex(
    """(?is)<(script|style|pre|code)\b[^>]*>.*?</\1\s*>|<!--.*?-->|<[%?].*?[%?]>""" +
    """|```.*?(?:```|\z)|`[^`\r\n]*`""" +
    """|\{\{|\$\{[^{}]*\}|\{[\w.:-]+\}|<(?:"[^"]*"|'[^']*'|[^'"><]++)*+>""" +
    """|(?:https?://|data:|asset://|www\.)[^\s<>"'`\])]+|\]\([^\r\n]*?\)|&(?:#\d+|#x[\da-f]+|[a-z]+);""" +
    """|\\.|\$\d+|\p{So}|!(?=\[)|[\r\n\t{}\[\]<>*_#`~|\\^=【】「」『』《》〈〉〔〕]| {2,}"""
) }
private val letter by lazy { Regex("""\p{L}""") }
private val borders by lazy { Regex("""^[^\p{L}\p{N}]+|[^\p{L}\p{M}\p{N}]+$""") }
private val macroBoundary by lazy { Regex("""\{\{|\}\}""") }
internal fun String.plainCardName()=replace(borders,"")
internal fun endMacro(text:String,from:Int):Int {
    var depth=1
    for(part in macroBoundary.findAll(text,from)) {
        depth+=if(part.value=="{{")1 else -1
        if(depth==0)return part.range.last+1
    }
    return text.length
}

// Keep even indentation, line endings, decorative punctuation and whitespace outside the text segments.
private class TranslationText(val source:String) {
    private val pieces=mutableListOf<Pair<String,Boolean>>()
    val prose get()=pieces.filter { it.second }.map { it.first }
    fun render(translations:Map<String,String>)=buildString {
        for((part,active) in pieces)append(if(active)translations.getValue(part) else part)
    }
    private fun literal(value:String) { if(value.isNotEmpty())pieces.add(value to false) }
    private fun text(value:String) {
        if(!letter.containsMatchIn(value)){literal(value);return}
        val core=value.replace(borders,"")
        val start=value.indexOf(core)
        literal(value.take(start))
        var offset=0
        while(offset<core.length) {
            var end=minOf(offset+1400,core.length)
            if(end<core.length) {
                val space=core.lastIndexOf(' ',end)
                if(space>offset+800)end=space
                if(core[end-1].isHighSurrogate())end--
            }
            val part=core.substring(offset,end)
            pieces.add(part to letter.containsMatchIn(part))
            offset=end
            while(offset<core.length && core[offset]==' '){literal(" ");offset++}
        }
        literal(value.substring(start+core.length))
    }
    init {
        var offset=0
        while(offset<source.length) {
            val m=structure.find(source,offset) ?: break
            text(source.substring(offset,m.range.first))
            offset=m.range.last+1
            val token=m.value
            when {
                token=="{{" -> {
                    offset=endMacro(source,offset)
                    literal(source.substring(m.range.first,offset))
                }
                token.startsWith("```html",true) && token.endsWith("```") -> {
                    literal(token.take(7))
                    pieces.addAll(TranslationText(token.substring(7,token.length-3)).pieces)
                    literal("```")
                }
                else -> literal(token)
            }
        }
        text(source.substring(offset))
    }
}

private val spacing by lazy { Regex("""[ \t\r\n]+""") }

internal fun cleanTranslation(raw:Any?):String? {
    if(raw !is String)return null
    val text=raw.trim().replace(spacing," ")
    if(text.isEmpty() || text.any(Char::isISOControl))return null
    // The input tokenizer isolates these marks for layout. They are also normal punctuation
    // in Chinese and Japanese output. Active markup, templates and links stay forbidden.
    if(structure.findAll(text).any { it.value.length!=1 || it.value[0] !in "「」『』《》〈〉【】〔〕" })return null
    return text
}

private data class TranslationReply(val texts:List<String?>,val names:JSONObject?,val problem:String)

private const val BAD_JSON="模型返回的 JSON 不完整或无法解析"
private const val NO_JSON="模型没有返回 JSON 译文"
private fun parseTranslation(raw:String,count:Int):TranslationReply {
    fun invalid(problem:String)=TranslationReply(List(count){null},null,problem)
    val answer=raw.trim().let { if(it.startsWith("<think>"))it.substringAfter("</think>").trim() else it }
    val start=answer.indexOfAny(charArrayOf('{','['))
    if(start<0)return invalid(NO_JSON)
    val root=try { JSONTokener(answer.substring(start)).nextValue() }
        catch(_:JSONException){return invalid(BAD_JSON)}
    val obj=root as? JSONObject
    val values=obj?.opt("texts") ?: obj?.opt("translations") ?: root
    val parts=when(values) {
        is JSONObject->{
            val indices=values.keys().asSequence().mapNotNull { it.toIntOrNull() }.toList()
            if(indices.isEmpty() || indices.any { it !in 0 until count })return invalid("译文编号与原文不匹配")
            List(count){values.opt(it.toString())}
        }
        is JSONArray->{
            if(values.length()!=count)return invalid("译文数组长度与原文不匹配")
            List(count){values.opt(it)}
        }
        else->return invalid("模型没有返回可识别的译文列表")
    }
    return TranslationReply(parts.map { it as? String },obj?.optJSONObject("names"),"模型漏译了部分内容")
}

private class BlockFailure(message:String):TranslationFailure(message)
private class OutputLimit:Exception()
private const val OUTPUT_LIMIT="模型输出已达到长度上限"
private const val PASSAGE_LENGTH=800

private fun parsePassage(raw:String,source:String):TranslationReply {
    val answer=raw.trim().let {
        if(it.startsWith("<think>") && !source.trimStart().startsWith("<think>"))it.substringAfter("</think>","").trim() else it
    }
    val marker="\n---NAMES---"
    val split=if(marker in source)-1 else answer.lastIndexOf(marker)
    val text=if(split<0)answer else answer.take(split)
    val terms=JSONObject()
    if(split>=0)answer.substring(split+marker.length).lineSequence().take(50).forEach { line->
        if(" = " in line)terms.put(line.substringBefore(" = ").trim(),line.substringAfter(" = ").trim())
    }
    return TranslationReply(listOf(text),terms,"模型没有返回正文")
}

internal class ChubTranslator(val options:TranslationOptions,
    private val streaming:(suspend (String,String,(String)->Unit)->String)?=null,
    private val agent:CardFillAgent?=null,
    private val baidu:BaiduTranslation?=null,
    private val complete:suspend (system:String,input:String)->String) {
    val usesAgent get()=agent!=null

    private suspend fun ask(parts:List<TranslationBlock>,names:Map<String,String>,sample:String,
        corrections:Map<TranslationBlock,String>,passage:Boolean,draft:CardTranslationDraft?):TranslationReply {
        val card=parts.first().label.isNotEmpty()
        val system=CardTranslationSkill.prompt(options,card,passage,corrections.isNotEmpty())
        val part=if(passage)parts.single() else null
        fun section(block:TranslationBlock)=if(block.insideHtmlFence)block.label+"（接续 HTML 代码块）" else block.label
        fun indexed(field:(TranslationBlock)->String)=JSONObject().also { obj->
            parts.forEachIndexed { i,block->obj.put(i.toString(),field(block)) }
        }
        fun userMessage(prefix:PassagePrefix?):String {
            if(part!=null)return buildString {
                appendLine("Section "+section(part))
                if(names.isNotEmpty()) {
                    appendLine("Glossary")
                    names.forEach { (key,value)->appendLine("$key = $value") }
                }
                corrections[part]?.let { appendLine("Correction $it") }
                if(prefix!=null) {
                    appendLine("Previous translation for context only. Do not repeat it.")
                    appendLine(prefix.text.takeLast(240))
                }
                appendLine("---SOURCE---")
                append(part.source.substring(prefix?.offset ?: 0))
            }
            val input=JSONObject().put("texts",indexed { it.source })
            val titleIds=parts.indices.filter { parts[it].previewTitle }
            if(titleIds.isNotEmpty())input.put("titleIds",JSONArray(titleIds))
            if(card)input.put("sections",indexed(::section)).put("glossary",JSONObject(names.toMap()))
            if(sample.isNotBlank())input.put("context",sample)
            if(corrections.isNotEmpty())input.put("corrections",indexed { corrections.getValue(it) })
            return input.toString()
        }
        var attempt=0
        while(true) {
            currentCoroutineContext().ensureActive()
            val prefix=if(part==null)null else draft?.prefixes?.get(part)
            val input=userMessage(prefix)
            var lastWrite=0L
            var received=""
            fun record(text:String,force:Boolean=false) {
                received=text
                if(draft==null || text.isEmpty())return
                val now=System.nanoTime()
                if(!force && lastWrite!=0L && now-lastWrite<500_000_000L)return
                lastWrite=now
                draft.report("正在翻译${parts.first().label} · 已接收 ${text.length} 字符")
                if(part==null)return
                val raw=prefix?.text.orEmpty()+text
                val valid=part.completedPrefix(raw,draft.requiredNames) ?: return
                if(valid.offset>(draft.prefixes[part]?.offset ?: 0)) {
                    draft.prefixes[part]=valid
                    draft.save(true)
                }
            }
            try {
                val raw=if(card && streaming!=null)streaming.invoke(system,input){ record(it) }
                    else complete(system,input)
                if(part==null)return parseTranslation(raw,parts.size)
                val reply=parsePassage(raw,part.source)
                if(prefix==null)return reply
                val tail=part.copy(source=part.source.drop(prefix.offset))
                val value=reply.texts.firstOrNull()?.takeIf { it.isNotBlank() }?.let(tail::restoreLayout)
                return reply.copy(texts=listOf(value?.let { prefix.text+it }))
            } catch(e:CancellationException){throw e}
            catch(e:Exception) {
                currentCoroutineContext().ensureActive()
                if(draft==null)throw e
                if(e is Model.ResponseError && e.contextLimit)throw OutputLimit()
                if(e is OutputLimit || e is java.io.IOException)record(received,true)
                val advanced=part!=null && (draft.prefixes[part]?.offset ?: 0)>(prefix?.offset ?: 0)
                if(streaming!=null && !advanced && e is java.io.InterruptedIOException &&
                    part!=null && part.source.length>=400 && corrections.isEmpty()) {
                    draft.report("长段落超时，拆成小段后重试")
                    throw OutputLimit()
                }
                val ms=if(e is OutputLimit && advanced && attempt<MAX_RECONNECTS)0L
                    else reconnectDelay(e,attempt+1) ?: throw e
                attempt++
                draft.retries++
                draft.report(if(advanced)"从已校验的段落继续 · $attempt/$MAX_RECONNECTS"
                    else "等待重连 · $attempt/$MAX_RECONNECTS")
                draft.save(true)
                if(ms>0)draft.wait(ms)
            }
        }
    }

    private suspend fun requestParts(parts:List<TranslationBlock>,translated:MutableMap<TranslationBlock,String>,
        names:MutableMap<String,String>,sample:String,corrections:Map<TranslationBlock,String> = emptyMap(),
        plain:Boolean=false,draft:CardTranslationDraft?=null):Map<TranslationBlock,String> {
        currentCoroutineContext().ensureActive()
        val card=parts.first().label.isNotEmpty()
        val reply=try { ask(parts,names,sample,corrections,plain,draft) }
            catch(_:OutputLimit){ TranslationReply(List(parts.size){null},null,OUTPUT_LIMIT) }
        val failed=linkedMapOf<TranslationBlock,String>()
        parts.forEachIndexed { i,part->
            val raw=reply.texts[i]
            if(raw.isNullOrBlank())failed[part]=reply.problem
            else if(card) {
                val value=part.restoreLayout(raw)
                if(value==null)failed[part]="换行或空行数量不一致，请按原文逐行翻译"
                else {
                    val error=part.problem(value,draft?.requiredNames ?: names)
                        ?: if(part.isName && !validCharacterName(options.target,part.source,value))CHINESE_NAME_REQUIRED else null
                    if(error==null)translated[part]=value else failed[part]=error
                }
            } else {
                val value=cleanTranslation(raw)
                if(value==null)failed[part]="译文插入了原文没有的格式标记"
                else if(part.previewTitle && corrections.isEmpty() && !validCharacterName(options.target,part.source,value))
                    failed[part]=CHINESE_NAME_REQUIRED
                else translated[part]=value
            }
        }
        if(draft!=null)for(part in parts) {
            if(failed[part]!=OUTPUT_LIMIT)draft.prefixes.remove(part)
            if(part in translated)draft.failed.remove(part.label)
        }
        val cast=reply.names
        if(card && cast!=null && failed.size<parts.size)for(key in cast.keys()) {
            val value=cleanTranslation(cast.opt(key)) ?: continue
            if(names.size<48 && key.length in 2..80 && value.length<=80 && key !in names &&
                key.isNotBlank() && !structure.containsMatchIn(key) &&
                (sample.contains(key) || parts.any { it.source.contains(key) && translated[it]?.contains(value)==true }))names[key]=value
        }
        if(failed.isNotEmpty() && draft!=null)draft.save(false)
        if(corrections.isNotEmpty() && failed.isNotEmpty()) {
            val (part,error)=failed.entries.first()
            throw BlockFailure(listOf(part.label,error).filter(String::isNotEmpty).joinToString(" · "))
        }
        return failed
    }

    private suspend fun translate(blocks:List<TranslationBlock>,names:MutableMap<String,String> = linkedMapOf(),sample:String="",
        translated:MutableMap<TranslationBlock,String> = mutableMapOf(),progress:(String)->Unit={},draft:CardTranslationDraft?=null) {
        if(baidu!=null) {
            baidu.translate(blocks,translated,draft,progress,options)
            return
        }
        if(draft==null || sample.isNotEmpty()) {
            translateBatch(blocks,names,sample,translated,progress,draft)
            return
        }
        val saved=draft.pieceParents()
        val work=blocks.filterNot(translated::containsKey).flatMap { block->
            if(block in draft.prefixes || (agent==null && block.label !in saved))
                listOf(block)
            else block.agentPieces()
        }
        translateBatch(work,names,sample,translated,progress,draft)
    }

    // When tools stop halfway through a block, the ordinary translator may
    // only see gaps. Keep complete siblings even if the fallback also fails.
    private suspend fun fillGaps(block:TranslationBlock,draft:CardTranslationDraft) {
        val ranges=block.agentRanges()
        val saved=draft.fragments.getValue(block)
        val missing=ranges.filterNot { it.first in saved }
        for(batch in missing.chunked(8)) {
            draft.report("补译"+block.label+" · 剩余 "+(ranges.size-saved.size)+" 片段")
            val pieces=batch.map { block.copy(label=block.label+" · 片段 "+it.first,
                source=block.source.substring(it),insideHtmlFence=false) }
            val values=mutableMapOf<TranslationBlock,String>()
            val failed=requestParts(pieces,values,draft.names,"",plain=pieces.size==1,draft=draft)
            for((i,piece) in pieces.withIndex()) {
                val text=cleanTranslation(values[piece])
                val issue=failed[piece] ?: segmentProblem(piece.source,text,draft.requiredNames)
                if(issue==null && text!=null)saved[batch[i].first]=text
                else draft.failed[block.label]=block.label+" · "+(issue ?: "片段未完成")
                draft.prefixes.remove(piece)
            }
            draft.updateProgress(listOf(block))
            draft.save(false)
        }
        draft.joinSegments(block,ranges)?.let { draft.failed[block.label]=block.label+" · "+it }
        draft.save(false)
    }

    private suspend fun translateBatch(blocks:List<TranslationBlock>,names:MutableMap<String,String>,sample:String,
        translated:MutableMap<TranslationBlock,String>,progress:(String)->Unit,draft:CardTranslationDraft?) {
        if(draft!=null)agent?.fill(blocks,sample,draft)
        if(draft!=null)for(block in blocks)if(block in draft.fragments && block !in translated)fillGaps(block,draft)
        val parts=blocks.distinct().filterNot { it in translated || draft?.fragments?.containsKey(it)==true }
        for(block in parts)if(!block.needsTranslation())translated[block]=block.source
        fun TranslationBlock.isPassage()=label.isNotEmpty() && sample.isEmpty() &&
            (source.length>=PASSAGE_LENGTH || partOfLongSection)
        val pending=parts.filterNot(translated::containsKey)
        var offset=0
        while(offset<pending.size) {
            val from=offset
            var size=0
            val plain=pending[from].isPassage()
            val budget=if(agent!=null && draft!=null)AGENT_LIMIT else BLOCK_LIMIT
            while(offset<pending.size && offset-from<32 && (offset==from || size+pending[offset].source.length<=budget)) {
                if(offset>from && (plain || pending[offset].isPassage()))break
                size+=pending[offset++].source.length
            }
            check(offset>from)
            val group=pending.subList(from,offset)
            progress("正在翻译${group.first().label} · ${from+1}/${pending.size}")
            val single=group.singleOrNull()
            try {
                val failed=requestParts(group,translated,names,sample,plain=plain,draft=draft)
                if(failed.isNotEmpty()) {
                    progress("正在修正${failed.keys.first().label}…")
                    if(single!=null && single.label.isNotEmpty() && sample.isEmpty() &&
                        failed[single]==OUTPUT_LIMIT && single.source.length>=400) {
                        val prefix=draft?.prefixes?.get(single)
                        val remaining=single.source.drop(prefix?.offset ?: 0)
                        val pieces=cardBlocks(single.label,remaining,maxOf(200,(remaining.length+1)/2),single.insideHtmlFence)
                        for(piece in pieces) {
                            if(!piece.needsTranslation())translated[piece]=piece.source
                            else if(piece !in translated)requestParts(listOf(piece),translated,names,"",mapOf(piece to OUTPUT_LIMIT),true,draft)
                        }
                        val whole=prefix?.text.orEmpty()+pieces.joinToString("") { translated.getValue(it) }
                        single.problem(whole,draft?.requiredNames ?: names)?.let { error->
                            pieces.forEach { translated.remove(it) }
                            draft?.prefixes?.remove(single)
                            throw BlockFailure("${single.label} · $error")
                        }
                        translated[single]=whole
                        draft?.prefixes?.remove(single)
                    } else {
                        val limit=if(failed.size==group.size)(group.size+1)/2 else failed.size
                        for(retry in failed.keys.chunked(limit)) {
                            val fallback=retry.size==1 && retry.first().label.isNotEmpty() && sample.isEmpty() &&
                                failed.getValue(retry.first()) in setOf(BAD_JSON,NO_JSON,OUTPUT_LIMIT)
                            try {
                                requestParts(retry,translated,names,if(OUTPUT_LIMIT in failed.values)"" else sample,
                                    failed,plain || fallback,draft)
                            } catch(e:BlockFailure) {
                                if(draft==null || sample.isNotEmpty())throw e
                                for(block in retry)if(block !in translated)draft.failed[block.label]=e.hint
                            }
                        }
                    }
                }
            } catch(e:BlockFailure) {
                if(draft==null || sample.isNotEmpty())throw e
                for(block in group)if(block !in translated)draft.failed[block.label]=e.hint
            }
            draft?.updateProgress(group)
            draft?.save?.invoke(false)
        }
    }

    internal suspend fun previews(values:List<String>,listing:Boolean=false):List<String> {
        val documents=values.map { TranslationText(it) }
        val titles=if(listing)documents.filterIndexed { i,_->i%2==0 }.flatMap { it.prose }.toSet() else emptySet()
        val translated=mutableMapOf<TranslationBlock,String>()
        translate(documents.flatMap { it.prose }.distinct().map { TranslationBlock("",it,previewTitle=it in titles) },translated=translated)
        val results=translated.mapKeys { it.key.source }
        return documents.map { it.render(results) }
    }

    suspend fun listing(rows:List<ChubEntry>,cache:ChubPreviewCache?=null,onMiss:()->Unit={},
        update:(ChubEntry,ChubEntry)->Unit) {
        val generation=cache?.generation
        val hits=cache?.lookup(options,rows).orEmpty()
        if(cache?.generation!=generation)return
        val pending=rows.filter { entry->
            val hit=hits[entry.path]
            if(hit?.title!=null && hit.description!=null) {
                update(entry,entry.copy(title=hit.title,description=hit.description))
                false
            } else true
        }
        if(pending.isNotEmpty())onMiss()
        var unresolved=0
        for(group in pending.chunked(6)) {
            if(cache?.generation!=generation)return
            val output=previews(group.flatMap { entry->
                val hit=hits[entry.path]
                listOf(if(hit?.title==null)entry.title else "",if(hit?.description==null)entry.description else "")
            },listing=true)
            val batch=linkedMapOf<ChubEntry,ChubEntry>()
            group.forEachIndexed { index,entry->
                val hit=hits[entry.path]
                val title=hit?.title ?: output[index*2]
                if(validCharacterName(options.target,entry.title,title))
                    batch[entry]=entry.copy(title=title,description=hit?.description ?: output[index*2+1])
                else unresolved++
            }
            if(cache!=null && generation!=null)cache.store(options,batch,generation)
            if(cache?.generation!=generation)return
            batch.forEach { (entry,preview)->update(entry,preview) }
        }
        if(unresolved>0)throw TranslationFailure("${unresolved} 张卡的姓名未译成中文，已保留原文。")
    }

    suspend fun card(original:JSONObject,cachedName:String?=null,
        draft:CardTranslationDraft=CardTranslationDraft(),selection:Set<CardPart> = CardPart.entries.toSet(),
        progress:(String)->Unit):JSONObject {
        val role=translationSource(original)
        val fields=cardSections(role).filter { it.part in selection }
        val translateName=CardPart.NAME in selection
        if(!translateName && fields.isEmpty())throw TranslationFailure("请至少选择一项翻译内容。")
        val names=draft.names
        val name=role.name()
        draft.characterKey=name.plainCardName()
        val cached=cachedName?.takeIf { validCharacterName(options.target,name,it) }
        if(translateName)draft.checkName(options.target,name)
        if((baidu!=null || agent!=null) && !translateName)draft.useOriginalName()
        val translated=draft.translations
        draft.report=progress
        draft.failed.clear()
        val groups=fields.map { cardBlocks(it.title,it.text) }
        if(agent!=null && (draft.memory.isEmpty() || translateName && draft.title==null && cached==null))
            draft.planProgress(fields,groups,name.takeIf { translateName })
        val title=if(!translateName)name else draft.title ?: cached ?: run {
            val blocks=cardBlocks("角色名称",name,if(baidu!=null)BAIDU_LIMIT else BLOCK_LIMIT)
            val contextParts=setOf(CardPart.DESCRIPTION,CardPart.GREETING,CardPart.PERSONALITY)
            val context=if(baidu!=null)"" else fields.asSequence().filter { it.part in contextParts }
                .map { field->
                    val sample=field.text.take(600)
                    val prose=if(agent==null)sample else TranslationBlock(field.title,field.text).safeContext().take(600)
                    field.title+"\n"+prose
                }.joinToString("\n\n")
            translate(blocks,names,context,translated,progress,draft)
            if(blocks.any { it !in translated })throw TranslationFailure(draft.failed.values.firstOrNull() ?: "角色名称翻译失败")
            blocks.joinToString("") { translated.getValue(it) }
        }
        if(translateName) {
            if(!validCharacterName(options.target,name,title))throw TranslationFailure(CHINESE_NAME_REQUIRED)
            draft.title=title
            draft.updateProgress(cardBlocks("角色名称",name))
        }
        val plainName=draft.characterKey
        val plainTitle=title.plainCardName()
        if((translateName || (plainName !in names && fields.any { plainName in it.text })) &&
            plainName.length in 1..120 && plainTitle.length in 1..120 && !structure.containsMatchIn(plainName) &&
            !structure.containsMatchIn(plainTitle))names[plainName]=plainTitle
        if(agent!=null && draft.memory.isNotEmpty()) {
            draft.reuseApproved(title)
            draft.planProgress(fields,groups,name.takeIf { translateName })
        }
        draft.save(false)
        translate(groups.flatten(),names,translated=translated,progress=progress,draft=draft)
        draft.updateProgress(draft.units.keys)
        progress("正在检查译名和格式…")
        val completed=draft.assemble(role,selection)
        if(draft.failed.isNotEmpty()) {
            draft.save(false)
            throw TranslationFailure(draft.failed.values.first()+"（共 ${draft.failed.size} 段待修正）")
        }
        if(!completed.containsAll(selection.intersect(availableCardParts(role))))throw TranslationFailure("仍有内容未翻译完成。")
        return role
    }

    companion object {
        fun create(options:TranslationOptions,settings:JSONObject,transport:OkHttpClient,useAgent:Boolean=false,
            credentials:BaiduCredentials=BaiduCredentials()):ChubTranslator {
            if(options.baidu)return ChubTranslator(options,baidu=BaiduTranslation(options,transport,credentials)) {
                _,_->error("百度翻译不使用对话接口")
            }
            val config=JSONObject().put("url",settings.str("url")).put("model",options.model)
                .put("api",CompletionApi.from(settings).id).put("stream",false).put("temperature",0).put("max_tokens",4096)
            val secret=settings.str("secret")
            suspend fun <T> send(rows:JSONArray,stream:Boolean,tools:JSONArray?,read:(okhttp3.Call)->T):T {
                if(options.model.isBlank())throw TranslationFailure("还没选择翻译模型，请在翻译设置中选择模型。")
                return withContext(Dispatchers.IO) {
                    val key=Vault.decrypt(secret)
                    val call=try { Model.request(config.copyJson().put("stream",stream),key,rows,transport,tools) }
                        catch(_:IllegalArgumentException){throw TranslationFailure("翻译接口地址或参数无效，请检查兼容接口设置。")}
                    call.timeout().timeout(120,TimeUnit.SECONDS)
                    suspendCancellableCoroutine { continuation->
                        continuation.invokeOnCancellation { call.cancel() }
                        continuation.resumeWith(runCatching {
                            try { read(call) }
                            catch(e:Model.ResponseError){throw e}
                            catch(_:IllegalStateException){throw TranslationFailure("接口没有返回可用的译文，请检查模型和接口类型。")}
                        })
                    }
                }
            }
            suspend fun request(system:String,input:String,update:((String)->Unit)?):String {
                val rows=JSONArray().put(JSONObject().put("role","system").put("content",system))
                    .put(JSONObject().put("role","user").put("content",input))
                return send(rows,update!=null,null) { call->
                    Model.readAll(call,onFinish={reason->
                        when(reason) {
                            "length","max_tokens"->throw OutputLimit()
                            "content_filter"->throw TranslationFailure("接口拒绝返回译文，原卡已保留。")
                        }
                    },strictStream=update!=null){update?.invoke(it)}.first().content
                }
            }
            val agent=if(useAgent && CompletionApi.from(config)==CompletionApi.CHAT)CardFillAgent(options) { messages,tools,emit->
                send(messages,true,tools) { call->Model.readToolCalls(call,emit) }
            } else null
            return ChubTranslator(options,streaming={system,input,update->request(system,input,update)},agent=agent) {
                system,input->request(system,input,null)
            }
        }
    }
}
