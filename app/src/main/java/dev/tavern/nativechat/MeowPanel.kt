package dev.tavern.nativechat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable internal fun MeowPanel(vm:Tavern,session:PanelSession,tab:String) {
    val groups=when(tab) {
        "文风" -> listOf("主文风选择","文风细节")
        "角色" -> listOf("角色控制","玩家输入转述","多视角模式")
        "输出" -> listOf("输出格式模块")
        else -> listOf("额外设定","涩涩控制","涩涩风格")
    }
    val current by produceState<JSONObject?>(null,session,session.draft) {
        value=withContext(Dispatchers.Default){session.snapshot().getJSONObject("preset")}
    }
    val p=current
    if(p==null){LinearProgressIndicator(Modifier.fillMaxWidth());return}
    val options=remember(p){BundledPreset.options(p).groupBy{it.group}}
    var edit by remember {mutableStateOf<BundledPreset.Option?>(null)}
    LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
        if(tab=="输出") item {
            Section("聊天显示"){
                val rules=p.optBoolean("_rulesOn",true)
                Toggle("仅显示正文",rules && p.optBoolean("_bodyOnly"),rules && !vm.busy){ enabled->
                    vm.editPanel{it.put("_bodyOnly",enabled)}
                }
                Note(if(rules)"隐藏思考、选项、总结和留言。关闭后可以查看附加文字。" else "请先在对话补全预设中启用预设正则。")
            }
        }
        for(group in groups) {
            val rows=options[group].orEmpty()
            if(rows.isEmpty())continue
            item(key=group) {
                val single=rows.first().single
                Section(when(group) {
                    "主文风选择" -> "主文风"
                    "涩涩控制" -> "亲密场景"
                    "涩涩风格" -> "亲密场景风格"
                    "输出格式模块" -> "输出格式"
                    else -> group
                }) {
                    if(single) {
                        val selected=rows.firstOrNull{it.enabled}
                        ModePicker("选择",selected?.id.orEmpty(),mapOf("" to "不指定")+rows.associate{it.id to it.title},!vm.busy){id->
                            if(id.isNotEmpty())vm.togglePanel(id,true)
                            else vm.editPanel{draft->rows.forEach{Presets.setEnabled(draft,it.id,false)}}
                        }
                        if(group=="主文风选择") {
                            val custom=rows.find{it.title=="自定义文风"}
                            if(custom!=null) OutlinedButton({edit=custom},enabled=!vm.busy){Text("编辑自定义文风")}
                        }
                    } else {
                        for(row in rows) {
                            val wordCount=row.title.startsWith("字数要求")
                            Toggle(if(wordCount)"字数要求" else row.title,row.enabled,!vm.busy){vm.togglePanel(row.id,it)}
                            if(wordCount) {
                                if(row.enabled) Note(row.value)
                                TextButton({edit=row},enabled=!vm.busy){Text("修改字数要求")}
                            }
                        }
                    }
                }
            }
        }
        item { Note("右上角保存后生效。可在「全部提示词」中调整其他条目。") }
    }
    edit?.let { row->
        var text by remember(row){mutableStateOf(row.value.takeUnless{it.startsWith("{{//")} ?: "")}
        AlertDialog(onDismissRequest={edit=null},title={Text(row.title.substringBefore("（"))},text={
            Field("提示词",text,4){text=it}
        },confirmButton={TextButton({
            vm.editPanel{BundledPreset.editOption(it,row,text)}
            edit=null
        },enabled=text.isNotBlank() && !vm.busy){Text("应用并启用")}},
            dismissButton={TextButton({edit=null}){Text("取消")}})
    }
}
