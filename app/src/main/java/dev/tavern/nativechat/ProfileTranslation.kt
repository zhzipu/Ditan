package dev.tavern.nativechat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONObject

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
internal fun ProfileTranslation(vm:Tavern,profile:JSONObject,task:CardTranslationTask?,close:()->Unit,
    apply:(CardTranslationTask)->Unit) {
    val locale=LocalConfiguration.current.locales[0]
    val options=vm.chubTranslation.resolved(vm.settings,locale)
    var settings by remember { mutableStateOf(false) }
    if(settings) {
        TranslationDialog(vm,locale){settings=false}
        return
    }
    fun start() {
        if(profile.str("name").isBlank()) {
            close()
            vm.notice="请填写角色名称"
        } else if(!vm.cardTranslations.start(vm.role,profile,vm.translator(options),resume=true)) {
            close()
            vm.notice="翻译队列已满，请在首页移除已结束的任务后再试。"
        }
    }
    val result=task?.result
    if(task!=null && result!=null) {
        val matches=remember(task,vm.role,profile){task.matches(translationSource(vm.role,profile))}
        var showOriginal by remember(task){mutableStateOf(false)}
        val card=if(showOriginal)task.original else result
        val sections=remember(card){cardSections(card)}
        Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
            Surface(Modifier.widthIn(max=680.dp).fillMaxWidth().fillMaxHeight(.92f).padding(12.dp),shape=Rounded,color=Paper) {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(if(showOriginal)"翻译前的设定" else "译文预览",Modifier.weight(1f),fontSize=19.sp,fontWeight=FontWeight.Bold)
                        TextButton({showOriginal=!showOriginal}){Text(if(showOriginal)"查看译文" else "查看原文")}
                        Action(I.Close,"关闭",click=close)
                    }
                    Note("${task.options.model} · ${task.options.target}")
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        item { Text(card.name(),fontSize=18.sp,fontWeight=FontWeight.Bold) }
                        items(sections) { field->
                            Text(field.title,color=Pine,fontWeight=FontWeight.Bold)
                            Text(field.text,fontSize=14.sp,lineHeight=21.sp)
                        }
                    }
                    if(matches)Note("应用后可继续编辑。保存时会更新角色设定和卡内世界书，并自动新建对话。原对话保留在历史中。")
                    else Text("翻译后设定有改动。为保留修改，请移除旧译文后重新翻译。",color=MaterialTheme.colorScheme.error)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        TextButton({vm.cardTranslations.remove(task);close()}){Text("移除译文")}
                        Button({apply(task);close()},Modifier.weight(1f),enabled=matches && !showOriginal && !vm.busy){Text("应用到编辑页")}
                    }
                }
            }
        }
        return
    }
    val running=task?.running==true
    AlertDialog(onDismissRequest=close,title={Text(if(running)"正在翻译角色卡" else "翻译角色卡")},text={
        Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if(running) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(task.progress)
                Note(if(vm.cardTranslations.foregroundUnavailable)"后台服务不可用，请保持应用在前台。"
                    else "可以离开此页，在首页的翻译任务或本角色设定中查看结果。")
            } else {
                Text("${options.model.ifBlank { "尚未选择模型" }} · ${options.source.ifBlank { "自动识别" }} → ${options.target}")
                Note("将当前编辑的角色设定和卡内世界书文本发送给所选模型。聊天记录、用户设定和插件脚本不会发送。")
                Note("进度保存在本机。中断时会自动重试或续译，可能额外消耗模型额度。")
                if(task!=null) {
                    if(task.error.isNotEmpty())Text(task.error,color=MaterialTheme.colorScheme.error)
                    Note(if(task.options==options.copy(enabled=false) && task.matches(translationSource(vm.role,profile)))
                        "已保存 ${task.draft.translations.size} 段，待修正 ${task.draft.failed.size} 段。继续时会沿用任务开始时的原稿。"
                        else "设定或模型已变化，重新翻译会替换旧任务。")
                }
                TextButton({settings=true}){Text("翻译设置")}
            }
        }
    },confirmButton={
        if(running)TextButton(close){Text("后台翻译")}
        else TextButton(::start,enabled=!vm.busy && options.model.isNotBlank()){
            Text(when { task==null->"开始翻译";task.paused->"继续翻译";else->"重试翻译" })
        }
    },dismissButton={
        if(running)TextButton(task::cancel){Text("暂停翻译")} else TextButton(close){Text("关闭")}
    })
}
