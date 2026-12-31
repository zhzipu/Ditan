package dev.tavern.nativechat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun TranslationTasks(queue:CardTranslationQueue,open:(CardTranslationTask)->Unit) {
    var expanded by remember { mutableStateOf(false) }
    val jobs=queue.tasks
    if(jobs.isEmpty())return
    val current=jobs.firstOrNull { it.running }
    val summary=current?.let { it.title+" · "+it.progress }
        ?: "已完成 ${jobs.count { it.result!=null }} / ${jobs.size}"
    Row(Modifier.fillMaxWidth().clickable { expanded=true }.padding(horizontal=16.dp).heightIn(min=44.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Rounded.Translate,null,Modifier.size(18.dp),tint=Pine)
        Text("翻译任务",fontSize=14.sp,color=Pine,fontWeight=FontWeight.Bold)
        Text(summary,Modifier.weight(1f),fontSize=13.sp,color=Muted,maxLines=1,overflow=TextOverflow.Ellipsis)
        Icon(Icons.Rounded.ExpandMore,"查看翻译任务",tint=Pine)
    }
    if(expanded)AlertDialog(onDismissRequest={expanded=false},title={Text("翻译任务")},text={
        Column {
            Note("进度保存在本机。重启后可在角色设定中继续翻译或应用译文。")
            if(queue.foregroundUnavailable)Note("系统未允许后台服务，请保持应用在前台。")
            LazyColumn {
                items(jobs) { task->
                    HorizontalDivider(Modifier.padding(vertical=8.dp))
                    Text(task.title,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Note("${task.options.target} · ${task.status}")
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {
                        if(task.running)TextButton({task.cancel()}){Text("暂停翻译")}
                        else TextButton({queue.remove(task);if(jobs.isEmpty())expanded=false}){Text("移除任务")}
                        TextButton({expanded=false;open(task)}){Text("角色设定")}
                    }
                }
            }
        }
    },confirmButton={TextButton({expanded=false}){Text("关闭")}})
}


@Composable
private fun TranslationRange(available:Set<CardPart>,selected:Set<CardPart>,change:(Set<CardPart>)->Unit) {
    val all=selected==available
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text("翻译范围",fontWeight=FontWeight.SemiBold,fontSize=16.sp)
        Text("${selected.size}/${available.size}",Modifier.weight(1f).padding(start=6.dp),color=Muted,fontSize=13.sp)
        TextButton({change(if(all)emptySet() else available)}){Text(if(all)"取消全选" else "全选")}
    }
    val columns=if(LocalConfiguration.current.fontScale>1.25f)1 else 2
    Surface(shape=Rounded,color=Panel) {
        Column(Modifier.padding(horizontal=8.dp,vertical=4.dp)) {
            for(pair in available.chunked(columns)) {
                Row(Modifier.fillMaxWidth()) {
                    for(part in pair) {
                        val checked=part in selected
                        Row(Modifier.weight(1f).heightIn(min=48.dp)
                            .toggleable(checked,role=Role.Checkbox) { change(if(it)selected+part else selected-part) }
                            .padding(horizontal=4.dp,vertical=6.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            Checkbox(checked,onCheckedChange=null)
                            Text(part.label,fontSize=14.sp,lineHeight=19.sp)
                        }
                    }
                    if(pair.size<columns)Spacer(Modifier.weight(1f))
                }
            }
        }
    }
    if(selected.isEmpty())Text("请至少选择一项",color=MaterialTheme.colorScheme.error)
}

@Composable
private fun AgentProgress(task:CardTranslationTask) {
    val counts=task.draft.counts
    val total=counts.values.sumOf { it.total }
    if(total==0)return
    val done=counts.values.sumOf { it.done }
    val fraction=done.toFloat()/total
    LinearProgressIndicator(progress={fraction},modifier=Modifier.fillMaxWidth())
    Text("已校验 $done / $total 个片段 · "+(fraction*100).toInt()+"%",color=Pine)
    counts.forEach { (part,count)->
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(part.label,Modifier.weight(1f),fontSize=14.sp)
            Text(count.done.toString()+" / "+count.total,fontSize=14.sp,
                color=if(count.done==count.total)Pine else Muted)
        }
    }
    if(!task.running && done<total)Note("已保存通过校验的片段。继续翻译时会优先补齐缺失内容。")
}

@Composable
internal fun ProfileTranslation(vm:Tavern,profile:JSONObject,task:CardTranslationTask?,close:()->Unit,
    apply:(CardTranslationTask)->Unit) {
    val locale=LocalConfiguration.current.locales[0]
    val options=vm.cardTranslation.resolved(vm.settings,locale)
    val supportsTools=!options.baidu && CompletionApi.from(vm.settings)==CompletionApi.CHAT
    val source=remember(vm.role,profile){translationSource(vm.role,profile)}
    val previous=remember(task,source){task?.takeIf { it.matches(source) }}
    val available=remember(previous,source){availableCardParts(previous?.original ?: source)}
    val running=task?.running==true
    val pending=previous?.remaining ?: vm.role.pendingTranslation().intersect(available)
    var selected by remember(task,source,running){mutableStateOf(pending.ifEmpty { available })}
    var preview by remember(task){mutableStateOf(false)}
    var settings by remember { mutableStateOf(false) }
    if(settings) {
        TranslationDialog(vm,locale,TranslationScope.CARD){settings=false}
        return
    }
    fun start() {
        if(profile.str("name").isBlank()) {
            close()
            vm.notice="请填写角色名称"
        } else if(!vm.cardTranslations.start(vm.role,profile,vm.translator(options,supportsTools && vm.cardAgent),
                resume=true,selection=selected,library=vm.roles)) {
            close()
            vm.notice="翻译队列已满，请在首页移除已结束的任务后再试。"
        }
    }
    val result=task?.ready
    if(task!=null && !running && result!=null && (task.result!=null || preview)) {
        val matches=previous!=null
        var showOriginal by remember(task){mutableStateOf(false)}
        val card=if(showOriginal)task.original else result
        val sections=remember(card){cardSections(card).filter { it.part in task.completed }}
        val review by produceState(emptyMap<String,String>(),task,result) {
            value=withContext(Dispatchers.Default) { task.reviewTerms() }
        }
        Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
            Surface(Modifier.widthIn(max=680.dp).fillMaxWidth().fillMaxHeight(.92f).padding(12.dp),shape=Rounded,color=Paper) {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(if(showOriginal)"翻译前的设定" else "译文预览",Modifier.weight(1f),fontSize=19.sp,fontWeight=FontWeight.Bold)
                        TextButton({showOriginal=!showOriginal}){Text(if(showOriginal)"查看译文" else "查看原文")}
                        Action(I.Close,"关闭",click=close)
                    }
                    Note("${task.options.model} · ${task.options.target} · ${task.completed.joinToString("、"){it.label}}")
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        item { Text(card.name(),fontSize=18.sp,fontWeight=FontWeight.Bold) }
                        items(sections) { field->
                            Text(field.title,color=Pine,fontWeight=FontWeight.Bold)
                            if(!showOriginal)review[field.title]?.let { Note(it) }
                            Text(field.text,fontSize=14.sp,lineHeight=21.sp)
                        }
                    }
                    if(matches)Note("只应用所选内容，其他部分保持原样。保存后可点「新会话」使用新的开场白。")
                    else Text("翻译后设定有改动。为保留修改，请移除旧译文后重新翻译。",color=MaterialTheme.colorScheme.error)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        if(task.result==null)TextButton({preview=false}){Text("返回补译")}
                        else TextButton({vm.cardTranslations.remove(task);close()}){Text("移除译文")}
                        Button({apply(task);close()},Modifier.weight(1f),enabled=matches && !showOriginal && !vm.busy){Text("应用到编辑页")}
                    }
                }
            }
        }
        return
    }
    AlertDialog(onDismissRequest=close,title={Text(if(running)"正在翻译角色卡" else "翻译角色卡")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            if(running) {
                if(task.draft.counts.isEmpty())LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(task.progress)
                AgentProgress(task)
                Note("翻译范围 · "+task.requested.joinToString("、"){it.label})
                Note(if(vm.cardTranslations.foregroundUnavailable)"后台服务不可用，请保持应用在前台。"
                    else "可以离开此页，在首页的翻译任务或本角色设定中查看结果。")
            } else {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(options.model.ifBlank { "尚未选择模型" },maxLines=1,overflow=TextOverflow.Ellipsis)
                        Note("${options.source.ifBlank { "自动识别" }} → ${options.target}")
                    }
                    TextButton({settings=true}){Text("翻译设置")}
                }
                if(options.baidu) {
                    Note("百度翻译只接收所选板块的可译文本。角色名会统一填入，宏、代码和排版由本机保留。")
                } else if(supportsTools) {
                    FilterToggle("Agent 自动填入（实验性）",vm.cardAgent,vm::useCardAgent)
                    if(vm.cardAgent)Note("逐片段保存译文，疑似漏译或数字不符时会定向复核。可复用同一来源已确认的译文。工具不可用时转为普通翻译，重试可能额外消耗额度。")
                } else Note("当前使用文本补全。切换到对话补全后可使用 Agent 自动填入。")
                if(task!=null) {
                    if(task.error.isNotEmpty())Text(task.error,color=MaterialTheme.colorScheme.error)
                    if(previous!=null)AgentProgress(task)
                    if(previous==null)Note("设定已变化，重新翻译会替换旧任务。")
                    else if(result!=null) {
                        Text("已完成 · "+task.completed.joinToString("、"){it.label},color=Pine)
                        OutlinedButton({preview=true},Modifier.fillMaxWidth()){Text("预览并应用已完成项")}
                    }
                }
                if(pending.isNotEmpty())Note("已默认勾选待译项。未勾选的译文会保留。")
                TranslationRange(available,selected){selected=it}
                Note("只发送所选内容。进度保存在本机，自动重试或续译可能额外消耗额度。")
            }
        }
    },confirmButton={
        if(running)TextButton(close){Text("后台翻译")}
        else TextButton(::start,enabled=selected.isNotEmpty() && !vm.busy && options.model.isNotBlank()){
            Text(when {
                task!=null && previous==null->"重新翻译"
                task?.error?.isNotBlank()==true->"重试翻译"
                pending.isNotEmpty()->"继续翻译"
                else->"开始翻译"
            })
        }
    },dismissButton={
        if(running)TextButton(task::cancel){Text("暂停翻译")} else TextButton(close){Text("关闭")}
    })
}
