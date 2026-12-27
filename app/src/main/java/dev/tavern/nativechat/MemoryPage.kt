package dev.tavern.nativechat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal class CompressionForm(p:JSONObject) {
    var mode by mutableStateOf(Compression.mode(p))
    var threshold by mutableStateOf(p.optInt("threshold",Compression.threshold).toString())
    var percent by mutableStateOf(p.optInt("percent",if(mode=="rolling")100 else 75).toString())
    var keep by mutableStateOf(p.optInt("keep",Compression.keep).toString())
    var maxTokens by mutableStateOf(p.optInt("maxTokens",768).toString())
    var recall by mutableStateOf(p.optInt("recall",3).toString())
    var pins by mutableStateOf(p.optBoolean("pins",true))
    var state by mutableStateOf(p.optBoolean("state",true))
    var model by mutableStateOf(p.str("model"))

    val error:String? get()=when {
        (threshold.toIntOrNull() ?: 0) !in 512..131072 -> "触发阈值需为 512–131072。"
        (percent.toIntOrNull() ?: 0) !in 25..100 -> "占用比例需为 25–100。"
        (keep.toIntOrNull() ?: 0) !in 2..50 -> "保留条数需为 2–50。"
        (maxTokens.toIntOrNull() ?: 0) !in 128..4096 -> "摘要长度需为 128–4096。"
        mode=="recall" && (recall.toIntOrNull() ?: 0) !in 1..8 -> "召回条数需为 1–8。"
        else -> null
    }

    fun save(enabled:Boolean)=JSONObject().put("enabled",enabled).put("mode",mode)
        .put("threshold",threshold.toInt()).put("percent",percent.toInt()).put("keep",keep.toInt())
        .put("maxTokens",maxTokens.toInt()).put("recall",recall.toIntOrNull()?.coerceIn(1,8) ?: 3)
        .put("pins",pins).put("state",state).put("model",model.trim())
}

@Composable
internal fun CompressionFields(form:CompressionForm) = with(form) {
    ModePicker("压缩模式",mode,Compression.modes){mode=it}
    Note(when(mode) {
        "rolling" -> "把旧摘要和新增对话合并为一段摘要。"
        "layers" -> "逐段记录场景，每积累四段，在下一次压缩时合并进早期剧情。"
        else -> "在分层记忆基础上，根据最近的发言从已省略的历史中检索原文片段。检索在本地进行。"
    })
    if(mode=="recall")Field("最多召回条数",recall){recall=it}
    if(mode!="rolling")Toggle("自动提取角色状态",state){state=it}
    Toggle("使用标记的永久记忆",pins){pins=it}
    Field("保留最近消息条数",keep){keep=it}
    Field("历史触发阈值 · tokens",threshold){threshold=it}
    Field("可用上下文占用 · %",percent){percent=it}
    Note("达到任一阈值或开始裁剪时尝试压缩。占用比例仅适用于设有上下文长度的预设。")
    Field("摘要输出上限 · tokens",maxTokens){maxTokens=it}
    Field("压缩模型 · 留空跟随主模型",model){model=it}
    Note("压缩模型沿用当前接口和密钥。切换模式后，可在「会话记忆」中重建旧摘要。")
    error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
}

@Composable
internal fun MemoryDialog(vm:Tavern,close:()->Unit) {
    val chat=vm.role.current()
    val memory=chat.optJSONObject("summary")
    val scenes=remember(memory){memory?.list("scenes").orEmpty().asReversed()}
    val enabled=Compression.enabled(vm.settings,chat)
    val prefs=Compression.options(vm.settings,chat) ?: Compression.defaults()
    val marked=remember(chat){chat.list("messages").withIndex().filter { it.value.optBoolean("pinned") }}
    var action by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest=close,title={Text("会话记忆")},text={
        LazyColumn(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            item {
                Note(if(enabled)Compression.modes.getValue(Compression.mode(prefs))+" · "+prefs.str("model").ifBlank{vm.settings.str("model")}
                    else "压缩已关闭。可在输入框左侧的工具菜单中开启。")
                Row {
                    TextButton({action="立即压缩"},enabled=enabled && !vm.busy){Text("立即压缩")}
                    TextButton({action="重建记忆"},enabled=enabled && !vm.busy){Text("重建记忆")}
                }
                Text("永久记忆 · "+marked.size)
                Note("长按消息可标记或取消。开启压缩且允许使用时优先发送，仍受上下文和发送正则限制。")
            }
            items(marked.size){i->
                val (index,row)=marked[i]
                Note("第 ${index+1} 条 · "+row.str("content").take(240))
                TextButton({close();vm.editRole { it.current().rows().getJSONObject(index).remove("pinned") }}){Text("取消标记")}
            }
            item {
                HorizontalDivider()
                if(memory==null)Note("暂无自动摘要。")
                else {
                    Text("已保存摘要 · 前 "+memory.optInt("count")+" 条")
                    if(scenes.isEmpty())Note(memory.str("text"))
                    if(memory.str("state").isNotBlank()) {
                        Text("角色状态")
                        Note(memory.str("state"))
                    }
                    if(memory.str("chapter").isNotBlank()) {
                        Text("早期剧情 · 前 "+memory.optInt("through")+" 条")
                        Note(memory.str("chapter"))
                    }
                    TextButton({action="清除摘要"}){Text("清除摘要")}
                }
            }
            items(scenes.size){i->
                val scene=scenes[i]
                Text("场景 · 第 ${scene.optInt("start")}–${scene.optInt("end")} 条")
                Note(scene.str("text"))
            }
        }
    },confirmButton={TextButton(close){Text("关闭")}})
    if(action.isNotBlank()) {
        val op=action
        val hint=when(op) {
            "清除摘要" -> "清除自动摘要和角色状态，保留原消息、永久标记和手写记忆。"
            "立即压缩" -> "跳过触发阈值，处理一批较早消息。最多调用一次压缩模型，可能产生费用。"
            else -> "从头整理较早消息，保留最近消息。长对话可能多次调用压缩模型并产生费用。中止或失败会保留原摘要。"
        }
        Confirm("$op？",hint,{action=""}) {
            close()
            if(op=="清除摘要")vm.editRole { it.current().remove("summary") }
            else vm.compactChat(op=="重建记忆")
        }
    }
}
