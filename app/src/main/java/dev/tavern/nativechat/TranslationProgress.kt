package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject

// A checkpoint from an older version may contain an untranslated name. Keep
// independently verified sections and retry just the invalid name.
internal fun CardTranslationDraft.checkName(target:String,source:String) {
    if(!target.startsWith("zh",true))return
    title=title?.takeIf { validCharacterName(target,source,it) }
    translations.entries.removeAll { (block,value)->block.isName && !validCharacterName(target,block.source,value) }
    for((block,parts) in fragments)if(block.isName) {
        val spans=block.agentRanges().associateBy { it.first }
        parts.entries.removeAll { (offset,value)->
            val range=spans[offset]
            range==null || !validCharacterName(target,block.source.substring(range),value)
        }
    }
    names[characterKey]?.let { if(!validCharacterName(target,source,it))names.remove(characterKey) }
}

internal fun CardTranslationDraft.pieceParents()=(translations.keys.asSequence()+prefixes.keys.asSequence()+fragments.keys.asSequence())
    .mapNotNull { it.label.substringBefore(" · 小段 · ", "").ifEmpty { null } }.toSet()

// Recovery and normal completion follow the same assembly path, even if a later
// request failed before the agent returned control to the caller.
private fun CardTranslationDraft.rejoin(block:TranslationBlock,glossary:Map<String,String>) {
    val pieces=block.agentPieces()
    if(pieces.size<2 || pieces.any { it !in translations })return
    val value=pieces.joinToString("") { translations.getValue(it) }
    val issue=block.problem(value,glossary)
    if(issue==null)translations[block]=value else failed[block.label]="${block.label} · $issue"
    pieces.forEach { translations.remove(it) }
}

// Only publish entire checkboxes. In particular, never mix a truncated passage into a
// greeting, or half a book into the role. Verified blocks remain available for retries.
internal fun CardTranslationDraft.assemble(card:JSONObject,selection:Set<CardPart>,requested:Set<CardPart> = selection):Set<CardPart> {
    characterKey=card.name().plainCardName()
    val parents=pieceParents()
    val done=linkedSetOf<CardPart>()
    if(CardPart.NAME in selection)title?.takeIf { it.isNotBlank() }?.let {
        card.profile().put("name",it)
        done.add(CardPart.NAME)
    }
    val groups=cardSections(card).filter { it.part in selection }.groupBy { it.part }
    for((part,fields) in groups) {
        // Newly learned terms must not invalidate a different, unchecked item.
        val glossary=if(part in requested)requiredNames else emptyMap()
        val values=fields.mapNotNull { field->
            val pieces=cardBlocks(field.title,field.text)
            for(block in pieces) {
                if(block !in translations && block.label in parents)rejoin(block,glossary)
                val value=translations[block] ?: continue
                if(value==block.source && !block.needsTranslation())continue
                val issue=block.problem(value,glossary) ?: continue
                translations.remove(block)
                failed[block.label]="${block.label} · $issue"
            }
            if(pieces.any { it !in translations })return@mapNotNull null
            val value=pieces.joinToString("") { translations.getValue(it) }
            if(pieces.size>1) {
                val issue=TranslationBlock(field.title,field.text).problem(value,emptyMap())
                if(issue!=null) {
                    pieces.forEach { translations.remove(it) }
                    failed[field.title]="${field.title} · $issue"
                    return@mapNotNull null
                }
            }
            value
        }
        if(values.size==fields.size) {
            fields.forEachIndexed { i,field->field.write(values[i]) }
            done.add(part)
        }
    }
    return done
}

internal const val TRANSLATION_STATE="cardTranslation"

internal fun JSONObject.pendingTranslation():Set<CardPart> {
    val items=optJSONObject(TRANSLATION_STATE)?.optJSONArray("pending") ?: return emptySet()
    val keys=(0 until items.length()).map { items.optString(it) }.toSet()
    return CardPart.entries.filterTo(linkedSetOf()) { it.name in keys }
}

private fun JSONObject.blocksFor(parts:Set<CardPart>)=buildSet {
    if(CardPart.NAME in parts)addAll(cardBlocks("角色名称",name()))
    for(field in cardSections(this@blocksFor))if(field.part in parts)addAll(cardBlocks(field.title,field.text))
}

private fun Set<TranslationBlock>.withSavedPieces(draft:CardTranslationDraft):Set<TranslationBlock> {
    val parents=draft.pieceParents()
    if(parents.isEmpty())return this
    return this+filter { it.label in parents }.flatMap { it.agentPieces() }
}

internal fun CardTranslationTask.reviewTerms():Map<String,String> {
    val source=cardSections(original).associateBy { it.title }
    val result=ready ?: return emptyMap()
    val glossary=draft.names-original.name().plainCardName()
    return buildMap {
        for(field in cardSections(result)) {
            if(field.part !in completed)continue
            val text=source[field.title]?.text ?: continue
            val block=TranslationBlock(field.title,text)
            val term=block.missingTermIn(field.text,glossary)
            val notes=mutableListOf<String>()
            if(term!=null)notes.add("请核对译名 · $term → ${glossary[term]}")
            if(draft.counts.isNotEmpty()) {
                val visible=block.safeContext()
                val output=TranslationBlock(field.title,field.text).safeContext()
                translationConcern(visible,output,options.target)?.let { notes.add(it) }
            }
            if(notes.isNotEmpty())put(field.title,notes.joinToString("。"))
        }
    }
}

internal fun CardTranslationTask.inherit(previous:CardTranslationTask) {
    val keep=previous.completed-requested
    val reuse=if(previous.options==options)keep+previous.remaining else keep
    val blocks=original.blocksFor(reuse).withSavedPieces(previous.draft)
    if(CardPart.NAME in keep)draft.title=previous.draft.title
    draft.translations.putAll(previous.draft.translations.filterKeys { it in blocks })
    draft.prefixes.putAll(previous.draft.prefixes.filterKeys { it in blocks })
    for((block,values) in previous.draft.fragments)if(block in blocks)draft.fragments[block]=values.toMutableMap()
    if(previous.options.target==options.target) {
        val selected=original.blocksFor(requested)
        draft.names.putAll(previous.draft.names.filterKeys { key->
            (requested==previous.remaining || selected.any { key in it.source }) &&
                !(CardPart.NAME in requested && key==original.name())
        })
    }
}

// Save the first pre-translation snapshot once. Subsequent saves only update the
// pending items and their checkpoints. Never include chats or credentials here.
internal fun CardTranslationTask.recordOn(role:JSONObject) {
    val originalCard=role.optJSONObject(TRANSLATION_STATE)?.optJSONObject("original") ?: original
    val state=JSONObject().put("original",originalCard).put("pending",JSONArray(remaining.map { it.name }))
    if(draft.counts.isNotEmpty() || role.optJSONObject(TRANSLATION_STATE)?.has("memory")==true)
        rememberApproved(role,state)
    if(remaining.isNotEmpty()) {
        val blocks=original.blocksFor(remaining).withSavedPieces(draft)
        val entries=JSONArray()
        for(block in blocks) {
            val prefix=draft.prefixes[block]
            val text=draft.translations[block] ?: prefix?.text ?: continue
            entries.put(block.json().put("value",text).put("offset",prefix?.offset))
        }
        state.put("blocks",entries).put("names",JSONObject(draft.names.toMap()))
            .put("fragments",draft.fragmentJson(blocks))
            .put("model",options.cacheKey).put("source",options.source).put("target",options.target)
    }
    role.put(TRANSLATION_STATE,state)
    if(CardPart.WORLD in completed)role.put("world",checkNotNull(ready).getJSONArray("world"))
}

internal fun CardTranslationTask.resumeSaved(role:JSONObject) {
    val state=role.optJSONObject(TRANSLATION_STATE) ?: return
    if(state.str("target")!=options.target || state.str("source")!=options.source)return
    val pending=role.pendingTranslation()
    val parentBlocks=original.blocksFor(pending)
    val blocks=if((state.list("blocks")+state.list("fragments")).any { " · 小段" in it.str("label") })
        parentBlocks+parentBlocks.flatMap { it.agentPieces() } else parentBlocks
    state.optJSONObject("names")?.let { names->
        val selected=original.blocksFor(requested)
        for(key in names.keys())if(key.isNotBlank() && selected.any { key in it.source })draft.names[key]=names.str(key)
    }
    if(state.str("model")!=options.cacheKey)return
    draft.characterKey=original.name().plainCardName()
    draft.restoreFragments(state,blocks)
    for(entry in state.list("blocks")) {
        val block=entry.block()
        if(block !in blocks)continue
        val offset=entry.optInt("offset")
        if(offset in 1 until block.source.length)draft.prefixes[block]=PassagePrefix(offset,entry.getString("value"))
        else if(offset==0)draft.translations[block]=entry.getString("value")
    }
}

internal fun JSONObject.restoreTranslation() {
    val original=getJSONObject(TRANSLATION_STATE).getJSONObject("original")
    put("profile",original.profile())
    put("world",original.getJSONArray("world"))
    remove(TRANSLATION_STATE)
}
