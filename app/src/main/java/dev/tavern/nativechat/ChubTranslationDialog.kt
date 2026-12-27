package dev.tavern.nativechat

import android.database.sqlite.SQLiteException
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
internal fun TranslationButton(label:String,enabled:Boolean=true,active:Boolean=false,click:()->Unit) {
    IconButton(onClick=click,enabled=enabled) {
        Icon(painterResource(R.drawable.ic_chub_translate),label,Modifier.size(23.dp),
            tint=if(active)Pine else LocalContentColor.current)
    }
}

@Composable
internal fun TranslationDialog(vm:Tavern,locale:Locale,close:()->Unit) {
    var value by rememberSaveable { mutableStateOf(vm.chubTranslation) }
    var pick by remember { mutableStateOf(false) }
    var keyword by remember { mutableStateOf("") }
    val settings=vm.settings
    val languages=remember {
        val common=linkedMapOf("zh-Hans" to "简体中文","zh-Hant" to "繁體中文","en" to "英语","ja" to "日语",
            "ko" to "韩语","fr" to "法语","de" to "德语","es" to "西班牙语","ru" to "俄语","pt" to "葡萄牙语")
        Locale.getISOLanguages().map { it to Locale.forLanguageTag(it).getDisplayLanguage(Locale.CHINESE) }
            .sortedBy { it.second }.forEach { (code,label)->if(code!="zh" && code !in common)common[code]=label }
        common
    }
    ChubOptions("翻译设置",close,{value=TranslationOptions()},{
        vm.saveChubTranslation(value.copy(model=value.model.trim()))
        close()
    }) {
        FilterToggle("自动翻译名称和简介",value.enabled){value=value.copy(enabled=it)}
        Note("名称和简介缓存在本机。手动翻译整卡时，内置翻译技能按板块发送原文，长段落使用纯文本。校验失败的部分会自动重试一次。")
        HorizontalDivider()
        ModePicker("源语言",value.source,linkedMapOf("" to "自动识别")+languages){value=value.copy(source=it)}
        ModePicker("目标语言",value.target,linkedMapOf("" to "系统语言 · "+locale.getDisplayName(Locale.CHINESE))+languages){
            value=value.copy(target=it)
        }
        HorizontalDivider()
        Field("翻译模型（留空跟随对话模型）",value.model){value=value.copy(model=it)}
        Note("使用已配置的兼容接口。当前模型为 "+value.model.ifBlank { settings.str("model").ifBlank { "未设置" } })
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedButton({
                pick=true
                if(vm.fetched.isEmpty())vm.inspectModel(settings.str("url"),settings.str("model"),"",false,true)
            },enabled=!vm.busy) { Text(if(vm.fetched.isEmpty())"获取模型" else "选择模型") }
            TextButton({value=value.copy(model="")},enabled=value.model.isNotEmpty()){Text("跟随对话模型")}
        }
        if(pick && vm.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(pick && !vm.busy && vm.fetched.isEmpty())Note(vm.networkStatus.ifBlank { "可直接填写模型名称。" })
        Note("手动翻译会发送角色设定和卡内世界书的待译文本，不发送聊天记录、用户设定或插件脚本。")
        HorizontalDivider()
        PreviewCacheSettings(vm.chubPreviews)
    }
    if(pick && vm.fetched.isNotEmpty())AlertDialog(onDismissRequest={pick=false},title={Text("选择翻译模型")},
        text={
            Column {
                SearchField(keyword,"搜索模型"){keyword=it}
                LazyColumn(Modifier.heightIn(max=360.dp)) {
                    items(vm.fetched.filter { it.contains(keyword,true) }) { id->
                        Text(id,Modifier.fillMaxWidth().clickable { value=value.copy(model=id);pick=false }.padding(12.dp))
                    }
                }
            }
        },confirmButton={TextButton({vm.inspectModel(settings.str("url"),settings.str("model"),"",false,true)}){Text("刷新")}},
        dismissButton={TextButton({pick=false}){Text("关闭")}})
}

@Composable
private fun PreviewCacheSettings(cache:ChubPreviewCache) {
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope=rememberCoroutineScope()
    LaunchedEffect(cache) {
        try { cache.refreshCount() }
        catch(_:SQLiteException){error="暂时无法读取缓存"}
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("列表翻译缓存")
            Note(when {
                error.isNotEmpty()->error
                cache.writeFailed->"部分译文未能保存"
                cache.count<0->"正在读取…"
                else->"已缓存 ${cache.count} 条"
            })
        }
        TextButton({confirm=true},enabled=!busy && cache.count!=0L) {Text("清空缓存")}
    }
    if(confirm)Confirm("清空列表翻译缓存？","将删除所有语言和模型下的名称与简介译文，保留标签译名、角色卡和对话。下次加载列表时，自动翻译可能消耗模型额度。",{confirm=false}) {
        scope.launch {
            busy=true
            try { cache.clearCache();error="" }
            catch(_:SQLiteException){error="清空失败，请重试"}
            finally {busy=false}
        }
    }
}
