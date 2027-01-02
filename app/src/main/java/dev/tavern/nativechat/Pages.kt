package dev.tavern.nativechat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

@Composable fun Note(text:String) {
    Text(text,color=Muted,fontSize=13.sp,lineHeight=20.sp)
}

@Composable fun Field(label:String,value:String,lines:Int=1,secret:Boolean=false,change:(String)->Unit) {
    OutlinedTextField(value,change,modifier=Modifier.fillMaxWidth(),label={Text(label)},
        singleLine=lines==1,minLines=lines,maxLines=if(lines==1) 1 else 12,
        shape=androidx.compose.foundation.shape.RoundedCornerShape(13.dp),
        keyboardOptions=if(secret) androidx.compose.foundation.text.KeyboardOptions(keyboardType=KeyboardType.Password)
            else androidx.compose.foundation.text.KeyboardOptions.Default,
        visualTransformation=if(secret) PasswordVisualTransformation() else VisualTransformation.None)
}

@Composable
internal fun SecondaryModelField(vm:Tavern,label:String,model:String,change:(String)->Unit) {
    val scope=rememberCoroutineScope()
    var models by remember { mutableStateOf(emptyList<String>()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var pick by remember { mutableStateOf(false) }
    fun fetch() {
        val first=models.isEmpty()
        loading=true
        error=""
        scope.launch {
            try {
                models=vm.configuredModels()
                if(first)pick=true
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) {
                error=(if(e is Model.ResponseError)e.message else null) ?: "获取失败，请检查已保存的接口和密钥，或手动填写模型名。"
            } finally { loading=false }
        }
    }
    Field("$label（留空跟随对话模型）",model,change=change)
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedButton({if(models.isEmpty())fetch() else pick=true},enabled=!loading && !vm.busy) {
            Text(if(models.isEmpty())"获取模型" else "选择模型")
        }
        TextButton({change("")},enabled=model.isNotEmpty()){Text("跟随对话模型")}
    }
    Note("使用已保存的接口和密钥。当前模型为 "+model.trim().ifBlank { vm.settings.str("model").ifBlank { "未设置" } })
    if(!pick && loading)LinearProgressIndicator(Modifier.fillMaxWidth())
    if(!pick && error.isNotEmpty())Note(error)
    if(pick) {
        var keyword by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest={pick=false},title={Text("选择$label")},text={
            Column {
                SearchField(keyword,"搜索模型"){keyword=it}
                if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(error.isNotEmpty())Note(error)
                val matches=models.filter { it.contains(keyword.trim(),true) }
                if(matches.isEmpty())Note("没有匹配的模型")
                LazyColumn(Modifier.heightIn(max=360.dp)) {
                    items(matches) { id->
                        Text(id,Modifier.fillMaxWidth().clickable { change(id);pick=false }.padding(12.dp))
                    }
                }
            }
        },confirmButton={TextButton(::fetch,enabled=!loading){Text("刷新")}},
            dismissButton={TextButton({pick=false}){Text("关闭")}})
    }
}

@Composable fun Form(vm:Tavern,title:String,save:()->Unit,actions:@Composable RowScope.()->Unit={},
    floatingAction:(@Composable ()->Unit)?=null,
    body:@Composable ColumnScope.()->Unit) {
    Column {
        Heading(vm,title) { actions();TextButton(save,enabled=!vm.busy) { Text("保存") } }
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(20.dp,10.dp,20.dp,if(floatingAction==null)32.dp else 96.dp),
                verticalArrangement=Arrangement.spacedBy(14.dp),content=body)
            if(floatingAction!=null)Box(Modifier.align(Alignment.BottomCenter).padding(bottom=18.dp)){floatingAction()}
        }
    }
}

@Composable fun Toggle(label:String,on:Boolean,enabled:Boolean=true,change:(Boolean)->Unit) {
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f),fontWeight=FontWeight.Medium)
        Switch(on,change,enabled=enabled)
    }
}

@Composable fun ModePicker(label:String,value:String,options:Map<String,String>,enabled:Boolean=true,select:(String)->Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable(enabled=enabled) { open=true }.padding(vertical=7.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Text(label,fontSize=15.sp,fontWeight=FontWeight.Medium)
        Spacer(Modifier.width(12.dp))
        Text(options[value].orEmpty(),Modifier.weight(1f),color=Pine,fontSize=14.sp,
            textAlign=androidx.compose.ui.text.style.TextAlign.End)
        Icon(I.ArrowDropDown,null,tint=Pine)
    }
    if(open) AlertDialog(onDismissRequest={open=false},title={Text(label)},text={
        LazyColumn {
            items(options.keys.toList()) { id ->
                Row(Modifier.fillMaxWidth().clickable { open=false;select(id) }.padding(vertical=13.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    RadioButton(selected=id==value,onClick=null)
                    Spacer(Modifier.width(12.dp))
                    Text(options.getValue(id),fontSize=15.sp)
                }
            }
            if(options.containsKey("strict_tools")) item {
                Note("半严格会把中途的系统消息转为用户消息。严格还会在需要时补一条用户开场。保留工具仅保留消息中的工具字段。")
            }
        }
    },confirmButton={TextButton({open=false}){Text("取消")}})
}

private const val relayTitle="低价AI中转站，稳定，便宜，全面"
private const val relayUrl="https://api.astrainy.com/sign-up?aff=ddWN"

@Composable
private fun RelayBanner(onOpenFailed:()->Unit) {
    val links=LocalUriHandler.current
    Surface(onClick={
        try { links.openUri(relayUrl) } catch (_:IllegalArgumentException) { onOpenFailed() }
    },modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(12.dp),
        color=Mist,contentColor=MaterialTheme.colorScheme.onPrimaryContainer) {
        Row(Modifier.heightIn(min=48.dp).padding(horizontal=12.dp,vertical=8.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Text("广告",Modifier.background(Pine,RoundedCornerShape(5.dp)).padding(horizontal=6.dp,vertical=2.dp),
                color=MaterialTheme.colorScheme.onPrimary,style=MaterialTheme.typography.labelSmall)
            // Keep the marquee wider than the settings panel even on tablets.
            Text(remember { ("$relayTitle　·　").repeat(4) },
                Modifier.weight(1f).clearAndSetSemantics { contentDescription=relayTitle }
                    .basicMarquee(iterations=Int.MAX_VALUE,initialDelayMillis=0,repeatDelayMillis=0,
                        spacing=MarqueeSpacing(0.dp),velocity=32.dp),
                maxLines=1,softWrap=false,fontSize=14.sp,fontWeight=FontWeight.Medium)
            Icon(Icons.AutoMirrored.Rounded.OpenInNew,"在浏览器中打开",Modifier.size(17.dp))
        }
    }
}

@Composable fun Settings(vm:Tavern) {
    val cfg = vm.settings
    var defaults by remember { mutableStateOf(false) }
    if(defaults)ConversationSettings(vm,true){defaults=false}
    var appearance by remember { mutableStateOf(false) }
    var backup by remember { mutableStateOf(false) }
    if (appearance) AppearanceSheet { appearance=false }
    if (backup) BackupChoices(vm,null) { backup=false }
    var api by remember { mutableStateOf(CompletionApi.from(cfg)) }
    var post by remember { mutableStateOf(PromptProcessing.mode(cfg)) }
    var user by remember { mutableStateOf(cfg.str("user")) }
    var url by remember { mutableStateOf(cfg.str("url")) }
    var model by remember { mutableStateOf(cfg.str("model")) }
    var secret by remember { mutableStateOf("") }
    var clear by remember { mutableStateOf(false) }
    var system by remember { mutableStateOf(cfg.str("system")) }
    var temp by remember { mutableStateOf(cfg.optDouble("temperature",0.8).toString()) }
    var limit by remember { mutableStateOf(cfg.optInt("limit",40).toString()) }
    var depth by remember { mutableStateOf(cfg.optInt("scanDepth",4).toString()) }
    var stream by remember { mutableStateOf(cfg.optBoolean("stream",true)) }
    var picker by remember { mutableStateOf(false) }
    var keyword by remember { mutableStateOf("") }
    var persona by remember { mutableStateOf(cfg.str("persona")) }
    var tokens by remember { mutableStateOf(cfg.str("max_tokens")) }
    var probability by remember { mutableStateOf(cfg.str("top_p")) }
    var recursive by remember { mutableStateOf(cfg.optBoolean("recursive")) }
    var advanced by remember { mutableStateOf(false) }
    Form(vm,"设置",{
        val t=temp.toDoubleOrNull()
        val n=limit.toIntOrNull()
        val d=depth.toIntOrNull()
        if(tokens.isNotBlank() && (tokens.toIntOrNull() ?: 0)<=0) vm.notice="回复长度需为正整数"
        else if(probability.isNotBlank() && (probability.toDoubleOrNull() ?: -1.0) !in 0.0..1.0) vm.notice="Top P 需在 0 到 1 之间"
        else if (t==null || t !in 0.0..2.0 || n==null || n !in 1..500 || d==null || d !in 0..1000)
            vm.notice="温度范围为 0–2，消息数范围为 1–500"
        else vm.saveSettings(JSONObject().put("api",api.id).put(PromptProcessing.key,post)
            .put("url",url.trim()).put("user",user.trim()).put("model",model.trim())
            .put("persona",persona).put("max_tokens",tokens.toIntOrNull()).put("recursive",recursive)
            .put("top_p",probability.toDoubleOrNull()).put("temperature",t).put("limit",n).put("scanDepth",d).put("stream",stream).put("system",system),secret,clear)
    }) {
        val saved=cfg.str("secret").isNotBlank() && url.trim()==cfg.str("url")
        fun reset() { vm.networkStatus="";vm.fetched=emptyList();picker=false }
        GeneralSettings(vm,{appearance=true},{backup=true})
        Surface(onClick={defaults=true},enabled=!vm.busy,shape=Rounded,color=Panel,modifier=Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                Icon(I.Tune,null,tint=Pine)
                Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                    Text("会话默认设置",fontWeight=FontWeight.SemiBold)
                    Note("默认预设、正则与长对话压缩")
                }
                Icon(I.ChevronRight,null,tint=Muted)
            }
        }
        Section("OpenAI 兼容接口") {
            RelayBanner { vm.notice="无法打开链接，请检查是否已安装浏览器" }
            ModePicker("API",api.id,CompletionApi.entries.associate { it.id to it.label },!vm.busy) { id ->
                api=CompletionApi.entries.first { it.id==id }
                reset()
            }
            HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
            ModePicker("提示词后处理",post,PromptProcessing.labels) { post=it }
            val preset=Presets.active(cfg)
            if(preset!=null && !preset.isNull(PromptProcessing.key)) {
                val overrideLabel=PromptProcessing.labels[PromptProcessing.mode(preset)]
                Note("当前预设优先使用「"+overrideLabel+"」。在预设的「参数」中选「跟随模型设置」可使用这里的选择。")
            }
            Field("HTTPS 地址",url){url=it;reset()}
            val path=remember(url,api){runCatching{Model.endpoint(url,api).encodedPath}.getOrNull()}
            Note(if(path==null)"可填写 HTTPS 基础地址或完整补全地址" else "请求路径  "+path)
            Field(if(saved) "API 密钥 · 已加密保存" else "API 密钥",secret,secret=true){secret=it;clear=false;reset()}
            if(saved) Toggle("移除已存密钥",clear){clear=it;if(it)secret="";reset()}
            if(!saved && cfg.str("secret").isNotEmpty()) Note("地址已更改，需重新输入密钥。")
            Field("模型 ID",model){model=it;vm.networkStatus=""}
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                OutlinedButton({
                    if(vm.fetched.isEmpty()) vm.inspectModel(url,model,secret,clear,true,api)
                    picker=true
                },Modifier.weight(1f),enabled=!vm.busy){Text(if(vm.fetched.isEmpty())"获取模型" else "选择模型")}
                FilledTonalButton({vm.inspectModel(url,model,secret,clear,false,api)},Modifier.weight(1f),
                    enabled=!vm.busy && model.isNotBlank()){Text("测试连接")}
            }
            if(vm.busy) TextButton({vm.stop()}){Text("取消请求")}
            else if(vm.networkStatus.isNotBlank()) Text(vm.networkStatus,color=Pine,fontSize=14.sp)
            Note("测试会向当前模型发送一条简短请求，可能产生费用。")
        }
        Section("用户设定") {
            Field("你的称呼",user){user=it}
            Field("你的人设",persona,2){persona=it}
        }
        TextButton(onClick={advanced=!advanced}){ Text(if(advanced)"收起高级设置" else "高级设置") }
        if(advanced) {
            Toggle("流式显示回复",stream){stream=it}
            Field("系统提示词",system,3){system=it}
            Field("温度 · 0 到 2",temp){temp=it}
            Field(if(api==CompletionApi.TEXT)"回复上限 · tokens，留空默认 512" else "回复上限 · tokens，留空跟随服务",tokens){tokens=it}
            Field("Top P · 可留空",probability){probability=it}
            Toggle("递归匹配世界书",recursive){recursive=it}
            Field("发送最近几条消息",limit){limit=it}
            Field("世界书默认扫描消息数",depth){depth=it}
        }
    }
    if(picker && vm.fetched.isNotEmpty()) {
        AlertDialog(onDismissRequest={picker=false},title={Text("选择模型")},text={
            Column {
                SearchField(keyword,"搜索模型"){keyword=it}
                LazyColumn(Modifier.heightIn(max=360.dp)) {
                    items(vm.fetched.filter {it.contains(keyword,true)}) { id ->
                        Text(id,Modifier.fillMaxWidth().clickable {model=id;picker=false;keyword="";vm.networkStatus=""}.padding(12.dp))
                    }
                }
            }
        },confirmButton={TextButton({vm.inspectModel(url,model,secret,clear,true,api)}){Text("刷新")}},
            dismissButton={TextButton({picker=false}){Text("关闭")}})
    }
}

@Composable fun Section(title:String,content:@Composable ColumnScope.()->Unit) {
    Surface(color=Panel,shape=Rounded,modifier=Modifier.fillMaxWidth()) {
        Column(Modifier.padding(17.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text(title,fontWeight=FontWeight.SemiBold,fontSize=16.sp,color=Pine)
            content()
        }
    }
}

@Composable fun Confirm(title:String,desc:String,dismiss:()->Unit,go:()->Unit) {
    AlertDialog(onDismissRequest=dismiss,title={Text(title)},text={Text(desc)},confirmButton={
        TextButton(onClick={dismiss();go()}){Text("确认",color=MaterialTheme.colorScheme.error)}
    },dismissButton={TextButton(onClick=dismiss){Text("取消")}})
}

@Composable fun Profile(vm:Tavern) {
    val fresh = vm.creatingRole
    val firstChat = !fresh && vm.role.currentOrNull()==null
    var data by remember { mutableStateOf(if(fresh) JSONObject() else vm.role.profile().copyJson()) }
    var translationOpen by remember { mutableStateOf(false) }
    var applied by remember { mutableStateOf<CardTranslationTask?>(null) }
    val task=if(fresh)null else vm.cardTranslations.find(vm.role.str("id"))
    var clear by remember { mutableStateOf(false) }
    var saveWithoutRetry by remember { mutableStateOf<(() -> Unit)?>(null) }
    var greetings by remember { mutableStateOf<List<String>?>(null) }
    val savedTranslation=!fresh && vm.role.has(TRANSLATION_STATE)
    fun openTranslation() {
        val appliedTask=applied
        if(task?.running!=true && appliedTask!=null && appliedTask.applyProfile(appliedTask.original.profile()).toString()!=data.toString())
            vm.notice="请先保存手动修改，再继续翻译。"
        else translationOpen=true
    }
    var remove by remember { mutableStateOf(false) }
    fun submit(start:Boolean) {
        fun commit() {
            if(fresh) vm.add(data)
            else if(!start) vm.saveProfile(data,applied) { applied=null }
            else {
                val options=JSONObject().put("profile",data).greetings(vm.settings.str("user"))
                if(options.size>1)greetings=options else vm.saveProfile(data,applied,newGreeting=0)
            }
        }
        if (data.str("name").isBlank()) vm.notice="请填写角色名称"
        else if(applied!=null && task!=null && task!==applied) {
            if(task.running)translationOpen=true else saveWithoutRetry=::commit
        }
        else commit()
    }
    Form(vm,if(fresh)"新建角色" else "角色设定",{submit(false)},actions={
        if(!fresh)TranslationButton("翻译角色卡",!vm.busy && applied?.result==null,task!=null,::openTranslation)
    },floatingAction=if(fresh)null else ({
        Button({submit(true)},enabled=!vm.busy,modifier=Modifier.heightIn(min=54.dp),
            elevation=ButtonDefaults.buttonElevation(defaultElevation=6.dp,pressedElevation=2.dp),
            contentPadding=PaddingValues(horizontal=26.dp,vertical=12.dp)) {
            Icon(I.AddComment,null,Modifier.size(21.dp))
            Spacer(Modifier.width(9.dp))
            Text("新会话",fontSize=16.sp,fontWeight=FontWeight.SemiBold)
        }
    })) {
        val pick=LocalPickFile.current
        val save=LocalSaveFile.current
        if(!fresh) Row(verticalAlignment=Alignment.CenterVertically) {
            Portrait(vm,vm.role,64)
            TextButton({pick("avatar")}){Text("更换头像")}
            TextButton({save("role")}){Text("导出角色卡")}
        }
        if(savedTranslation || applied!=null || task?.ready!=null) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                val pending=task?.remaining ?: vm.role.pendingTranslation()
                if(pending.isNotEmpty() && task==applied)
                    TextButton(::openTranslation,enabled=!vm.busy){Text("继续翻译（${pending.size} 项待译）")}
                Spacer(Modifier.weight(1f))
                TextButton({clear=true},enabled=!vm.busy && task?.running!=true){Text("清空翻译",color=MaterialTheme.colorScheme.error)}
            }
        }
        if(firstChat && applied==null)Note("角色已加入角色库。点「保存」保留修改，点「新会话」开始第一段对话。")
        if(applied!=null)Note("译文已填入。点「保存」保留修改，已有对话保持不变。")
        if(task!=null && task!==applied)Row(verticalAlignment=Alignment.CenterVertically) {
            Text(task.status,Modifier.weight(1f),color=Pine,fontSize=14.sp)
            TextButton(::openTranslation){Text(if(task.result==null)"查看任务" else "查看译文")}
        }
        Note("可使用 {{char}} 和 {{user}} 代表角色和你的称呼。开场白只应用于新对话。")
        for ((k,label) in listOf("name" to "角色名称","description" to "角色描述","first_mes" to "开场白",
            "personality" to "性格","scenario" to "场景","mes_example" to "对话示例","system_prompt" to "角色系统提示",
            "post_history_instructions" to "历史记录后的指令")) {
            var text by remember(data,k) { mutableStateOf(data.str(k)) }
            if(fresh)data.put(k,text)
            Field(label,text,if(k=="name") 1 else 3){text=it;data.put(k,it)}
        }
        var alternate by remember(data) {mutableStateOf(data.optJSONArray("alternate_greetings")?.let { a->
            (0 until a.length()).joinToString("\n---\n"){a.optString(it)}
        }.orEmpty())}
        Field("备用开场白 · 单独一行 --- 分隔",alternate,3){v->
            alternate=v
            data.put("alternate_greetings",JSONArray(v.split(Regex("(?m)^---$")).map(String::trim).filter { it.isNotEmpty() }))
        }
        if(!fresh) TextButton(onClick={remove=true}) {Text("删除角色和对话",color=MaterialTheme.colorScheme.error)}
    }
    if(translationOpen)ProfileTranslation(vm,applied?.original?.profile() ?: data,task,{translationOpen=false}) {
        applied=it
        data=it.applyProfile(data)
    }
    saveWithoutRetry?.let { commit->
        Confirm("只保存编辑页内容？","新的补译结果还没应用。确认将放弃这次补译进度，保留编辑页中的译文和手动修改。取消后可先查看补译结果。",
            {saveWithoutRetry=null},commit)
    }
    greetings?.let { options->
        GreetingPicker(options,{greetings=null},"开始后会保存当前设定，已有对话会保留在历史中。") { index->
            vm.saveProfile(data,applied,newGreeting=index)
        }
    }
    if(clear)Confirm("清空翻译？",if(savedTranslation)
        "将立即恢复首次翻译前的角色设定和卡内世界书，之后的修改及翻译进度会丢失。已有对话和头像保留。"
        else "将移除译文和翻译进度，恢复翻译前的设定。已有对话和头像保留。",{clear=false}) {
        if(savedTranslation)vm.clearTranslation(vm.role.str("id")) { data=it;applied=null }
        else if(task?.running!=true) {
            applied?.let { data=it.original.profile().copyJson() }
            applied=null
            if(task!=null)vm.cardTranslations.remove(task)
        }
    }
    if(remove) Confirm("删除角色？","该角色的所有聊天记录和插件配置都将删除。",{remove=false},vm::removeRole)
}

@Composable fun History(vm:Tavern) {
    val rows=vm.role.list("chats")
    val pick=LocalPickFile.current
    var start by remember {mutableStateOf(false)}
    var edit by remember {mutableIntStateOf(-1)}
    var remove by remember {mutableIntStateOf(-1)}
    if(start) NewChat(vm){start=false}
    if(edit in rows.indices) {
        val i=edit
        EditText("重命名对话",rows[i].label(),"对话名称",{edit=-1}) {t->
            vm.editRole {it.list("chats")[i].put("title",t.trim())}
        }
    }
    if(remove in rows.indices) {
        val i=remove
        val user=vm.settings.str("user")
        Confirm("删除这段对话？","删除后无法恢复。",{remove=-1}){
            vm.editRole {c->
                c.getJSONArray("chats").remove(i)
                if(c.list("chats").isEmpty()) c.newChat(user)
            }
        }
    }
    Column {
        Heading(vm,"历史对话",vm.role.name()) {
            TextButton({pick("chat")},enabled=!vm.busy){Text("导入")}
            TextButton({start=true},enabled=!vm.busy){Text("新对话")}
        }
        LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            itemsIndexed(rows) { index,c ->
                Surface(onClick={
                    vm.lastFailure=""
                    vm.editRole(Screen.Chat){it.openChat(index)}
                },enabled=!vm.busy,shape=Rounded,color=if(index==0) Mist else Panel) {
                    Column(Modifier.fillMaxWidth().padding(18.dp)) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text(c.label(),Modifier.weight(1f),fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Action(I.Edit,"重命名",!vm.busy){edit=index}
                            Action(I.DeleteOutline,"删除对话",!vm.busy){remove=index}
                        }
                        val locale=androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
                        val time=SimpleDateFormat("yyyy.MM.dd  HH:mm",locale).format(Date(c.getLong("time")))
                        Note((if(index==0)"当前 · " else "")+time+" · "+c.list("messages").size+" 条")
                        Spacer(Modifier.height(8.dp))
                        Text(chatText(c.snippet(ReplyBody.enabled(Presets.ruleSource(vm.settings,c)))),maxLines=2,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable fun Preview(vm:Tavern) {
    val active=vm.preview.optJSONArray("active")
    val api=CompletionApi.from(vm.preview)
    val rows=remember(vm.preview){vm.preview.list("prompt")}
    val text=remember(vm.preview){if(api==CompletionApi.TEXT) CompletionApi.textPrompt(rows) else null}
    Column {
        Heading(vm,"提示词预览",if(vm.draft.isBlank()) "根据已保存的消息计算" else "含当前草稿，未运行发送事件脚本")
        LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            item {
                Text(api.label+" · 后处理「"+PromptProcessing.labels[PromptProcessing.mode(vm.preview)]+"」",color=Pine,fontWeight=FontWeight.Medium)
                if(vm.preview.has("tokenCount")) {
                    Note("预计 "+vm.preview.optInt("tokenCount")+" tokens · 已裁剪 "+vm.preview.optInt("trimmed")+" 条历史消息")
                    if(vm.preview.optInt("recalled")+vm.preview.optInt("pinned")>0)
                        Note("永久记忆 "+vm.preview.optInt("pinned")+" 条 · 本地召回 "+vm.preview.optInt("recalled")+" 条")
                    if(vm.preview.optBoolean("overBudget")) Text("当前上下文不足，发送前需调整预设",color=MaterialTheme.colorScheme.error)
                }
                Text("命中的世界书",fontWeight=FontWeight.Bold)
                if(vm.preview.optInt("worldTokens")>0 || vm.preview.optBoolean("worldOverflow"))
                    Note("世界书用量 "+vm.preview.optInt("worldTokens")+" / "+vm.preview.optInt("worldBudget")+" tokens"+
                        if(vm.preview.optBoolean("worldOverflow"))" · 预算不足，已跳过部分条目" else "")
                Note(if(active==null || active.length()==0) "暂无" else (0 until active.length()).joinToString(" · "){active.optString(it)})
            }
            if(text!=null) item {
                Surface(shape=Rounded,color=Panel) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("发送文本",color=Pine,fontWeight=FontWeight.Bold)
                        Spacer(Modifier.height(5.dp))
                        SelectionContainer {Text(text,lineHeight=23.sp)}
                    }
                }
            } else items(rows) { m ->
                Surface(shape=Rounded,color=Panel) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(when(m.str("role")){"user"->"用户";"system"->"系统";else->"角色"},color=Pine,fontWeight=FontWeight.Bold)
                        Spacer(Modifier.height(5.dp))
                        SelectionContainer {Text(m.str("content"),lineHeight=23.sp)}
                    }
                }
            }
        }
    }
}

