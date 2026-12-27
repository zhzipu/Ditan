package dev.tavern.nativechat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private fun JSONObject.presets():JSONArray = optJSONArray("presets") ?: JSONArray().also{put("presets",it)}
private fun title(d:JSONObject)=d.str("name").ifBlank{Presets.labels[d.str("identifier")] ?: d.str("identifier")}

@Composable fun PresetPage(vm:Tavern) {
    val cfg=vm.settings
    val index=cfg.optInt("activePreset",-1)
    val presets=cfg.list("presets")
    val chat=vm.role.current()
    val local=chat.has("sessionPreset")
    val p=vm.currentPreset
    val pick=LocalPickFile.current
    val save=LocalSaveFile.current
    var removing by remember{mutableIntStateOf(-1)}
    var action by remember{mutableStateOf("")}
    val tab=if(p==null)0 else vm.presetTab
    val sections=listOf("预设","参数","提示词","格式","正则","词元偏置")
    var replacing by remember { mutableStateOf<Int?>(null) }
    fun applySelection(i:Int){vm.editRole { Presets.selectForChat(cfg,it.current(),i) }}
    fun select(i:Int) {
        if(local && p!=null)replacing=i else applySelection(i)
    }
    replacing?.let { i ->
        Confirm("替换会话预设？","本会话的预设副本和修改会被替换。需要保留时，请先另存为。",{replacing=null}){applySelection(i)}
    }
    Column(Modifier.fillMaxSize()) {
        Heading(vm,"对话补全预设",(if(local)"本会话 · " else "全局默认 · ")+(p?.str("name") ?: "模型设置")) {
            if(tab!=0) TextButton({pick("preset")},enabled=!vm.busy){Text("导入预设")}
            Action(I.Add,"新建预设",!vm.busy){action="新建预设"}
        }
        if(p!=null) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=14.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                sections.forEachIndexed { i,t->
                    FilterChip(tab==i,{vm.presetTab=i},label={Text(t)})
                }
            }
        }
        Box(Modifier.weight(1f)) {
            key(tab,index,local) {
                when(tab) {
                    0 -> LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        item {
                            Note(when {
                                !local -> "正在跟随默认设置，编辑会影响其他跟随的会话。点选下方预设可创建本会话副本。"
                                p==null -> "当前会话不使用预设。"
                                else -> "当前会话使用独立副本。选择下方预设将替换副本。"
                            })
                            if(local)TextButton({select(-2)},enabled=!vm.busy){Text("恢复跟随默认预设")}
                            Button({pick("preset")},Modifier.fillMaxWidth(),enabled=!vm.busy){
                                Icon(I.FileOpen,null);Text("  导入预设文件")
                            }
                        }
                        if(p!=null) item {
                            Section(p.str("name")) {
                                if(BundledPreset.isBuiltIn(p)) Note(if(BundledPreset.isMeow(p)) "内置默认预设 · SoliUmbra · 纯文字模式" else "内置默认预设")
                                val order=Presets.entries(p)
                                Note("提示词 "+p.list("prompts").size+" · 启用 "+order.count{it.optBoolean("enabled",true)}+" · 正则 "+Presets.rules(p).size)
                                Row(Modifier.horizontalScroll(rememberScrollState())) {
                                    TextButton({action="重命名"}){Text("重命名")}
                                    TextButton({action="另存为"}){Text("另存为")}
                                    TextButton({save("preset")}){Text("导出 JSON")}
                                    TextButton({action="重置预设"}){Text(if(BundledPreset.isBuiltIn(p))"恢复内置" else "重置")}
                                }
                                OutlinedButton(vm::openPanel,Modifier.fillMaxWidth(),enabled=!vm.busy){
                                    Icon(I.SettingsSuggest,null,Modifier.size(18.dp));Text("  预设设置")
                                }
                            }
                        }
                        items(presets.size+1) {pos->
                            val i=pos-1
                            val item=presets.getOrNull(i)
                            val chosen=if(local)p==null && i==-1 else index==i
                            Surface(onClick={select(i)},shape=Rounded,color=if(chosen)Mist else Panel,enabled=!vm.busy) {
                                Row(Modifier.fillMaxWidth().padding(10.dp),verticalAlignment=Alignment.CenterVertically) {
                                    RadioButton(chosen,null)
                                    Column(Modifier.weight(1f)){
                                        Text(item?.str("name")?:"模型默认设置",fontWeight=FontWeight.Bold)
                                        Note(if(item==null)"关闭预设覆盖" else (if(BundledPreset.isBuiltIn(item))"内置默认 · " else "")+item.list("prompts").size.toString()+" 条提示词 · 温度 "+item.str("temperature").ifBlank{"默认"})
                                    }
                                    if(item!=null && !BundledPreset.isBuiltIn(item)) Action(I.DeleteOutline,"删除预设",!vm.busy){removing=i}
                                }
                            }
                        }
                    }
                    1,3 -> SettingsList(vm,p!!,tab==3)
                    2 -> PromptList(vm,p!!)
                    4 -> PresetRegex(vm,p!!)
                    5 -> BiasList(vm,p!!)
                }
            }
        }
        if(p!=null) Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(if(vm.output.optBoolean("overBudget"))"上下文不足" else
                "预计 "+vm.output.optInt("tokenCount")+" tokens",color=Muted,fontSize=13.sp,modifier=Modifier.weight(1f))
            TextButton(vm::showPreview,enabled=!vm.busy){Text("预览发送内容")}
        }
    }
    if(removing>=0){
        val i=removing
        Confirm("删除预设？","将一并移除预设内的正则和助手设置，原文件会保留。",{removing=-1}){
            vm.change {
                val config=it.getJSONObject("settings")
                config.presets().remove(i)
                config.put("activePreset",when{index==i -> -1;index>i -> index-1;else -> index})
            }
        }
    }
    if(action=="重置预设") Confirm("恢复默认预设？","将替换当前预设的全部内容。可先另存为副本。",{action=""}){
        action=""
        vm.resetPreset(index)
    } else if(action.isNotBlank()) {
        val op=action
        EditText(op,when(op){"重命名"->p!!.str("name");"另存为"->p!!.str("name")+" 副本";else->"新预设"},"预设名称",{action=""}) {name->
            vm.change {
                val config=it.getJSONObject("settings")
                require(name.isNotBlank()){"名称不能为空"}
                if(op=="重命名") Presets.active(config,it.list("roles").first().current())!!.put("name",name)
                else {
                    val value=if(op=="另存为")p!!.copyJson().apply{remove(BundledPreset.marker)}.put("name",name) else Presets.starter(name)
                    config.presets().put(value)
                    Presets.selectForChat(config,it.list("roles").first().current(),config.presets().length()-1)
                }
            }
        }
    }
}

@Composable private fun Choices(label:String,values:Map<String,String>,current:String,change:(String)->Unit) {
    Column {
        Note(label)
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            values.forEach { (value,name)->FilterChip(current==value,{change(value)},label={Text(name)}) }
        }
    }
}
private fun numeric(key:String,s:String):Number? {
    if(s.isBlank())return null
    val range=when(key) {
        "temperature" -> 0.0..5.0
        "top_p","min_p","top_a" -> 0.0..1.0
        "frequency_penalty","presence_penalty" -> -2.0..2.0
        "repetition_penalty" -> 0.0..10.0
        else -> null
    }
    val n=if(range!=null)s.toDoubleOrNull()?.takeIf{it in range}
        else s.toIntOrNull()?.takeIf {when(key){"seed"->it>=-1;"n"->it in 1..128;"top_k"->it>=0;else->it>0}}
    return requireNotNull(n){Presets.numbers[key]+" 的值超出范围"}
}
@Composable private fun SettingsList(vm:Tavern,p:JSONObject,format:Boolean){
    val fields=if(format)Presets.formats else Presets.numbers
    val text=remember {mutableStateMapOf<String,String>().apply{
        for(k in fields.keys)put(k,p.str(k))
        if(!format && !p.has("openai_max_tokens"))put("openai_max_tokens",p.str("max_tokens"))
    }}
    val flags=remember {mutableStateMapOf<String,Boolean>()}
    val enums=remember {mutableStateMapOf<String,String>()}
    val toggles=mapOf("stream_openai" to "流式输出","max_context_unlocked" to "解锁超长上下文",
        "squash_system_messages" to "合并相邻系统消息","use_sysprompt" to "附加全局系统提示",
        "continue_prefill" to "续写时使用助手预填","show_thoughts" to "显示模型返回的推理","enable_web_search" to "请求联网搜索")
    val options=mapOf("names_behavior" to ("角色名策略" to mapOf("-1" to "不添加","0" to "默认","1" to "name 字段","2" to "正文前缀")),
        "continue_postfix" to ("续写后缀" to mapOf("" to "无"," " to "空格","\n" to "换行","\n\n" to "双换行")),
        "reasoning_effort" to ("推理强度" to listOf("auto","none","minimal","low","medium","high","xhigh","max").associateWith{it}),
        "verbosity" to ("详细程度" to listOf("auto","low","medium","high").associateWith{it}))
    Column {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            if(!format) {
                Note("留空使用接口或模型设置。非标准参数和搜索需服务商支持，候选数会影响用量。")
                val k=PromptProcessing.key
                val mode=if(p.isNull(k)) PromptProcessing.inherit else PromptProcessing.mode(p)
                ModePicker("提示词后处理",enums[k]?:mode,
                    mapOf(PromptProcessing.inherit to "跟随模型设置")+PromptProcessing.labels){ enums[k]=it }
            }
            for((key,label) in fields) {
                if(key=="new_group_chat_prompt")Note("群聊字段仅用于预设交换，当前是单角色对话。")
                Field(label,text[key].orEmpty(),if(format)3 else 1){text[key]=it}
            }
            if(!format){
                for((key,label) in toggles) Toggle(label,flags[key]?:p.optBoolean(key,key=="stream_openai")){flags[key]=it}
                for((key,option) in options) Choices(option.first,option.second,enums[key]?:if(p.has(key))p.str(key) else if(key=="names_behavior")"0" else option.second.keys.first()){enums[key]=it}
                Note("工具调用、图片和多媒体字段随文件保留，纯文字客户端不执行这些功能。")
            }
        }
        Button({
            vm.modifyPreset(message=if(format)"已保存格式" else "已保存参数") {preset->
                for((k,v) in text){
                    if(format)preset.put(k,v) else preset.put(k,numeric(k,v.trim()))
                }
                if(!format){
                    preset.remove("max_tokens")
                    if(!(flags["max_context_unlocked"]?:preset.optBoolean("max_context_unlocked")) &&
                        preset.optInt("openai_max_context")>4095 && preset.optInt("openai_max_context")!=p.optInt("openai_max_context"))
                        error("请开启解锁超长上下文")
                    if(preset.has("openai_max_context"))require(preset.optInt("openai_max_tokens")<preset.optInt("openai_max_context")){"回复长度应小于上下文长度"}
                }
                flags.forEach{(k,v)->preset.put(k,v)}
                enums.forEach { (k,v) ->
                    when {
                        k=="names_behavior" -> preset.put(k,v.toInt())
                        k==PromptProcessing.key && v==PromptProcessing.inherit -> preset.remove(k)
                        else -> preset.put(k,v)
                    }
                }
            }
        },Modifier.padding(horizontal=16.dp).fillMaxWidth(),enabled=!vm.busy){Text(if(format)"保存格式" else "保存参数")}
    }
}

@Composable private fun ListTools(kind:String,enabled:Boolean,add:()->Unit) {
    val pick=LocalPickFile.current
    val save=LocalSaveFile.current
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedButton(add,enabled=enabled){Icon(I.Add,null,Modifier.size(18.dp));Text(" 新增")}
        TextButton({pick(kind)},enabled=enabled){Text("导入")}
        TextButton({save(kind)},enabled=enabled){Text("导出")}
    }
}

@Composable private fun PromptList(vm:Tavern,p:JSONObject) {
    val defs=remember(p){p.list("prompts").associateBy{it.str("identifier")}}
    val order=remember(p){Presets.entries(p).associateBy{it.str("identifier")}}
    val ids=remember(p){(order.keys+defs.keys).toList()}
    var query by remember{mutableStateOf("")}
    var onlyOn by remember{mutableStateOf(false)}
    var editing by remember{mutableStateOf<String?>(null)}
    fun on(id:String)=order[id]?.optBoolean("enabled",true)==true
    val shown=remember(p,query,onlyOn){ids.indices.filter{i->
        val id=ids[i]
        val row=defs[id]
        (!onlyOn || on(id)) && (query.isBlank() || id.contains(query,true) ||
            row?.let{title(it).contains(query,true)||it.str("content").contains(query,true)}==true)
    }}
    LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        item {
            SearchField(query,"搜索提示词、正文或标识"){query=it}
            Row(verticalAlignment=Alignment.CenterVertically) {
                ListTools("prompts",!vm.busy){editing=""}
                Spacer(Modifier.weight(1f))
                FilterChip(onlyOn,{onlyOn=!onlyOn},label={Text("已启用 "+ids.count(::on))})
            }
            Note("共 "+shown.size+" 项 · 点按可编辑内容、调整顺序或移出列表")
        }
        items(shown,key={ids[it]}) { i->
            val id=ids[i]
            val row=defs[id] ?: JSONObject().put("identifier",id)
            Surface({editing=id},shape=Rounded,color=Panel,enabled=!vm.busy) {
                Row(Modifier.fillMaxWidth().padding(14.dp,8.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end=8.dp)){
                        Text(title(row),maxLines=2,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Medium)
                        val pos=if(id in order) "第 "+(i+1)+" 项" else "未加入"
                        val mode=if(row.optInt("injection_position")==1)"深度 "+row.optInt("injection_depth",4) else "相对位置"
                        val size=vm.output.optJSONObject("tokenCounts")?.optInt(id)?:0
                        val who=when(row.str("role")){"user"->"用户";"assistant"->"助手";else->"系统"}
                        Note(pos+" · "+who+" · "+mode+if(size>0)" · $size tokens" else "")
                    }
                    Switch(on(id),{v->vm.modifyPreset{Presets.setEnabled(it,id,v)}},enabled=!vm.busy)
                }
            }
        }
    }
    editing?.let {id->
        val row=defs[id] ?: JSONObject().put("identifier",id).put("marker",id in Presets.markers)
        PromptEditor(vm,row,ids.indexOf(id).takeIf{it in order.keys.indices},order.size,on(id)||id.isEmpty()){editing=null}
    }
}

@Composable private fun PromptEditor(vm:Tavern,row:JSONObject,index:Int?,size:Int,active:Boolean,close:()->Unit) {
    val id=row.str("identifier")
    val marker=row.optBoolean("marker") || id in Presets.markers
    var name by remember{mutableStateOf(title(row))}
    var content by remember{mutableStateOf(row.str("content"))}
    var position by remember{mutableStateOf(((index?:size)+1).toString())}
    var role by remember{mutableStateOf(row.str("role").ifBlank{"system"})}
    var absolute by remember{mutableStateOf(row.optInt("injection_position")==1)}
    var depth by remember{mutableStateOf(row.optInt("injection_depth",4).toString())}
    var rank by remember{mutableStateOf(row.optLong("injection_order",100).toString())}
    var lock by remember{mutableStateOf(row.optBoolean("forbid_overrides"))}
    var enabled by remember{mutableStateOf(active)}
    var deleting by remember{mutableStateOf(false)}
    val triggers=remember {mutableStateListOf<String>().apply{
        row.optJSONArray("injection_trigger")?.let{a->for(i in 0 until a.length())add(a.optString(i))}
    }}
    val valid=name.isNotBlank() && position.toIntOrNull() in 1..(if(index==null)size+1 else size) &&
        (!absolute || ((depth.toIntOrNull()?:-1)>=0 && rank.toLongOrNull()!=null))
    fun commit(copy:Boolean=false,remove:Boolean=false,delete:Boolean=false){
        val target=if(id.isBlank() || copy) UUID.randomUUID().toString() else id
        val record=row.copyJson().put("identifier",target).put("name",if(copy)"$name 副本" else name)
            .put("role",role).put("enabled",enabled).put("injection_position",if(absolute)1 else 0)
            .put("injection_trigger",JSONArray(triggers)).put("forbid_overrides",lock)
        if(absolute) record.put("injection_depth",depth.toIntOrNull()).put("injection_order",rank.toLongOrNull())
        if(!marker)record.put("content",content)
        if(copy)record.put("system_prompt",false)
        record.remove("off")
        val pos=(position.toIntOrNull()?:1)-1
        vm.modifyPreset {dest->
            val items=Presets.entries(dest).toMutableList()
            val entry=items.find{it.str("identifier")==target} ?: JSONObject().put("identifier",target)
            items.removeAll{it.str("identifier")==target}
            if(!remove)items.add(pos.coerceIn(0,items.size),entry.put("enabled",enabled))
            Presets.setOrder(dest,items)
            val defs=dest.list("prompts").associateBy{it.str("identifier")}.toMutableMap()
            if(delete)defs.remove(target) else if(!remove)defs[target]=record
            dest.put("prompts",JSONArray(defs.values.toList()))
            if(enabled && !delete && !remove) BundledPreset.selectGroup(dest,target)
            if(delete)dest.list("prompt_order").forEach{b->b.put("order",JSONArray(b.list("order").filterNot{it.str("identifier")==target}))}
        }
        close()
    }
    AlertDialog(onDismissRequest=close,title={Text(if(id.isEmpty())"新增提示词" else "编辑提示词")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Field("名称",name){name=it}
            Toggle("启用",enabled){enabled=it}
            if(marker)Note("此项根据对话动态生成内容。") else Field("正文",content,5){content=it}
            Field("排列位置 · 从 1 开始",position){position=it}
            Choices("身份",mapOf("system" to "系统","user" to "用户","assistant" to "助手"),role){role=it}
            Toggle("插入聊天记录",absolute){absolute=it}
            if(absolute){
                Field("深度",depth){depth=it}
                Field("顺序",rank){rank=it}
            }
            Toggle("禁止角色卡覆盖",lock){lock=it}
            Note("生成类型 · 不选时全部生效")
            val modes=mapOf("normal" to "普通","continue" to "续写","impersonate" to "代写","swipe" to "滑动","regenerate" to "重生成","quiet" to "静默")
            modes.entries.chunked(3).forEach {group->
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    for((k,label) in group) FilterChip(k in triggers,{if(!triggers.remove(k))triggers.add(k)},label={Text(label,fontSize=12.sp)})
                }
            }
            if(id.isNotBlank()){
                Note(id)
                Row(Modifier.horizontalScroll(rememberScrollState())){
                    if(!marker)TextButton({commit(copy=true)},enabled=valid){Text("复制")}
                    if(index!=null)TextButton({commit(remove=true)}){Text("移出列表")}
                    if(id !in Presets.labels)TextButton({deleting=true}){Text("删除")}
                }
            }
            if(!valid)Note("请检查名称、排列位置、深度和顺序。")
        }
    },confirmButton={TextButton({commit()},enabled=valid && !vm.busy){Text("保存")}},
        dismissButton={TextButton(close){Text("取消")}})
    if(deleting)Confirm("删除提示词？","此操作会从预设中永久移除该提示词。",{deleting=false}){commit(remove=true,delete=true)}
}

@Composable private fun PresetRegex(vm:Tavern,p:JSONObject) {
    val rows=remember(p){Presets.rules(p)}
    var query by remember{mutableStateOf("")}
    var edit by remember{mutableIntStateOf(-2)}
    fun change(fn:(MutableList<JSONObject>)->Unit) {
        vm.modifyPreset{dest->Presets.setRules(dest,Presets.rules(dest).toMutableList().also(fn))}
    }
    val shown=remember(p,query){rows.indices.filter{query.isBlank() || rows[it].toString().contains(query,true)}}
    LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item {
            if(Presets.ruleOptions(vm.settings,vm.role.current())?.str("source") in listOf("off","custom"))
                Note("当前会话未使用预设正则。可在「会话设置」的「正则」中改为「随生效预设」。")
            Toggle("启用预设正则 · "+rows.size,p.optBoolean("_rulesOn",true),!vm.busy){v->vm.modifyPreset{it.put("_rulesOn",v)}}
            Toggle("仅显示正文",ReplyBody.enabled(p),!vm.busy && p.optBoolean("_rulesOn",true)){v->
                vm.modifyPreset{it.put("_bodyOnly",v)}
            }
            Note("仅显示正文会隐藏思考、摘要、选项和辅助标签，适用于 Meowssiah 和《三人逆行》。保留原文，不改变发送给模型的内容。")
            Note("预设正则在角色正则之前执行，聊天页不渲染 HTML。")
            ListTools("presetRules",!vm.busy){edit=-1}
            if(rows.size>3)SearchField(query,"搜索规则或替换内容"){query=it}
        }
        items(shown){i->
            val row=rows[i]
            Surface({edit=i},shape=Rounded,color=Panel,enabled=!vm.busy){
                Column(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=8.dp)){
                    Toggle((i+1).toString()+"  "+row.str("scriptName"),!row.optBoolean("disabled"),!vm.busy){v->change{it[i].put("disabled",!v)}}
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text(row.str("findRegex"),Modifier.weight(1f),fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis,color=Muted)
                        Action(I.KeyboardArrowUp,"上移",i>0 && !vm.busy){change{it.add(i-1,it.removeAt(i))}}
                        Action(I.KeyboardArrowDown,"下移",i<rows.lastIndex && !vm.busy){change{it.add(i+1,it.removeAt(i))}}
                    }
                }
            }
        }
    }
    if(edit>=-1){
        val index=edit
        PluginEditor(vm,"rules",rows.getOrNull(index),{edit=-2}){result->
            change{list->
                if(result==null)list.removeAt(index)
                else if(index<0)list.add(result.put("id",UUID.randomUUID().toString()))
                else list[index]=result
            }
            edit=-2
        }
    }
}

@Composable private fun BiasList(vm:Tavern,p:JSONObject) {
    var edit by remember{mutableIntStateOf(-2)}
    val rows=Presets.bias(p).objects()
    var action by remember {mutableStateOf("")}
    val selected=p.str("bias_preset_selected").ifBlank{"Default (none)"}
    val options=mapOf("Default (none)" to "无偏置")+Presets.groups(p).keys().asSequence().filter{it!="Default (none)"}.associateWith{it}
    if(action=="删除偏置组")Confirm("删除偏置组？","将移除 "+selected+" 及其中的全部规则。",{action=""}){
        vm.modifyPreset {dest->Presets.groups(dest).remove(selected);dest.put("bias_preset_selected","Default (none)")}
    }else if(action.isNotBlank()){
        val op=action
        EditText(op,if(op=="新建偏置组")"" else selected+" 副本","名称",{action=""}){name->
            vm.modifyPreset{dest->
                require(name.isNotBlank() && name.trim() !in options){"名称为空或已存在"}
                Presets.setBias(dest,if(op=="新建偏置组")JSONArray() else Presets.bias(dest),name)
            }
        }
    }
    LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        item {
            Note("为当前预设调整特定词元的出现概率。权重范围为 -100 到 100。文本按模型估算分词，也可以输入 [123,456] 指定编号。")
            Choices("偏置组",options,selected){name->vm.modifyPreset{it.put("bias_preset_selected",name)}}
            if(selected !in options)Note("原文件引用了外部偏置组 $selected，请另行导入。")
            Row(Modifier.horizontalScroll(rememberScrollState())){
                TextButton({action="新建偏置组"}){Text("新建偏置组")}
                if(selected in options && selected!="Default (none)"){
                    TextButton({action="复制偏置组"}){Text("另存为")}
                    TextButton({action="删除偏置组"}){Text("删除偏置组")}
                }
            }
            ListTools("bias",!vm.busy){edit=-1}
        }
        items(rows.size){i->
            Surface({edit=i},shape=Rounded,color=Panel) {
                Row(Modifier.fillMaxWidth().padding(16.dp)){
                    Text(rows[i].str("text"),Modifier.weight(1f))
                    Text(rows[i].str("value"),fontWeight=FontWeight.Bold)
                }
            }
        }
    }
    if(edit>=-1) {
        val i=edit
        val row=rows.getOrNull(i)
        var word by remember{mutableStateOf(row?.str("text").orEmpty())}
        var weight by remember{mutableStateOf(row?.str("value")?:"0")}
        fun save(remove:Boolean){
            val entry=JSONObject().put("id",row?.str("id")?.takeIf{it.isNotBlank()}?:UUID.randomUUID().toString()).put("text",word).put("value",weight.toDoubleOrNull())
            vm.modifyPreset{dest->
                val list=Presets.bias(dest).objects().toMutableList()
                if(remove)list.removeAt(i) else if(i<0)list.add(entry) else list[i]=entry
                Presets.setBias(dest,JSONArray(list))
                Tokens.bias(JSONObject().put("_bias",Presets.bias(dest)).put("model",vm.settings.str("model")))
            }
            edit=-2
        }
        AlertDialog(onDismissRequest={edit=-2},title={Text("词元偏置")},text={
            Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
                Field("文本或编号数组",word){word=it}
                Field("权重",weight){weight=it}
            }
        },confirmButton={TextButton({save(false)},enabled=word.isNotEmpty() && (weight.toDoubleOrNull()?:101.0) in -100.0..100.0){Text("保存")}},
        dismissButton={Row{if(i>=0)TextButton({save(true)}){Text("删除")};TextButton({edit=-2}){Text("取消")}}})
    }
}


