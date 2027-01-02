package dev.tavern.nativechat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import org.json.JSONObject

@Composable
internal fun ConversationSettings(vm:Tavern,global:Boolean,close:()->Unit) {
    val cfg=vm.settings
    val chat=if(global)null else vm.role.current()
    val presets=cfg.list("presets")
    val local=chat?.optJSONObject("sessionPreset")
    val defaults=Presets.active(cfg)?.str("name") ?: "模型设置"
    val names=buildMap {
        if(!global)put("-2","跟随默认 · $defaults")
        if(local!=null)put("local","当前副本 · "+local.str("name"))
        put("-1","不使用预设")
        presets.forEachIndexed { i,p -> put(i.toString(),p.str("name")) }
    }
    var choice by remember { mutableStateOf(when {
        global -> cfg.optInt("activePreset",-1).toString()
        local!=null -> "local"
        chat?.has("sessionPreset")==true -> "-1"
        else -> "-2"
    }) }
    val target=chat ?: cfg
    var inheritRules by remember { mutableStateOf(!global && !target.has("ruleOptions")) }
    val initial=target.optJSONObject("ruleOptions") ?: cfg.optJSONObject("ruleOptions") ?: JSONObject()
    var source by remember { mutableStateOf(initial.str("source").ifBlank{"preset"}) }
    var includeRole by remember { mutableStateOf(initial.optBoolean("includeRole",true)) }
    var body by remember { mutableStateOf(initial.optBoolean("_bodyOnly")) }
    var rules by remember { mutableStateOf(Presets.rules(initial)) }
    var inheritCompression by remember { mutableStateOf(!global && !target.has("compression")) }
    val prefs=target.optJSONObject("compression") ?: cfg.optJSONObject("compression") ?: Compression.defaults()
    var compress by remember { mutableStateOf(prefs.optBoolean("enabled")) }
    val form=remember { CompressionForm(prefs) }
    val valid=inheritCompression || form.error==null
    var tab by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    fun saveChanges() {
        vm.change { db ->
            val settings=db.getJSONObject("settings")
            val dest=if(global)settings else db.list("roles").first().current()
            if(global)settings.put("activePreset",choice.toInt())
            else if(choice!="local")Presets.selectForChat(settings,dest,choice.toInt())
            if(inheritRules)dest.remove("ruleOptions")
            else {
                val options=JSONObject().put("source",source).put("includeRole",includeRole)
                if(source=="custom") {
                    options.put("_bodyOnly",body)
                    Presets.setRules(options,rules)
                }
                dest.put("ruleOptions",options)
            }
            if(inheritCompression)dest.remove("compression")
            else dest.put("compression",form.save(compress))
        }
        close()
    }
    AlertDialog(onDismissRequest=close,title={Text(if(global)"会话默认设置" else "当前会话设置")},text={
        Column(Modifier.fillMaxWidth()) {
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                listOf("预设","正则","压缩").forEachIndexed { i,label ->
                    FilterChip(selected=tab==i,onClick={tab=i},label={Text(label)})
                }
            }
            key(tab) {
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    when(tab) {
                        0 -> {
                            ModePicker(if(global)"默认预设" else "会话预设",choice,names){ choice=it }
                            Note(if(global)"新对话和选择跟随默认的会话会使用此预设。独立副本不受影响。"
                                else "选择预设会为当前会话创建独立副本。可在「对话补全预设」中修改参数和提示词。")
                            if(local!=null && choice!="local")Text("保存后将替换此会话原来的预设副本。",color=MaterialTheme.colorScheme.error)
                        }
                        1 -> {
                            if(!global)Toggle("跟随默认正则",inheritRules){inheritRules=it}
                            if(inheritRules)Note("使用设置中的默认正则策略。关闭跟随后，可单独设置本会话的规则。")
                            else {
                                val options=linkedMapOf("preset" to "随生效预设","off" to "停用预设正则","custom" to "自定义")
                                ModePicker(if(global)"默认正则" else "会话正则",source,options){source=it}
                                Toggle("叠加角色卡正则",includeRole){includeRole=it}
                                if(source=="custom") {
                                    Toggle("仅显示正文",body){body=it}
                                    CustomRules(vm,rules,{ rules=it },{loading=it})
                                } else Note(if(source=="off")"要关闭全部正则，请同时关闭「叠加角色卡正则」。"
                                    else "角色卡正则在预设正则之后执行，仍遵循角色插件中的总开关。")
                            }
                        }
                        else -> {
                            if(!global)Toggle("跟随默认压缩设置",inheritCompression){inheritCompression=it}
                            val defaults=cfg.optJSONObject("compression") ?: Compression.defaults()
                            val enabled=if(inheritCompression)defaults.optBoolean("enabled") else compress
                            if(global)Toggle("长对话压缩（实验性）",enabled){compress=it}
                            else Note("压缩会话已${if(enabled)"开启" else "关闭"}。可在输入框左侧的工具菜单中切换。")
                            if(inheritCompression) {
                                val model=defaults.str("model").trim().ifBlank { cfg.str("model").ifBlank { "未设置" } }
                                Note("压缩模型 · $model\n关闭跟随后可为本会话单独选择模型。")
                                Note(Compression.modes.getValue(Compression.mode(defaults))+
                                    " · 默认阈值 ${defaults.optInt("threshold",Compression.threshold)} tokens，保留最近 ${defaults.optInt("keep",Compression.keep)} 条。")
                            } else SecondaryModelField(vm,"压缩模型",form.model){form.model=it}
                            Note("开启后，较早消息和原摘要会发给压缩模型。每次自动压缩最多额外请求一次，可能产生费用。摘要可能遗漏细节，原消息始终保留。")
                            if(!inheritCompression)CompressionFields(form)
                        }
                    }
                }
            }
        }
    },confirmButton={TextButton(::saveChanges,enabled=!vm.busy && valid && !loading){Text("保存")}},
        dismissButton={TextButton(close){Text("取消")}})
}

@Composable
private fun CustomRules(vm:Tavern,rows:List<JSONObject>,update:(List<JSONObject>)->Unit,loading:(Boolean)->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var error by remember { mutableStateOf("") }
    var edit by remember { mutableIntStateOf(-2) }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null)scope.launch {
            loading(true)
            try {
                val added=withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openInputStream(uri)).source().buffer().use {
                        require(!it.request(Cards.LIMIT+1L))
                        Cards.items("rules",it.readUtf8())
                    }
                }
                update(rows+added)
                error=""
            } catch(_:Exception) { error="导入失败，请选择 24 MB 以内的正则 JSON" }
            finally { loading(false) }
        }
    }
    ModePicker("追加规则","",buildMap {
        put("","从预设复制")
        vm.settings.list("presets").forEachIndexed { i,p->put(i.toString(),p.str("name")) }
    }) { id-> id.toIntOrNull()?.let { update(rows+Presets.rules(vm.settings.list("presets")[it])) } }
    Row {
        TextButton({edit=-1}){Text("新增")}
        TextButton({pick.launch(arrayOf("*/*"))}){Text("导入 JSON")}
    }
    if(error.isNotEmpty())Text(error,color=MaterialTheme.colorScheme.error)
    rows.forEachIndexed { i,r ->
        Row(verticalAlignment=Alignment.CenterVertically) {
            TextButton({edit=i},Modifier.weight(1f)){Text(r.str("scriptName").ifBlank{"规则 ${i+1}"},maxLines=2)}
            SmallAction(I.KeyboardArrowUp,"上移",i>0){update(rows.toMutableList().apply { add(i-1,removeAt(i)) })}
            Switch(!r.optBoolean("disabled"),{enabled->
                update(rows.toMutableList().apply { set(i,r.copyJson().put("disabled",!enabled)) })
            })
        }
    }
    if(edit>=-1)PluginEditor(vm,"rules",rows.getOrNull(edit),{edit=-2}){rule->
        update(rows.toMutableList().apply {
            if(edit<0 && rule!=null)add(rule)
            else if(edit>=0 && rule==null)removeAt(edit)
            else if(rule!=null)set(edit,rule)
        })
        edit=-2
    }
}
