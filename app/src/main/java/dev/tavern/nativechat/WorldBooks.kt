package dev.tavern.nativechat

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

object WorldBooks {
    val positions=linkedMapOf(0 to "角色描述前",1 to "角色描述后",2 to "作者注释前",3 to "作者注释后",
        4 to "指定深度",5 to "示例对话前",6 to "示例对话后",7 to "命名出口")
    val matchFields=linkedMapOf("matchPersonaDescription" to "用户人设","matchCharacterDescription" to "角色描述",
        "matchCharacterPersonality" to "角色性格","matchCharacterDepthPrompt" to "角色深度提示词",
        "matchScenario" to "场景","matchCreatorNotes" to "作者备注")
    val triggers=linkedMapOf("normal" to "发送","continue" to "续写","regenerate" to "重新生成",
        "swipe" to "切换候选","impersonate" to "代写","quiet" to "静默")
    private val extensionKeys=listOf("position","excludeRecursion","preventRecursion","delayUntilRecursion",
        "displayIndex","probability","useProbability","depth","selectiveLogic","outletName","group","groupOverride",
        "groupWeight","scanDepth","caseSensitive","matchWholeWords","useGroupScoring","automationId","role","vectorized",
        "sticky","cooldown","delay","triggers","ignoreBudget","characterFilter")+matchFields.keys
    private fun snake(k:String)=k.replace(Regex("[A-Z]")){"_"+it.value.lowercase()}
    private val mapping=extensionKeys.associateWith { if(it=="useProbability" || it=="selectiveLogic")it else snake(it) }
    private val aliases=extensionKeys.associateWith { listOf(it,snake(it)).distinct() }
    fun splitKeys(text:String):List<String> {
        val result=mutableListOf<String>()
        for(line in text.lines()){
            var regex=false
            var escaped=false
            var start=0
            for((i,c) in line.withIndex()) {
                if(escaped){escaped=false;continue}
                if(c=='\\'){escaped=true;continue}
                if(c=='/' && (regex || line.substring(start,i).isBlank()))regex=!regex
                if(!regex && c in ",，") {result.add(line.substring(start,i).trim());start=i+1}
            }
            result.add(line.substring(start).trim())
        }
        return result.filter{it.isNotEmpty()}
    }
    fun sync(e:JSONObject) {
        val ext=e.optJSONObject("extensions")?.copyJson() ?: JSONObject()
        for((k,key) in mapping)if(e.has(k)){
            ext.put(key,e.opt(k))
            for(alias in aliases.getValue(k)){
                if(alias!=k && e.has(alias))e.put(alias,e.opt(k))
                if(ext.has(alias))ext.put(alias,e.opt(k))
            }
        }
        e.put("extensions",ext)
        if(e.has("keys"))e.put("keys",e.optJSONArray("key"))
        if(e.has("secondary_keys"))e.put("secondary_keys",e.optJSONArray("keysecondary"))
        if(e.has("insertion_order"))e.put("insertion_order",e.opt("order"))
    }
    fun rows(book:JSONObject):List<JSONObject> {
        val table=book.optJSONObject("entries")
        val raw=table?.keys()?.asSequence()?.mapNotNull {id->table.optJSONObject(id)?.also {
            if(!it.has("uid") && !it.has("id"))it.put("uid",id.toIntOrNull())
        }}?.toList() ?: book.list("entries")
        val used=hashSetOf<Int>()
        return raw.mapIndexed { index,row ->
            val e=normalize(row,index)
            var uid=e.optInt("uid",index)
            while(uid<0 || !used.add(uid))uid=if(uid<0)0 else uid+1
            e.put("uid",uid)
        }.sortedBy{it.optInt("displayIndex")}
    }
    private fun migrateFilter(e:JSONObject){
        if(e.optJSONArray("characterFilter")!=null)return
        val legacy=e.optJSONObject("characterFilter")
        val names=legacy?.optJSONArray("names") ?: e.optJSONArray("characterFilterNames") ?: JSONArray()
        val tags=legacy?.optJSONArray("tags") ?: e.optJSONArray("characterFilterTags") ?: JSONArray()
        if(names.length()+tags.length()==0)return
        val exclude=legacy?.optBoolean("isExclude") ?: e.optBoolean("characterFilterExclude")
        val filters=JSONArray()
        for((type,items) in listOf("character" to names,"tag" to tags)){
            val state=when{exclude->"excluded";type=="tag" && names.length()>0->"required";else->"oneOf"}
            for(i in 0 until items.length())filters.put(JSONObject().put("type",type).put("name",items.optString(i)).put("state",state))
        }
        e.put("characterFilter",filters)
    }

    private fun complete(e:JSONObject):JSONObject {
        fun default(k:String,v:Any){if(!e.has(k))e.put(k,v)}
        for(k in matchFields.keys+listOf("constant","vectorized","ignoreBudget","excludeRecursion","preventRecursion","groupOverride"))default(k,false)
        for(k in listOf("scanDepth","caseSensitive","matchWholeWords","useGroupScoring","sticky","delay","cooldown"))default(k,JSONObject.NULL)
        for(k in listOf("role","delayUntilRecursion","selectiveLogic"))default(k,0)
        for(k in listOf("automationId","outletName","group"))default(k,"")
        default("probability",100)
        default("groupWeight",100)
        default("useProbability",true)
        default("addMemo",e.str("comment").isNotBlank())
        default("depth",4)
        default("triggers",JSONArray())
        return e
    }

    fun normalize(src:JSONObject,index:Int):JSONObject {
        val e=JSONObject()
        for(k in src.keys())e.put(k,src.opt(k))
        val ext=src.optJSONObject("extensions")
        for((k,names) in aliases) {
            if(!e.isNull(k) && !(k=="position" && e.opt(k) is String))continue
            val v=names.firstNotNullOfOrNull { name->
                ext?.opt(name)?.takeUnless{it===JSONObject.NULL} ?: if(name!=k)src.opt(name)?.takeUnless{it===JSONObject.NULL} else null
            }
            if(v!=null)e.put(k,v)
        }
        migrateFilter(e)
        val pos=when(e.str("position")){"before_char"->0;"after_char"->1;else->e.optInt("position",if(src.has("keys"))1 else 0)}
        return e.put("uid",e.optInt("uid",e.optInt("id",index))).put("position",pos)
            .put("key",e.optJSONArray("key") ?: e.optJSONArray("keys") ?: JSONArray())
            .put("keysecondary",e.optJSONArray("keysecondary") ?: e.optJSONArray("secondary_keys") ?: JSONArray())
            .put("selective",e.optBoolean("selective",true))
            .put("comment",e.str("comment").ifBlank{e.str("name")})
            .put("order",e.optInt("order",e.optInt("insertion_order",100)))
            .put("displayIndex",e.optInt("displayIndex",index))
            .put("disable",e.optBoolean("disable") || !e.optBoolean("enabled",true))
    }

    fun metadata(book:JSONObject):JSONObject = JSONObject().apply {
        for(k in book.keys())if(k !in setOf("entries","originalData"))put(k,book.opt(k))
    }

    fun newBook(src:JSONObject,name:String):JSONObject {
        val inner=src.optJSONObject("data") ?: src
        val book=inner.optJSONObject("character_book") ?: inner
        require(book.has("entries")){"没有找到世界书 entries"}
        return JSONObject().put("id",UUID.randomUUID().toString())
            .put("meta",metadata(book).put("name",book.str("name").ifBlank{name}))
            .put("world",JSONArray(rows(book)))
    }

    fun export(book:JSONObject,card:Boolean=false):JSONObject {
        val meta=book.optJSONObject(if(card || !book.has("meta"))"worldMeta" else "meta")?.copyJson() ?: JSONObject()
        val array=JSONArray()
        val table=JSONObject()
        for((i,raw) in book.list("world").withIndex()) {
            val e=complete(normalize(raw,i)).put("displayIndex",i)
            val uid=e.getInt("uid")
            sync(e)
            if(!card){table.put(uid.toString(),e);continue}
            val ext=e.getJSONObject("extensions")
            e.put("id",uid).put("keys",e.getJSONArray("key")).put("secondary_keys",e.getJSONArray("keysecondary"))
                .put("enabled",!e.optBoolean("disable")).put("insertion_order",e.getInt("order"))
                .put("position",if(e.optInt("position")==0)"before_char" else "after_char").put("extensions",ext)
            array.put(e)
        }
        if(meta.str("name").isBlank() && book.has("profile"))meta.put("name",book.name())
        return meta.put("entries",if(card)array else table)
    }

    fun append(book:JSONObject,entry:JSONObject) {
        val arr=book.getJSONArray("world")
        val used=book.list("world").mapIndexed{i,x->x.optInt("uid",x.optInt("id",i))}.toSet()
        var uid=(used.maxOrNull()?:-1)+1
        if(uid<0)uid=0
        while(uid in used)uid++
        entry.put("uid",uid).put("displayIndex",arr.length())
        if(entry.has("id"))entry.put("id",uid)
        sync(entry)
        arr.put(entry)
    }

    fun linked(container:JSONObject?,id:String)=container?.optJSONObject("bookLinks")?.optBoolean(id)==true
    fun link(container:JSONObject,id:String,on:Boolean) {
        val links=container.optJSONObject("bookLinks") ?: JSONObject()
        container.put("bookLinks",links.put(id,on))
    }
    fun inScope(settings:JSONObject,global:Boolean)=settings.list("worldBooks").filter{it.optBoolean("global")==global}

    fun applies(book:JSONObject,role:JSONObject,settings:JSONObject):Boolean {
        if(!book.optBoolean("bookOn",true))return false
        val id=book.str("id")
        return book.optBoolean("global") || linked(role,id) || linked(role.currentOrNull(),id) ||
            book.str("persona").let{it.isNotBlank() && it==settings.str("user")}
    }

    fun add(settings:JSONObject,role:JSONObject,book:JSONObject,global:Boolean) {
        book.put("global",global)
        settings.put("worldBooks",(settings.optJSONArray("worldBooks") ?: JSONArray()).put(book))
        if(!global)link(role,book.getString("id"),true)
    }

    fun boundBooks(role:JSONObject,settings:JSONObject)=settings.list("worldBooks").filter { applies(it,role,settings) }

    fun active(role:JSONObject,settings:JSONObject):List<JSONObject> {
        val books=boundBooks(role,settings)
        fun priority(book:JSONObject):Int = when {
            book.optBoolean("global") -> 3
            linked(role.currentOrNull(),book.str("id")) -> 0
            book.str("persona")==settings.str("user") && book.str("persona").isNotBlank()->1
            linked(role,book.str("id")) -> 2
            else -> 3
        }
        val result=mutableListOf<JSONObject>()
        for(book in (books+role).sortedBy { if(it===role)2 else priority(it) }) {
            if(!book.optBoolean("bookOn",true))continue
            val key=if(book===role)"" else book.str("id")
            val meta=book.optJSONObject(if(book===role)"worldMeta" else "meta")
            for((i,r) in book.list("world").withIndex()){
                val e=normalize(r,i).put("_book",key).put("_index",i)
                    .put("_priority",if(book===role)2 else priority(book))
                if(e.isNull("scanDepth") && meta!=null && !meta.isNull("scan_depth"))e.put("scanDepth",meta.optInt("scan_depth"))
                if(meta!=null) e.put("_budget",meta.optInt("token_budget")).put("_recursive",meta.optBoolean("recursive_scanning"))
                result.add(e)
            }
        }
        return result
    }

    fun find(cfg:JSONObject,role:JSONObject,id:String)=if(id.isEmpty())role else
        requireNotNull(cfg.list("worldBooks").find{it.str("id")==id}){"世界书已移除"}
}
