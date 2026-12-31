package dev.tavern.nativechat

import okio.ByteString.Companion.encodeUtf8
import org.json.JSONArray
import org.json.JSONObject

// Approved translations already live in the role alongside its restore snapshot.
// Store only fingerprints and translated block boundaries. Clearing the translation
// or deleting the role automatically removes its memory as well.
private fun fingerprint(vararg values:String)=JSONArray(values.toList()).toString().encodeUtf8().sha256().hex()
private fun TranslationOptions.memoryKey()=fingerprint("agent-1",cacheKey,source,target)

private fun JSONObject.memoryFields():List<CardSection> =
    listOf(CardSection(CardPart.NAME,"角色名称",name()){})+cardSections(this)

internal fun CardTranslationTask.rememberApproved(role:JSONObject,state:JSONObject) {
    val scope=options.memoryKey()
    val old=role.optJSONObject(TRANSLATION_STATE)?.optJSONObject("memory")
    val memory=if(old?.str("scope")==scope)old.copyJson() else JSONObject().put("scope",scope)
    val approved=checkNotNull(ready)
    // A changed title changes the context of every section.
    if(memory.str("title")!=approved.name() || !memory.has("fields"))memory.put("fields",JSONObject())
    memory.put("title",approved.name())
    val records=memory.getJSONObject("fields")
    val before=state.getJSONObject("original").memoryFields().associateBy { it.title }
    val after=approved.memoryFields().associateBy { it.title }
    for(field in original.memoryFields()) {
        if(field.part !in completed)continue
        records.remove(field.title)
        if(draft.counts.isEmpty() || before[field.title]?.text!=field.text)continue
        val value=after[field.title]?.text ?: continue
        val blocks=cardBlocks(field.title,field.text)
        val ends=JSONArray()
        var offset=0
        for(block in blocks) {
            val text=if(blocks.size==1)value else draft.translations[block] ?: break
            if(!value.startsWith(text,offset))break
            offset+=text.length
            ends.put(offset)
        }
        if(offset==value.length && ends.length()==blocks.size)
            records.put(field.title,JSONObject().put("ends",ends).put("hash",fingerprint(field.text,value)))
    }
    if(records.length()>0)state.put("memory",memory)
}

internal fun CardTranslationTask.readApproved(role:JSONObject,library:List<JSONObject>) {
    val path=role.str("chubPath")
    val id=role.str("sourceRoleId").ifBlank { role.str("id") }
    val scope=options.memoryKey()
    val wanted=original.memoryFields().filter { it.part in requested }.associateBy { it.title }
    val conflicts=mutableSetOf<String>()
    val found=mutableMapOf<String,Pair<String,Map<TranslationBlock,String>>>()
    for(other in library) {
        val same=if(path.isNotEmpty())path==other.str("chubPath") else
            id.isNotEmpty() && id==other.str("sourceRoleId").ifBlank { other.str("id") }
        if(!same)continue
        val state=other.optJSONObject(TRANSLATION_STATE) ?: continue
        val memory=state.optJSONObject("memory") ?: continue
        if(memory.str("scope")!=scope || memory.str("title")!=other.name())continue
        val before=state.optJSONObject("original") ?: continue
        if(before.name()!=original.name())continue
        val fields=memory.optJSONObject("fields") ?: continue
        val sources=before.memoryFields().associateBy { it.title }
        for(field in other.memoryFields()) {
            val source=wanted[field.title] ?: continue
            if(source.text!=sources[field.title]?.text || field.title in conflicts)continue
            val record=fields.optJSONObject(field.title) ?: continue
            if(record.str("hash")!=fingerprint(source.text,field.text))continue
            val blocks=cardBlocks(field.title,source.text)
            val ends=record.optJSONArray("ends") ?: continue
            if(ends.length()!=blocks.size)continue
            var start=0
            val values=linkedMapOf<TranslationBlock,String>()
            for((i,block) in blocks.withIndex()) {
                val end=ends.optInt(i)
                if(end<=start || end>field.text.length)break
                val text=field.text.substring(start,end)
                if(block.problem(text,emptyMap())!=null)break
                values[block]=text
                start=end
            }
            if(start!=field.text.length || values.size!=blocks.size)continue
            val candidate=other.name() to values
            if(found[field.title]?.let { it!=candidate }==true) {
                conflicts.add(field.title)
                found.remove(field.title)
            } else found[field.title]=candidate
        }
    }
    val title=found["角色名称"]?.first
    if(title!=null && draft.title==null)draft.title=title
    for((label,candidate) in found)if(label!="角色名称") {
        for((block,value) in candidate.second)draft.memory[block]=candidate.first to value
    }
}

internal fun CardTranslationDraft.reuseApproved(title:String) {
    for((block,entry) in memory) {
        if(entry.first!=title || block in translations || block in prefixes || block in fragments)continue
        if(block.problem(entry.second,requiredNames)==null)translations[block]=entry.second
    }
    memory.clear()
}
