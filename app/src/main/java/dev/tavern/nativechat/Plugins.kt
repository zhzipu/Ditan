package dev.tavern.nativechat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import org.json.*
import kotlinx.coroutines.launch

private fun JSONObject.enabled(kind:String) = when(kind) {
    "world" -> !optBoolean("disable") && optBoolean("enabled",true)
    "rules" -> !optBoolean("disabled")
    else -> optBoolean("enabled")
}
private fun JSONObject.setEnabled(kind:String,value:Boolean) {
    when(kind) {
        "world" -> put("disable",!value).put("enabled",value)
        "rules" -> put("disabled",!value)
        else -> put("enabled",value)
    }
}

private fun JSONObject.keyText(key:String,alt:String):String {
    val a=optJSONArray(key) ?: optJSONArray(alt) ?: return ""
    return (0 until a.length()).joinToString("，") { a.optString(it) }
}

@Composable fun Plugins(vm:Tavern,pick:(String)->Unit) {
    var kind by remember {mutableStateOf("world")}
    val tabs=mapOf("world" to "世界书","rules" to "正则","scripts" to "酒馆助手")
    val emptyGlobal=kind=="world" && !vm.hasBook
    val rows=if(emptyGlobal)emptyList() else if(kind=="world")vm.book().list("world") else vm.role.list(kind)
    val save=LocalSaveFile.current
    var query by remember(kind,vm.hasBook,vm.bookId) {mutableStateOf("")}
    var vars by remember { mutableStateOf(false) }
    val active=vm.output.optJSONArray("activeKeys") ?: JSONArray()
    val matched=(0 until active.length()).map {active.optString(it)}.toSet()
    fun move(i:Int,j:Int) {
        if(kind=="world") {
            vm.changeBook { book->
                val a=book.getJSONArray("world")
                val left=a.getJSONObject(i)
                val right=a.getJSONObject(j)
                a.put(i,right.put("displayIndex",i))
                a.put(j,left.put("displayIndex",j))
            }
            return
        }
        vm.editRole { c->
            val a=c.getJSONArray(kind)
            val temp=a.get(i)
            a.put(i,a.get(j))
            a.put(j,temp)
        }
    }
    val master=vm.role.optBoolean(kind+"On",true)
    var editing by remember {mutableIntStateOf(-2)}
    var approve by remember {mutableIntStateOf(-1)}
    fun enable(i:Int,on:Boolean) {
        if(kind=="world")vm.changeBook{it.getJSONArray(kind).getJSONObject(i).setEnabled(kind,on)}
        else vm.editRole { it.getJSONArray(kind).getJSONObject(i).setEnabled(kind,on) }
    }
    Column(Modifier.fillMaxSize()) {
        Heading(vm,"插件管理",vm.role.name()) {
            TextButton(onClick={pick(if(kind=="world" && vm.globalBooks)"globalWorld" else kind)},enabled=!vm.busy){Text("导入")}
            Action(I.FileUpload,"导出",!vm.busy && rows.isNotEmpty()){save(kind)}
            if(!emptyGlobal)Action(I.Add,"新建",!vm.busy){editing=-1}
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            tabs.forEach { (k,title) ->
                FilterChip(kind==k,{kind=k},label={Text(title)},enabled=!vm.busy)
            }
        }
        if(rows.size>3) Box(Modifier.padding(horizontal=16.dp)) {SearchField(query,"搜索名称、关键词或内容"){query=it}}
        key(kind,vm.hasBook,vm.bookId) {
            LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                if(kind=="world") item { WorldBookControls(vm) }
                if(!emptyGlobal)item {
                    Toggle(if(kind=="world")"当前角色扫描世界书" else "启用"+tabs[kind]+" · "+rows.size+" 项",master,!vm.busy) { value ->
                        vm.editRole { it.put(kind+"On",value) }
                    }
                    Note(when(kind) {
                        "world" -> "本书 "+rows.size+" 条 · 命中 "+rows.indices.count{vm.bookId+":"+it in matched}+" 条 · 全部用量 "+vm.output.optInt("worldTokens")+" / "+vm.output.optInt("worldBudget")+" tokens"
                        "rules" -> "按列表顺序执行。支持酒馆正则 JSON 和 /表达式/gi，捕获组用 $1 引用。"
                        else -> "运行受信任的逻辑脚本，支持消息事件、聊天变量和按钮。无网页、DOM 或远程模块。每次事件重新执行脚本。"
                    })
                }
                if(kind=="rules") Presets.active(vm.settings)?.let{preset->
                    item {
                        val rules=Presets.rules(preset)
                        OutlinedButton({vm.presetTab=4;vm.screen=Screen.Preset},Modifier.fillMaxWidth()) {
                            Text("预设正则 · "+rules.count{!it.optBoolean("disabled")}+" / "+rules.size+"   管理")
                        }
                    }
                }
                if (kind=="scripts") item {
                    TextButton({vars=true}){Text("编辑当前对话变量")}
                    SelectionContainer { Note(vm.role.current().getJSONObject("vars").toString(2).take(3000)) }
                }
                val shown=rows.indices.filter {query.isBlank() || rows[it].toString().contains(query,true)}
                if(!emptyGlobal && shown.isEmpty()) item { Text(if(rows.isEmpty())"点击右上角加号新建，或从文件导入" else "没有匹配的条目",color=Muted) }
                items(shown) { i ->
                    val row=rows[i]
                    val title = when(kind) {
                        "world" -> row.str("comment").ifBlank { row.str("name") }
                        "rules" -> row.str("scriptName")
                        else -> row.str("name")
                    }
                    Surface(shape=Rounded,color=Panel) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text(title.ifBlank { tabs[kind]+" "+(i+1) },Modifier.weight(1f),fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
                                Action(I.Edit,"编辑内容",!vm.busy){editing=i}
                                Switch(row.enabled(kind),{on ->
                                    if(kind=="scripts" && on) approve=i else enable(i,on)
                                },enabled=!vm.busy)
                            }
                            if(kind=="world") Text((if(vm.bookId+":"+i in matched)"已命中  ·  " else "")+(if(row.optBoolean("constant"))"常驻" else row.keyText("key","keys")),fontSize=13.sp,color=Copper)
                            if(kind=="world") {
                                val entry=WorldBooks.normalize(row,i)
                                Note((WorldBooks.positions[entry.optInt("position")]?:"")+" · 顺序 "+entry.optInt("order")+" · "+(if(entry.optBoolean("useProbability",true))entry.optInt("probability",100) else 100)+"%")
                            }
                            if(kind=="world")Row(verticalAlignment=Alignment.CenterVertically){
                                TextButton({
                                    vm.changeBook { dest->
                                        val copy=WorldBooks.normalize(row.copyJson(),i)
                                        copy.put("comment",title.ifBlank{"条目"}+" 副本").put("disable",true).put("enabled",false)
                                        WorldBooks.append(dest,copy)
                                    }
                                },enabled=!vm.busy){Text("复制条目")}
                                Spacer(Modifier.weight(1f))
                                SmallAction(I.ArrowUpward,"上移",i>0 && !vm.busy && query.isBlank()){move(i,i-1)}
                                SmallAction(I.ArrowDownward,"下移",i<rows.lastIndex && !vm.busy && query.isBlank()){move(i,i+1)}
                            }
                            if(kind=="rules" && rows.size>1) Row(verticalAlignment=Alignment.CenterVertically) {
                                Note("顺序 "+(i+1))
                                SmallAction(I.ArrowUpward,"上移",i>0 && !vm.busy){move(i,i-1)}
                                SmallAction(I.ArrowDownward,"下移",i<rows.lastIndex && !vm.busy){move(i,i+1)}
                            }
                            Text(if(kind=="rules") row.str("findRegex")+"  →  "+row.str("replaceString") else row.str("content"),
                                maxLines=3,overflow=TextOverflow.Ellipsis,color=Muted,fontSize=14.sp,lineHeight=20.sp)
                            if(kind=="scripts" && row.enabled(kind) && master) {
                                Row(Modifier.horizontalScroll(rememberScrollState())) {
                                    buttons(row).ifEmpty {listOf("运行一次")}.forEach { name ->
                                        TextButton({vm.runScript(i,name)},enabled=!vm.busy) { Text(name) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if(vars) EditText("编辑对话变量",vm.role.current().getJSONObject("vars").toString(2),"JSON 对象",{vars=false}){raw->
        vm.editRole { it.current().put("vars",JSONObject(raw)) }
    }
    if(approve>=0) {
        val index=approve
        Confirm("启用此脚本？","脚本可以读取和修改当前对话、变量及后续发送给模型的内容。请先核对源码，只启用可信脚本。",{approve=-1}) {
            enable(index,true)
        }
    }
    if(editing>=-1) {
        val index=editing
        if(kind=="world") WorldEditor(vm,rows.getOrNull(index),index,{editing=-2}) {value->
            vm.changeBook { book->
                val target=book.getJSONArray("world")
                when {
                    value==null -> target.remove(index)
                    index<0 -> WorldBooks.append(book,value)
                    else -> target.put(index,value)
                }
            }
            editing=-2
        } else PluginEditor(vm,kind,rows.getOrNull(index),{editing=-2}) { value ->
            vm.editRole {
                val target=it.getJSONArray(kind)
                if(value==null) target.remove(index)
                else if(index<0) target.put(value)
                else target.put(index,value)
            }
            editing=-2
        }
    }
}

@Composable fun PluginEditor(vm:Tavern,kind:String,old:JSONObject?,close:()->Unit,save:(JSONObject?)->Unit) {
    val data=remember { old?.copyJson() ?: JSONObject() }
    val nameKey=when(kind) { "rules"->"scriptName";else->"name" }
    var title by remember { mutableStateOf(data.str(nameKey).ifBlank {data.str("name")}) }
    var content by remember { mutableStateOf(data.str(if(kind=="rules")"replaceString" else "content")) }
    var find by remember { mutableStateOf(data.str("findRegex")) }
    val placement=data.optJSONArray("placement") ?: JSONArray().put(2)
    val ids=(0 until placement.length()).map {placement.optInt(it)}
    var user by remember { mutableStateOf(1 in ids) }
    var ai by remember { mutableStateOf(2 in ids) }
    var world by remember { mutableStateOf(5 in ids) }
    var display by remember { mutableStateOf(data.optBoolean("markdownOnly")) }
    var prompt by remember { mutableStateOf(data.optBoolean("promptOnly")) }
    var sample by remember {mutableStateOf("")}
    var result by remember {mutableStateOf("")}
    val scope=rememberCoroutineScope()
    var delete by remember { mutableStateOf(false) }
    val valid=when(kind) {
        "rules" -> find.isNotBlank() && (user || ai || world)
        else -> content.isNotBlank()
    }
    AlertDialog(onDismissRequest=close,title={Text(if(old==null)"新建条目" else "编辑条目")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Field("名称",title){title=it}
            when(kind) {
                "rules" -> {
                    Field("查找表达式",find,2){find=it}
                    Field("替换文本",content,3){content=it}
                    Field("测试原文",sample,2){sample=it}
                    TextButton({
                        scope.launch { result=runCatching{vm.regexTest(find,content,sample)}.getOrElse{it.message?:"执行失败"} }
                    },enabled=find.isNotBlank()){Text("测试替换")}
                    if(result.isNotEmpty()) SelectionContainer {Text(result,color=Pine)}
                    Toggle("用户输入",user){user=it}
                    Toggle("角色回复",ai){ai=it}
                    Toggle("世界书内容",world){world=it}
                    HorizontalDivider()
                    Note("以下两项都关闭时，规则直接改写新消息。")
                    Toggle("显示时处理",display){display=it}
                    Toggle("发送给模型时处理",prompt){prompt=it}
                }
                else -> {
                    Field("JavaScript 逻辑",content,8){content=it}
                    Note("修改后需重新启用。脚本可使用 getChatMessages、getVariables、replaceVariables 和 eventOn 等接口。")
                }
            }
        }
    },confirmButton={TextButton(onClick={
        data.put(nameKey,title)
        when(kind) {
            "rules" -> {
                val places=JSONArray(ids.filterNot {it in listOf(1,2,5)})
                if(user) places.put(1)
                if(ai) places.put(2)
                if(world) places.put(5)
                data.put("findRegex",find).put("replaceString",content).put("placement",places)
                    .put("markdownOnly",display).put("promptOnly",prompt)
            }
            else -> data.put("content",content).put("enabled",false)
        }
        save(data)
    },enabled=valid){Text("保存")}},dismissButton={Row {
        if(old!=null) TextButton(onClick={delete=true}) { Text("删除",color=MaterialTheme.colorScheme.error) }
        TextButton(onClick=close){Text("取消")}
    }})
    if(delete) Confirm("删除条目？","此操作无法撤销。",{delete=false}){save(null)}
}

