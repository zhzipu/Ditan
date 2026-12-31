package dev.tavern.nativechat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import org.json.JSONObject
import kotlinx.coroutines.launch

@Composable fun Chat(vm:Tavern, state:LazyListState=rememberLazyListState()) {
    val appearance=LocalAppearance.current
    val c=vm.role
    val chat=c.current()
    val rows=remember(chat){chat.list("messages")}
    val shown=vm.output.optJSONArray("display")
    val bodyOnly=remember(vm.settings,chat){ReplyBody.enabled(Presets.ruleSource(vm.settings,chat))}
    val cards=if(appearance.nativeCards) remember(c,vm.settings,rows) { vm.cardSession(rows) } else null
    val context=LocalContext.current
    val save=LocalSaveFile.current
    var menu by remember {mutableStateOf(false)}
    var tools by remember {mutableStateOf(false)}
    var selected by remember { mutableIntStateOf(-1) }
    var dialog by remember { mutableStateOf("") }
    val scope=rememberCoroutineScope()
    val canSend=!vm.busy
    val streaming=vm.generating
    val awayFromLatest by remember(state) { derivedStateOf { state.canScrollBackward } }
    val density=LocalDensity.current
    val scrollBar=remember(state,density){ChatScrollBar(density.density)}
    val completed=vm.completedReplies
    var lastSeen by remember(chat.str("id")) { mutableIntStateOf(completed) }
    LaunchedEffect(rows.size,streaming,chat.str("id"),completed) {
        val newReply=lastSeen!=completed
        lastSeen=completed
        state.scrollToItem(0)
        if(newReply && appearance.readFromStart && rows.lastOrNull()?.str("role")=="assistant") {
            state.alignReplyStart()
        }
    }
    fun copy(text:String) {
        val clipboard=context.getSystemService(android.content.ClipboardManager::class.java)
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("对话",text))
        if(android.os.Build.VERSION.SDK_INT<33) vm.notice="已复制"
    }
    fun text(i:Int):String {
        if(shown!=null && !shown.isNull(i))return shown.optString(i)
        val raw=rows[i].str("content")
        return if(bodyOnly && rows[i].str("role")=="assistant")ReplyBody.extract(raw) else raw
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(4.dp,6.dp),verticalAlignment=Alignment.CenterVertically) {
            Action(Icons.AutoMirrored.Rounded.ArrowBack,"返回",canSend,vm::back)
            Row(Modifier.weight(1f).clip(Rounded).clickable(enabled=canSend){vm.openPage(Screen.Profile)},verticalAlignment=Alignment.CenterVertically) {
                Portrait(vm,c,40)
                Column(Modifier.weight(1f).padding(start=10.dp)) {
                    Text(c.name(),fontWeight=FontWeight.Bold,fontSize=18.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(if(streaming)vm.recoveryStatus.ifBlank{"正在回复…"} else vm.settings.str("model").ifBlank{"未连接模型"},fontSize=12.sp,color=Muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }
            Action(I.ArrowUpward,"回顶"){scope.launch { state.goToOldest() }}
            Action(I.History,"历史对话",canSend){vm.screen=Screen.History}
            Box {
                Action(I.MoreVert,"对话菜单",canSend){menu=true}
                DropdownMenu(menu,{menu=false}) {
                    MenuLine("新对话",I.AddComment){menu=false;dialog="new"}
                    MenuLine("会话设置",I.Tune){menu=false;dialog="session"}
                    MenuLine("角色设定",I.Person){menu=false;vm.openPage(Screen.Profile)}
                    MenuLine("世界书和插件",I.Extension){menu=false;vm.screen=Screen.Plugins}
                    MenuLine("对话补全预设",I.Tune){menu=false;vm.screen=Screen.Preset}
                    MenuLine("对话记忆",I.BookmarkBorder){menu=false;dialog="note"}
                    MenuLine("提示词预览",I.Visibility){menu=false;vm.showPreview()}
                    MenuLine("主题外观",I.Palette){menu=false;dialog="theme"}
                    MenuLine("模型设置",I.Settings){menu=false;vm.openPage(Screen.Model)}
                    MenuLine("导出对话",I.FileDownload){menu=false;save("chat")}
                }
            }
        }
        HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            // Anchor the newest item to the composer during IME animation and text field growth.
            // Keep short conversations top-aligned and all message actions in chronological order.
            LazyColumn(Modifier.fillMaxSize().nestedScroll(scrollBar),state=state,reverseLayout=true,
                contentPadding=PaddingValues(18.dp,20.dp),
                verticalArrangement=Arrangement.spacedBy(20.dp,Alignment.Top)) {
                if(streaming) item(key="streaming") {
                    Column {
                        Text(if(vm.generation==Generation.REGENERATE)"正在重新生成" else c.name(),color=Pine,fontSize=13.sp)
                        MessageText(vm.partial.substringBeforeMarkup().ifBlank{if(vm.summarizing)"正在压缩早期对话…" else if(bodyOnly)"正在生成正文…" else "…"})
                    }
                }
                items(rows.size,key={rows.lastIndex-it}) { position ->
                    val i=rows.lastIndex-position
                    val row=rows[i]
                    val mine=row.str("role")=="user"
                    val last=i==rows.lastIndex
                    val value=text(i)
                    Column(Modifier.fillMaxWidth(),horizontalAlignment=if(mine) Alignment.End else Alignment.Start) {
                        if(row.optBoolean("pinned"))Text("已标记为永久记忆",fontSize=12.sp,color=Muted)
                        if(!mine) Row(verticalAlignment=Alignment.CenterVertically) {
                            Text(c.name(),fontWeight=FontWeight.SemiBold,color=Pine,fontSize=14.sp,maxLines=1,modifier=Modifier.weight(1f,fill=false))
                            val time=row.optLong("time",if(i==0)chat.optLong("time") else 0)
                            if(time>0) Text("    "+shortDate(time),color=Muted,fontSize=11.sp)
                        }
                        if(!mine && !bodyOnly && row.str("reasoning").isNotBlank()) {
                            var visible by remember(row){mutableStateOf(false)}
                            TextButton({visible=!visible}){Text(if(visible)"收起推理" else "查看推理")}
                            if(visible) MessageText(row.str("reasoning"),color=Muted,fontSize=13.sp,lineHeight=20.sp)
                        }
                        val messageModifier=Modifier.padding(top=if(mine)0.dp else 6.dp).then(if(mine)Modifier.fillMaxWidth(.88f).wrapContentWidth(Alignment.End).clip(Rounded).background(Mist) else Modifier.fillMaxWidth())
                            .combinedClickable(enabled=canSend,onClick={},onLongClick={selected=i;dialog="options"})
                            .then(if(mine)Modifier.padding(16.dp,11.dp) else Modifier)
                        val fallback=value.ifBlank{"〔内容已隐藏〕"}
                        if(!mine && cards!=null) {
                            NativeCardMessage(cards,i,fallback,messageModifier,canSend) { choice ->
                                vm.draft=if(vm.draft.isBlank()) choice else vm.draft+"\n"+choice
                            }
                        } else MessageText(fallback,messageModifier)
                        if(last && !mine && !streaming) {
                            val variants=row.list("versions")
                            val greetings=if(i==0)c.greetings(vm.settings.str("user")) else emptyList()
                            val count=if(i==0)greetings.size else variants.size
                            val pos=if(i==0) greetings.indexOf(row.str("content")).coerceAtLeast(0) else row.optInt("selected")
                            fun move(delta:Int) {
                                val to=(pos+delta+count)%count
                                vm.editRole {
                                    if(i==0) it.current().editMessage(0,greetings[to]) else it.current().switchAnswer(to)
                                }
                            }
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
                                if(count>1) {
                                    SmallAction(I.ChevronLeft,"上一版",canSend){move(-1)}
                                    Note((pos+1).toString()+" / "+count)
                                    SmallAction(I.ChevronRight,"下一版",canSend){move(1)}
                                }
                                SmallAction(I.ContentCopy,"复制",true){copy(value)}
                                SmallAction(I.Edit,"编辑",canSend){selected=i;dialog="edit"}
                                if(i>0) SmallAction(I.Refresh,"重新生成",canSend){vm.send(Generation.REGENERATE)}
                                SmallAction(I.MoreHoriz,"消息操作",canSend){selected=i;dialog="options"}
                            }
                        }
                    }
                }
            }
            if(rows.isEmpty() && !streaming) Text("发一条消息，开始对话",Modifier.align(Alignment.Center),color=Muted)
            if(awayFromLatest) FilledTonalIconButton({scope.launch {state.animateScrollToItem(0)}},
                Modifier.align(Alignment.BottomEnd).padding(14.dp)) { Icon(I.ArrowDownward,"回到最新") }
            ChatScrollHandle(state,scrollBar,Modifier.align(Alignment.CenterEnd))
        }
        if(canSend && (vm.lastFailure.isNotBlank() || rows.lastOrNull()?.str("role")=="user")) {
            Row(Modifier.padding(horizontal=18.dp),verticalAlignment=Alignment.CenterVertically) {
                val resume=vm.canResumeReply()
                Text(vm.lastFailure.ifBlank { if(resume)"已保留未完成的回复" else "尚未收到回复" },Modifier.weight(1f),color=Muted,fontSize=13.sp)
                if(resume)TextButton({vm.send(Generation.RETRY,resume=true)}){Text("继续生成")}
                TextButton({vm.send(if(rows.lastOrNull()?.str("role")=="user")Generation.RETRY else vm.generation)}){Text("重试")}
            }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp,8.dp).clip(Rounded).background(Panel)
            .border(1.dp,MaterialTheme.colorScheme.outlineVariant,Rounded).padding(4.dp),verticalAlignment=Alignment.CenterVertically) {
            Box {
                Action(if(tools) I.KeyboardArrowDown else I.KeyboardArrowUp,"工具",canSend){tools=true}
                DropdownMenu(tools,{tools=false}) {
                    val compact=Compression.enabled(vm.settings,chat)
                    DropdownMenuItem(
                        text={
                            Column {
                                Text("压缩会话（实验性）")
                                Text(if(chat.has("compression"))"仅本会话 · 可能额外计费" else "跟随默认 · 可能额外计费",
                                    fontSize=12.sp,color=Muted)
                            }
                        },
                        leadingIcon={Icon(I.Compress,null,tint=Pine)},
                        trailingIcon={Switch(compact,null)},
                        enabled=canSend,
                        onClick={tools=false;vm.setChatCompression(!compact)}
                    )
                    MenuLine("会话记忆 · 查看与整理",I.Bookmarks){tools=false;dialog="memory"}
                    MenuLine("会话设置 · 预设、正则与压缩",I.Tune){tools=false;dialog="session"}
                    DropdownMenuItem(
                        text={Text("回复完成后回到消息开头")},
                        leadingIcon={Icon(I.VerticalAlignTop,null,tint=Pine)},
                        trailingIcon={Switch(appearance.readFromStart,appearance::enableReadFromStart)},
                        onClick={tools=false;appearance.enableReadFromStart(!appearance.readFromStart)}
                    )
                    DropdownMenuItem(
                        text={Text("原生角色卡渲染（实验性）")},
                        leadingIcon={Icon(I.FitScreen,null,tint=Pine)},
                        trailingIcon={Switch(appearance.nativeCards,{appearance.enableNativeCards(it)})},
                        onClick={tools=false;appearance.enableNativeCards(!appearance.nativeCards)}
                    )
                    HorizontalDivider()
                    MenuLine("预设设置",I.SettingsSuggest){tools=false;vm.openPanel()}
                    MenuLine("代写我的回复",I.EditNote){tools=false;vm.send(Generation.IMPERSONATE)}
                    MenuLine("切换模型",I.Cable){tools=false;vm.openPage(Screen.Model)}
                    MenuLine("对话补全预设",I.Tune){tools=false;vm.screen=Screen.Preset}
                    MenuLine("世界书和插件",I.Extension){tools=false;vm.screen=Screen.Plugins}
                    MenuLine("预览本次提示词",I.Visibility){tools=false;vm.showPreview()}
                    if(c.optBoolean("scriptsOn",true)) c.list("scripts").forEachIndexed { i,s ->
                        if(s.optBoolean("enabled")) buttons(s).forEach { b ->
                            MenuLine(b,I.Bolt){tools=false;vm.runScript(i,b)}
                        }
                    }
                }
            }
            androidx.compose.foundation.text.BasicTextField(vm.draft,{vm.draft=it},Modifier.weight(1f).padding(vertical=10.dp,horizontal=4.dp),
                textStyle=MaterialTheme.typography.bodyLarge.copy(color=Ink),cursorBrush=androidx.compose.ui.graphics.SolidColor(Pine),
                maxLines=6,readOnly=vm.busy && !streaming,decorationBox={inner->
                    Box { if(vm.draft.isEmpty())Text("输入消息…",color=Muted);inner() }
                })
            FilledIconButton({if(streaming)vm.stop() else vm.send()},enabled=streaming || (canSend && (vm.draft.isNotBlank() || !vm.currentPreset?.str("send_if_empty").isNullOrBlank()))) {
                Icon(if(streaming)I.Stop else I.ArrowUpward,if(streaming)"停止" else "发送")
            }
        }
    }
    val close={dialog=""}
    if(dialog=="theme") AppearanceSheet(close)
    if(dialog=="session") ConversationSettings(vm,false,close)
    if(dialog=="memory") MemoryDialog(vm,close)
    if(dialog=="new") NewChat(vm,close)
    if(dialog=="note") EditText("对话记忆",chat.str("note"),"此段内容会随每次请求发送",close) { value ->
        vm.editRole {it.current().put("note",value)}
    }
    if(selected in rows.indices) {
        val i=selected
        val row=rows[i]
        when(dialog) {
            "options" -> AlertDialog(onDismissRequest=close,confirmButton={},title={Text("消息操作")},text={
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    MenuLine("复制文字",I.ContentCopy){copy(text(i));close()}
                    MenuLine("编辑原文",I.Edit){dialog="edit"}
                    val pinned=row.optBoolean("pinned")
                    MenuLine(if(pinned)"取消永久记忆" else "标记为永久记忆",I.BookmarkBorder){
                        close()
                        vm.editRole { it.current().rows().getJSONObject(i).put("pinned",!pinned) }
                    }
                    if(i==rows.lastIndex && row.str("role")=="assistant") {
                        if(i>0) MenuLine("重新生成",I.Refresh){close();vm.send(Generation.REGENERATE)}
                        if(i>0) MenuLine("生成下一候选",I.ChevronRight){close();vm.send(Generation.SWIPE)}
                        MenuLine("继续写",I.PlayArrow){close();vm.send(Generation.CONTINUE)}
                    }
                    MenuLine("从这里创建分支",I.AccountTree){close();vm.editRole {it.branch(i)}}
                    MenuLine(if(i==rows.lastIndex)"删除消息" else "从此条开始删除",I.DeleteOutline){dialog="delete"}
                }
            })
            "edit" -> EditText("编辑消息",row.str("content"),"消息原文",close){value->
                if(value.isNotBlank()) vm.editRole {it.current().editMessage(i,value)}
            }
            "delete" -> Confirm(if(i==rows.lastIndex)"删除这条消息？" else "删除第 ${i+1} 条及之后的消息？",
                "将从当前对话中删除 ${rows.size-i} 条消息，无法撤销。其他对话和分支不受影响。",close){
                vm.deleteFrom(i)
            }
        }
    }
}

@Composable fun SmallAction(icon:ImageVector,title:String,enabled:Boolean,go:()->Unit) {
    IconButton(go,Modifier.size(40.dp),enabled=enabled){Icon(icon,title,Modifier.size(18.dp),tint=Muted)}
}
@Composable fun EditText(title:String,initial:String,label:String,close:()->Unit,save:(String)->Unit) {
    var value by remember {mutableStateOf(initial)}
    AlertDialog(onDismissRequest=close,title={Text(title)},text={Field(label,value,3){value=it}},
        confirmButton={TextButton({save(value);close()}){Text("保存")}},
        dismissButton={TextButton(close){Text("取消")}})
}
@Composable fun NewChat(vm:Tavern,close:()->Unit) {
    val user=vm.settings.str("user")
    GreetingPicker(vm.role.greetings(user),close,"当前记录会保留在历史对话中。") { index->
        vm.lastFailure=""
        vm.editRole(Screen.Chat){it.newChat(user,index)}
    }
}

@Composable internal fun GreetingPicker(opts:List<String>,close:()->Unit,hint:String,start:(Int)->Unit) {
    var index by remember {mutableIntStateOf(0)}
    AlertDialog(onDismissRequest=close,title={Text(if(opts.size>1)"选择开场白" else "新建对话")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Note(hint)
            opts.forEachIndexed { i,g->
                Row(Modifier.fillMaxWidth().clickable{index=i}.padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
                    if(opts.size>1) RadioButton(i==index,{index=i})
                    Text(g,maxLines=5,overflow=TextOverflow.Ellipsis)
                }
            }
        }
    },confirmButton={TextButton({close();start(index)}){Text("开始")}},
        dismissButton={TextButton(close){Text("取消")}})
}

