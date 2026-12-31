package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject

// Keep each span tied to the complete source block and its original offset.
// Sentence boundaries never cut through a macro, link or executable content.
private val sentenceEnd by lazy { Regex("""(?:[.!?]+["'”’)]*(?=\s)|[。！？]+)\s*""") }

internal fun TranslationBlock.agentRanges():List<IntRange> = buildList {
    for(range in editableRanges()) {
        val text=source.substring(range)
        var start=0
        fun addText(end:Int) {
            val part=text.substring(start,end)
            val core=part.trim()
            if(core.any(Char::isLetter)) {
                val at=range.first+start+part.indexOf(core)
                add(at until at+core.length)
            }
            start=end
        }
        for(match in sentenceEnd.findAll(text))addText(match.range.last+1)
        addText(text.length)
    }
}

internal fun TranslationBlock.safeContext():String=editableRanges().joinToString(" ") { source.substring(it) }

// A missing required name or active markup is a hard failure. Quality heuristics
// only trigger one review. Short names and mixed-language prose are common.
internal fun segmentProblem(source:String,text:String?,names:Map<String,String>):String? {
    if(text==null || text.none(Char::isLetter) || text.length>source.length*8+80)return "Return prose without markup"
    return TranslationBlock("",source).problem(text,names)
}

private val number by lazy { Regex("""(?<![A-Za-z0-9])[0-9]{2,}(?![A-Za-z0-9])""") }
internal fun translationConcern(source:String,value:String,target:String):String? {
    if(source.length>=36 && source.count(Char::isLetter)>=20 && value.length*8<source.length)
        return "译文过短，可能有遗漏"
    if(target.startsWith("zh",true) && source.count { it in 'a'..'z' || it in 'A'..'Z' }>=18 &&
        source.none { it in '一'..'鿿' } && value.none { it in '一'..'鿿' } && source.count { it==' ' }>=3)
        return "可能保留了未翻译的原文"
    val numbers=number.findAll(source).map { it.value }.toList()
    if(numbers.isNotEmpty() && !number.findAll(value).map { it.value }.toSet().containsAll(numbers))
        return "请核对数字是否准确"
    return null
}

internal data class SegmentCount(val done:Int,val total:Int)
internal class SegmentUnit(val part:CardPart,val total:Int,var done:Int=0)

internal fun CardTranslationDraft.planProgress(fields:List<CardSection>,groups:List<List<TranslationBlock>>,name:String?) {
    units.clear()
    fun plan(part:CardPart,block:TranslationBlock) {
        val pieces=if(block in translations || block in prefixes || part==CardPart.NAME)listOf(block) else block.agentPieces()
        for(piece in pieces) {
            val size=piece.agentRanges().size
            if(size>0)units[piece]=SegmentUnit(part,size)
        }
    }
    if(name!=null)for(block in cardBlocks("角色名称",name))plan(CardPart.NAME,block)
    fields.forEachIndexed { i,field->groups[i].forEach { plan(field.part,it) } }
    counts=units.values.groupBy { it.part }.mapValues { (_,items)->SegmentCount(0,items.sumOf { it.total }) }
    updateProgress(units.keys)
}

internal fun CardTranslationDraft.updateProgress(blocks:Collection<TranslationBlock>) {
    if(units.isEmpty())return
    val next=counts.toMutableMap()
    for(block in blocks) {
        val unit=units[block] ?: continue
        val done=if(block in translations || unit.part==CardPart.NAME && title!=null)unit.total else fragments[block]?.size ?: 0
        val old=next.getValue(unit.part)
        next[unit.part]=old.copy(done=old.done+done-unit.done)
        unit.done=done
    }
    counts=next
}

internal fun CardTranslationDraft.progressJson():JSONObject {
    val parts=JSONObject()
    counts.forEach { (part,count)->parts.put(part.name,JSONObject().put("done",count.done).put("total",count.total)) }
    return JSONObject().put("parts",parts).put("remaining",counts.values.sumOf { it.total-it.done })
}

internal fun CardTranslationDraft.joinSegments(block:TranslationBlock,ranges:List<IntRange>):String? {
    val values=fragments[block] ?: return null
    if(ranges.indices.any { ranges[it].first !in values })return null
    val whole=buildString {
        var offset=0
        for(range in ranges) {
            append(block.source,offset,range.first)
            append(values.getValue(range.first))
            offset=range.last+1
        }
        append(block.source,offset,block.source.length)
    }
    val issue=block.problem(whole,requiredNames)
    fragments.remove(block)
    if(issue!=null)return issue
    translations[block]=whole
    failed.remove(block.label)
    return null
}

internal fun CardTranslationDraft.fragmentJson(allowed:Set<TranslationBlock>?=null)=JSONArray().also { rows->
    for((block,parts) in fragments)if((allowed==null || block in allowed) && block !in translations) {
        val values=JSONObject()
        parts.forEach { (offset,value)->values.put(offset.toString(),value) }
        rows.put(block.json().put("items",values))
    }
}

internal fun CardTranslationDraft.restoreFragments(saved:JSONObject,allowed:Set<TranslationBlock>?=null) {
    for(row in saved.list("fragments")) {
        val block=row.block()
        if(block in translations || allowed!=null && block !in allowed)continue
        val values=row.optJSONObject("items") ?: continue
        for(range in block.agentRanges()) {
            val text=cleanTranslation(values.opt(range.first.toString())) ?: continue
            if(segmentProblem(block.source.substring(range),text,requiredNames)==null)
                fragments.getOrPut(block){linkedMapOf()}[range.first]=text
        }
    }
}
