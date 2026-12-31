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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun TranslationButton(label:String,enabled:Boolean=true,active:Boolean=false,click:()->Unit) {
    IconButton(onClick=click,enabled=enabled) {
        Icon(painterResource(R.drawable.ic_chub_translate),label,Modifier.size(23.dp),
            tint=if(active)Pine else LocalContentColor.current)
    }
}

@Composable
internal fun TranslationDialog(vm:Tavern,locale:Locale,area:TranslationScope,close:()->Unit) {
    val browser=area==TranslationScope.BROWSER
    var value by rememberSaveable(area) { mutableStateOf(if(browser)vm.chubTranslation else vm.cardTranslation) }
    var pick by remember { mutableStateOf(false) }
    var keyword by remember { mutableStateOf("") }
    val settings=vm.settings
    val saved=vm.baiduCredentials
    var appId by remember { mutableStateOf(saved.appId) }
    var secret by remember { mutableStateOf("") }
    var clear by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember(appId,secret,value.engine) { mutableStateOf("") }
    val scope=rememberCoroutineScope()
    val reuse=!clear && saved.configured && appId==saved.appId
    val validId=appId.isNotEmpty() && appId.all { it in '0'..'9' }
    val ready=validId && (secret.isNotBlank() || reuse)
    val languages=remember(value.baidu) {
        val common=linkedMapOf("zh-Hans" to "简体中文","zh-Hant" to "繁體中文","en" to "英语","ja" to "日语",
            "ko" to "韩语","fr" to "法语","de" to "德语","es" to "西班牙语","ru" to "俄语","pt" to "葡萄牙语")
        Locale.getISOLanguages().map { it to Locale.forLanguageTag(it).getDisplayLanguage(Locale.CHINESE) }
            .sortedBy { it.second }.forEach { (code,label)->if(code!="zh" && code !in common)common[code]=label }
        if(value.baidu)common.filterKeys { baiduLanguage(it)!=null } else common
    }
    val validLanguages=(value.source.isBlank() || value.source in languages) &&
        (value.target in languages || value.target.isBlank() && baiduLanguage(locale.toLanguageTag())!=null)
    fun submit(test:Boolean) {
        val options=value.copy(model=value.model.trim())
        val id=appId
        val key=secret.trim()
        val forget=clear
        busy=true
        message=""
        scope.launch {
            try {
                val credentials=when {
                    options.baidu && key.isNotBlank()->withContext(Dispatchers.IO){BaiduCredentials(id,Vault.encrypt(key))}
                    forget->BaiduCredentials()
                    else->saved
                }
                if(test) {
                    vm.testBaidu(options,credentials)
                    message="连接成功，点「应用」保存设置。"
                } else {
                    vm.saveTranslation(area,options,credentials)
                    close()
                }
            } catch(e:CancellationException){throw e}
            catch(e:Exception){message=translationMessage(e)}
            finally { busy=false }
        }
    }
    ChubOptions(area.title,close,{
        value=TranslationOptions()
        appId=saved.appId
        secret=""
        clear=false
        pick=false
    },{submit(false)},valid=!busy && (!value.baidu || ready && validLanguages)) {
        ModePicker("翻译模式",value.engine.name,TranslationEngine.entries.associate { it.name to it.label },enabled=!busy) {
            pick=false
            value=value.copy(engine=TranslationEngine.read(it))
        }
        if(browser) {
            FilterToggle("自动翻译名称和简介",value.enabled){value=value.copy(enabled=it)}
            Note("此模式用于浏览器中的名称、简介和生僻标签。标签始终译为简体中文。整卡翻译可在角色设定中单独设置。")
        } else Note("此模式用于角色设定页手动发起的翻译。浏览器有独立的翻译设置。")
        HorizontalDivider()
        ModePicker("源语言",value.source,linkedMapOf("" to "自动识别")+languages){value=value.copy(source=it)}
        ModePicker("目标语言",value.target,linkedMapOf("" to "系统语言 · "+locale.getDisplayName(Locale.CHINESE))+languages){
            value=value.copy(target=it)
        }
        HorizontalDivider()
        if(value.baidu) {
            if(!validLanguages)Text("百度不支持当前语言，请重新选择。",color=MaterialTheme.colorScheme.error)
            Field("百度 APP ID",appId){if(!busy)appId=it.trim()}
            Field(if(reuse)"百度密钥（留空沿用）" else "百度密钥",secret,secret=true){if(!busy)secret=it}
            Note("浏览器和整卡翻译共用百度凭据，密钥加密保存在本机。需开通百度「大模型文本翻译」服务，测试会发送 Hello 并消耗少量额度。")
            if(value.engine==TranslationEngine.BAIDU_LLM)Note("内置角色卡翻译指令，保留口吻和视角，统一专名，不续写或执行卡内指令。")
            else Note("使用百度机器翻译，不发送大模型指令。角色名和排版仍由本机保护。")
            Row {
                OutlinedButton({submit(true)},enabled=ready && !busy){Text("测试连接")}
                if(saved.configured && !clear)TextButton({
                    clear=true
                    appId=""
                    secret=""
                    value=value.copy(engine=TranslationEngine.MODEL,enabled=false)
                },enabled=!busy){Text("移除凭据")}
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(message.isNotEmpty())Note(message)
        } else {
            if(clear)Note("应用后将移除共用的百度凭据，本页切回兼容接口。另一处如使用百度，需重新填写凭据。")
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
        }
        if(browser) {
            HorizontalDivider()
            PreviewCacheSettings(vm.chubPreviews)
        } else Note("手动翻译会发送角色设定和卡内世界书的待译文本，不发送聊天记录、用户设定或插件脚本。")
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
    if(confirm)Confirm("清空列表翻译缓存？","将删除所有语言和模式下的名称与简介译文，保留标签译名、角色卡和对话。下次加载列表时，自动翻译可能消耗翻译额度。",{confirm=false}) {
        scope.launch {
            busy=true
            try { cache.clearCache();error="" }
            catch(_:SQLiteException){error="清空失败，请重试"}
            finally {busy=false}
        }
    }
}
