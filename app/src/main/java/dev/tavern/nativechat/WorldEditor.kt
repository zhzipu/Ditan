package dev.tavern.nativechat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONArray
import org.json.JSONObject

@Composable fun WorldBookControls(vm:Tavern){
    var action by remember {mutableStateOf("")}
    val id=vm.bookId
    val globalScope=vm.globalBooks
    val book=if(vm.hasBook)vm.book() else null
    val metaKey=if(id.isEmpty())"worldMeta" else "meta"
    val meta=book?.optJSONObject(metaKey) ?: JSONObject()
    val names=linkedMapOf<String,String>()
    if(!globalScope)names[""]=(vm.role.optJSONObject("worldMeta")?.str("name").orEmpty().ifBlank {vm.role.name()}+" · 卡内")
    for(b in WorldBooks.inScope(vm.settings,globalScope)) {
        val title=b.getJSONObject("meta").str("name")
        names[b.str("id")]=title+when {
            !b.optBoolean("bookOn",true) -> " · 已停用"
            !WorldBooks.applies(b,vm.role,vm.settings) -> " · 未绑定"
            else -> ""
        }
    }
    Surface(shape=Rounded,color=Panel,modifier=Modifier.fillMaxWidth()){
        Column(Modifier.padding(15.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("独立世界书","全局世界书").forEachIndexed { i,title->
                    SegmentedButton(selected=globalScope==(i==1),onClick={vm.selectScope(i==1)},enabled=!vm.busy,
                        shape=SegmentedButtonDefaults.itemShape(i,2)){Text(title)}
                }
            }
            if(book==null) {
                Text("还没有全局世界书",fontWeight=FontWeight.Medium,modifier=Modifier.padding(top=10.dp))
                Note("在这里新建或导入的书会对所有角色生效。")
            } else {
                ModePicker("当前编辑",id,names,!vm.busy,vm::selectBook)
                if(globalScope) {
                    Toggle("对所有角色启用",book.optBoolean("bookOn",true),!vm.busy){v->vm.changeBook{it.put("bookOn",v)}}
                    Note("所有开启世界书扫描的角色都会使用本书。")
                } else if(id.isNotBlank()) {
                    Toggle("绑定当前角色",WorldBooks.linked(vm.role,id),!vm.busy){on->vm.editRole{WorldBooks.link(it,id,on)}}
                    val extra=listOfNotNull(
                        "当前对话".takeIf{WorldBooks.linked(vm.role.current(),id)},
                        "当前人设".takeIf{book.str("persona").isNotBlank() && book.str("persona")==vm.settings.str("user")}
                    )
                    if(extra.isNotEmpty()) Note("另已绑定 "+extra.joinToString("、"))
                    if(!WorldBooks.applies(book,vm.role,vm.settings)) Note("本书不参与当前对话。")
                } else Toggle("启用卡内世界书",book.optBoolean("bookOn",true),!vm.busy){v->vm.changeBook{it.put("bookOn",v)}}
            }
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                for(label in if(book==null) listOf("新建书","扫描设置") else listOf("新建书","本书设置","扫描设置")) {
                    OutlinedButton({action=label},enabled=!vm.busy){Text(label)}
                }
            }
        }
    }
    when(action){
        "新建书" -> EditText(if(globalScope)"新建全局世界书" else "新建独立世界书","","名称",{action=""}){name->
            if(name.isNotBlank())vm.addBook(WorldBooks.newBook(JSONObject().put("entries",JSONArray()),name.trim()))
        }
        "共享" -> Confirm("复制为全局世界书？","新副本将对所有角色生效。原卡内的书会保留并暂停，避免重复注入。",{action=""}){vm.shareCardBook()}
        "本书设置" -> if(book!=null) {
            var name by remember {mutableStateOf(meta.str("name").ifBlank{names.getValue(id).removeSuffix(" · 卡内")})}
            var description by remember {mutableStateOf(meta.str("description"))}
            var budget by remember {mutableStateOf(meta.str("token_budget"))}
            var depth by remember {mutableStateOf(meta.str("scan_depth"))}
            var recursive by remember {mutableStateOf(meta.optBoolean("recursive_scanning"))}
            var global by remember {mutableStateOf(globalScope)}
            var bindRole by remember {mutableStateOf(WorldBooks.linked(vm.role,id) || globalScope)}
            var chat by remember {mutableStateOf(WorldBooks.linked(vm.role.current(),id))}
            var persona by remember {mutableStateOf(book.str("persona")==vm.settings.str("user"))}
            AlertDialog(onDismissRequest={action=""},title={Text("本书设置")},text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    Field("名称",name){name=it}
                    Field("说明",description,2){description=it}
                    if(id.isNotBlank()){
                        ModePicker("分类",if(global)"all" else "local",mapOf("local" to "独立世界书","all" to "全局世界书")){global=it=="all"}
                        if(global) Note("全局启用后，本书将参与所有角色的对话。")
                        else {
                            Toggle("绑定当前角色",bindRole){bindRole=it}
                            Toggle("绑定当前对话",chat){chat=it}
                            Toggle("绑定人设 · "+vm.settings.str("user"),persona){persona=it}
                        }
                    } else OutlinedButton({action="共享"},enabled=book.list("world").isNotEmpty()){Text("复制为全局世界书")}
                    Field("扫描深度 · 留空跟随全局",depth){depth=it}
                    Field("本书 token 上限 · 留空不限",budget){budget=it}
                    Toggle("允许递归扫描",recursive){recursive=it}
                    if(id.isNotBlank()) TextButton({action="删除"}){Text("删除这本世界书",color=MaterialTheme.colorScheme.error)}
                }
            },confirmButton={TextButton({
                vm.change { db->
                    val cfg=db.getJSONObject("settings")
                    val role=db.list("roles").first()
                    val b=WorldBooks.find(cfg,role,id)
                    b.put(metaKey,meta.copyJson().put("name",name.trim()).put("description",description)
                        .put("token_budget",budget.toIntOrNull()).put("scan_depth",depth.toIntOrNull()).put("recursive_scanning",recursive))
                    if(id.isNotEmpty()){
                        b.put("global",global)
                        if(global!=globalScope)b.put("bookOn",true)
                        if(!global){
                            WorldBooks.link(role,id,bindRole)
                            if(persona)b.put("persona",cfg.str("user")) else if(b.str("persona")==cfg.str("user"))b.remove("persona")
                            WorldBooks.link(role.current(),id,chat)
                        }
                    }
                }
                action=""
            },enabled=name.isNotBlank() && listOf(depth,budget).all{it.isBlank() || (it.toIntOrNull()?:-1)>=0}){Text("保存")}},
                dismissButton={TextButton({action=""}){Text("取消")}})
        }
        "删除" -> Confirm("删除世界书？","所有绑定都会解除。角色卡内嵌的条目不会被删除。",{action=""}){vm.deleteBook()}
        "扫描设置" -> WorldScanSettings(vm){action=""}
    }
}

@Composable private fun WorldScanSettings(vm:Tavern,close:()->Unit) {
    val opts=vm.settings.optJSONObject("wi") ?: JSONObject()
    val numbers=mapOf("depth" to ("扫描深度" to vm.settings.optInt("scanDepth",4)),
        "budget" to ("上下文占比 · 1–100%" to 25),"cap" to ("预算上限 · 0 不限" to 0),
        "minimum" to ("最少激活条目" to 0),"maxDepth" to ("追加扫描深度上限 · 0 不限" to 0),
        "maxSteps" to ("递归步数上限 · 0 不限" to 0))
    val toggles=mapOf("recursive" to "递归扫描","includeNames" to "扫描消息中的角色名",
        "caseSensitive" to "区分大小写","whole" to "整词匹配","groupScoring" to "互斥组评分","alert" to "超出预算时提醒")
    val v=remember{mutableStateMapOf<String,String>().apply{numbers.forEach{(k,p)->put(k,opts.optInt(k,p.second).toString())}}}
    val flags=remember{mutableStateMapOf<String,Boolean>().apply{toggles.keys.forEach{k->put(k,if(k=="recursive")vm.settings.optBoolean(k) else opts.optBoolean(k,k=="includeNames"))}}}
    var strategy by remember{mutableStateOf(opts.str("strategy").ifBlank{"character"})}
    val valid=v.all{(k,t)->(t.toIntOrNull()?:-1) in when(k){"depth"->0..1000;"budget"->1..100;else->0..Int.MAX_VALUE}}
    AlertDialog(onDismissRequest=close,title={Text("全局扫描设置")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            ModePicker("优先级",strategy,mapOf("character" to "角色优先","global" to "全局优先","even" to "混合排序")){strategy=it}
            for((k,n)in numbers)Field(n.first,v[k].orEmpty()){
                v[k]=it
                if((it.toIntOrNull()?:0)>0 && k in setOf("minimum","maxSteps"))v[if(k=="minimum")"maxSteps" else "minimum"]="0"
            }
            for((k,label)in toggles)Toggle(label,flags[k]==true){flags[k]=it}
        }
    },confirmButton={TextButton({
        val wi=opts.copyJson().put("strategy",strategy)
        v.filterKeys{it!="depth"}.forEach{(k,t)->wi.put(k,t.toInt())}
        flags.filterKeys{it!="recursive"}.forEach{(k,b)->wi.put(k,b)}
        vm.change{it.getJSONObject("settings").put("wi",wi).put("scanDepth",v.getValue("depth").toInt()).put("recursive",flags["recursive"])}
        close()
    },enabled=valid){Text("保存")}},dismissButton={TextButton(close){Text("取消")}})
}

private val tri=mapOf("" to "跟随全局","true" to "开启","false" to "关闭")
private val logic=mapOf("0" to "任一匹配","1" to "未全部匹配","2" to "全部不匹配","3" to "全部匹配")

@Composable fun WorldEditor(vm:Tavern,old:JSONObject?,index:Int,close:()->Unit,save:(JSONObject?)->Unit){
    val data=remember{WorldBooks.normalize(old?:JSONObject(),index.coerceAtLeast(0))}
    var tab by remember{mutableIntStateOf(0)}
    var deleting by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    val text=remember{mutableStateMapOf<String,String>()}
    val flags=remember{mutableStateMapOf<String,Boolean>()}
    val filters=remember{mutableStateListOf<JSONObject>().apply{addAll(data.list("characterFilter"))}}
    var filterEdited by remember{mutableStateOf(false)}
    val triggers=remember{mutableStateListOf<String>().apply{
        data.optJSONArray("triggers")?.let{a->for(i in 0 until a.length())add(a.getString(i))}
    }}
    fun value(k:String,def:String="")=text[k]?:data.str(k).ifBlank{def}
    fun flag(k:String,def:Boolean=false)=flags[k]?:data.optBoolean(k,def)
    fun keys(k:String):String {
        val a=data.optJSONArray(k)?:return ""
        return (0 until a.length()).joinToString("\n"){a.optString(it)}
    }
    val nums=mapOf("order" to 100,"probability" to 100,"depth" to 4,"scanDepth" to null,"groupWeight" to 100,
        "delay" to null,"sticky" to null,"cooldown" to null,"delayUntilRecursion" to 0)
    fun number(k:String)=if(k=="delayUntilRecursion" && data.opt(k) is Boolean && !text.containsKey(k))
        (if(data.optBoolean(k))"1" else "0") else value(k,nums[k]?.toString().orEmpty())
    @Composable fun field(k:String,label:String,lines:Int=1) {
        val t=when(k){"key","keysecondary"->text[k]?:keys(k);in nums ->number(k);else->value(k)}
        Field(label,t,lines){text[k]=it;error=""}
    }
    @Composable fun toggle(k:String,label:String,def:Boolean=false) {
        Toggle(label,flag(k,def)){flags[k]=it}
    }
    @Composable fun pick(k:String,label:String,choices:Map<String,String>,def:String="") {
        ModePicker(label,value(k,def),choices){text[k]=it}
    }
    fun commit() {
        val item=data.copyJson()
        if(value("content").isBlank()){error="请填写条目内容";return}
        if(value("position")=="7" && value("outletName").isBlank()){error="请填写出口名称";return}
        for(k in nums.keys) {
            val raw=number(k).trim()
            val n=raw.toIntOrNull()
            if(raw.isNotBlank() && (n==null || (n<0 && k!="order") || (k=="probability" && n>100))){
                error="请检查数值，概率范围为 0–100，深度和时长不能为负数";return
            }
            if(k in text)item.put(k,n ?: JSONObject.NULL)
        }
        for((k,v)in text)when(k){
            in nums -> Unit
            "key","keysecondary" -> item.put(k,JSONArray(WorldBooks.splitKeys(v)))
            "position","selectiveLogic","role"->item.put(k,v.toInt())
            "caseSensitive","matchWholeWords","useGroupScoring" ->item.put(k,v.toBooleanStrictOrNull()?:JSONObject.NULL)
            else -> item.put(k,v)
        }
        flags.forEach{(k,b)->item.put(k,b)}
        if("disable" in flags)item.put("enabled",!flag("disable"))
        item.put("triggers",JSONArray(triggers.toList()))
        if(filterEdited)item.put("characterFilter",JSONArray(filters.toList()))
        WorldBooks.sync(item)
        save(item)
    }
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize(),color=Paper) {
            Column(Modifier.safeDrawingPadding().imePadding()){
                Row(Modifier.fillMaxWidth().padding(10.dp),verticalAlignment=Alignment.CenterVertically){
                    TextButton(close){Text("取消")}
                    Text(if(old==null)"新建世界书条目" else "编辑世界书条目",Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=17.sp)
                    TextButton({commit()},enabled=!vm.busy){Text("保存")}
                }
                PrimaryTabRow(selectedTabIndex=tab){
                    listOf("内容","触发","位置","高级").forEachIndexed{i,name->Tab(tab==i,{tab=i},text={Text(name)})}
                }
                if(error.isNotBlank())Text(error,Modifier.padding(12.dp),color=MaterialTheme.colorScheme.error)
                key(tab){Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                    when(tab){
                        0->{
                            field("comment","标题 / 备注")
                            toggle("constant","常驻")
                            toggle("addMemo","导出标题备注",data.str("comment").isNotBlank())
                            if(!flag("constant")){
                                field("key","主关键词 · 逗号或换行分隔",2)
                                Note("支持 /正则表达式/i。多条主关键词匹配任意一个即可。")
                                toggle("selective","使用辅助关键词",true)
                                if(flag("selective",true)){
                                    pick("selectiveLogic","辅助条件",logic,"0")
                                    field("keysecondary","辅助关键词",2)
                                }
                            }
                            field("content","条目内容",5)
                            toggle("disable","禁用此条")
                            if(old!=null)TextButton({deleting=true}){Text("删除条目",color=MaterialTheme.colorScheme.error)}
                        }
                        1->{
                            toggle("useProbability","启用触发概率",true)
                            if(flag("useProbability",true))field("probability","触发概率 · 0–100%")
                            field("scanDepth","扫描深度 · 留空继承")
                            pick("caseSensitive","区分大小写",tri)
                            pick("matchWholeWords","整词匹配",tri)
                            Text("额外扫描范围",fontWeight=FontWeight.Bold)
                            for((k,name)in WorldBooks.matchFields)toggle(k,name)
                            Text("生成类型",fontWeight=FontWeight.Bold)
                            Note("不勾选时适用于所有生成类型。")
                            for((k,name)in WorldBooks.triggers)Toggle(name,k in triggers){if(it)triggers.add(k) else triggers.remove(k)}
                        }
                        2->{
                            pick("position","插入位置",WorldBooks.positions.mapKeys{it.key.toString()},"0")
                            if(value("position")=="4"){
                                field("depth","距最新消息条数")
                                pick("role","身份",mapOf("0" to "系统","1" to "用户","2" to "助手"),"0")
                            }
                            if(value("position")=="7"){
                                field("outletName","出口名称")
                                Note("在提示词中写 {{outlet::出口名称}} 来引用。")
                            }
                            field("order","插入顺序")
                            toggle("ignoreBudget","忽略世界书预算")
                            field("group","互斥组 · 多组用逗号分隔")
                            toggle("groupOverride","优先选取本条")
                            field("groupWeight","组内权重")
                            pick("useGroupScoring","按命中数量评分",tri)
                        }
                        else->{
                            toggle("excludeRecursion","不被递归激活")
                            toggle("preventRecursion","阻止进一步递归")
                            field("delayUntilRecursion","延至递归层级 · 0 不延迟")
                            field("sticky","持续消息数")
                            field("cooldown","冷却消息数")
                            field("delay","初始延迟消息数")
                            toggle("vectorized","导出向量检索标记")
                            field("automationId","自动化 ID")
                            Text("角色筛选",fontWeight=FontWeight.Bold)
                            filters.forEachIndexed { i,f->
                                fun set(k:String,v:String){filters[i]=f.copyJson().put(k,v);filterEdited=true}
                                Section("条件 "+(i+1)) {
                                    ModePicker("类型",f.str("type"),mapOf("character" to "角色","tag" to "角色标签","persona" to "用户人设")){set("type",it)}
                                    Field("名称",f.str("name")){set("name",it)}
                                    ModePicker("关系",f.str("state"),mapOf("oneOf" to "任一","required" to "必须","excluded" to "排除")){set("state",it)}
                                    TextButton({filters.removeAt(i);filterEdited=true}){Text("移除条件")}
                                }
                            }
                            OutlinedButton({filters.add(JSONObject().put("type","character").put("name",vm.role.name()).put("state","oneOf"));filterEdited=true}){Text("添加筛选条件")}
                            Note("向量标记和自动化 ID 可随文件保留。当前仅执行关键词与常驻匹配。")
                        }
                    }
                }}
            }
        }
    }
    if(deleting)Confirm("删除条目？","此操作无法撤销。",{deleting=false}){save(null)}
}
