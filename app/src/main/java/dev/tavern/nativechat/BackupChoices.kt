package dev.tavern.nativechat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable internal fun BackupChoices(vm:Tavern,archive:Backup?,close:()->Unit) {
    val appearance=LocalAppearance.current
    val pick=LocalPickFile.current
    val save=LocalSaveFile.current
    val available=archive?.parts ?: Part.entries.toSet()
    var selected by remember(archive) { mutableStateOf(available) }
    var confirm by remember {mutableStateOf(false)}
    val restoring=archive!=null
    val enabled=!vm.busy
    AlertDialog(onDismissRequest={if(enabled)close()},
        title={ Text(if(confirm)"确认恢复？" else if(restoring)"选择恢复内容" else "备份与恢复") },
        text={
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (!restoring) {
                    OutlinedButton({close();pick("backup")},Modifier.fillMaxWidth(),enabled=enabled) {
                        Icon(I.FileOpen,null,Modifier.size(18.dp))
                        Text("  从 ZIP 文件恢复")
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (confirm && archive!=null) {
                    Text(selected.joinToString("、"){it.title},fontWeight=FontWeight.Medium)
                    Spacer(Modifier.height(12.dp))
                    Text("所选配置会替换本机对应内容。角色按 ID 匹配，本机独有角色保留。未选的类别不变。",fontSize=14.sp)
                    if(Part.MODEL in selected){
                        val url=archive.settings.str("url")
                        Text("模型接口  "+url,color=Pine,fontSize=14.sp)
                        if(url!=vm.settings.str("url"))Text("接口发生变化，原密钥会清除。",color=MaterialTheme.colorScheme.error,fontSize=14.sp)
                    }
                    if(Part.SCRIPTS in selected)Note("恢复的助手脚本默认停用。")
                    Note("只恢复可信的备份。建议先备份当前数据。")
                    if(vm.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                    else if(vm.notice.isNotBlank())Text(vm.notice,color=MaterialTheme.colorScheme.error)
                } else {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text((if(restoring)"可恢复" else "备份内容")+"  ${selected.size}/${available.size}",
                            Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
                        TextButton({selected=if(selected==available)emptySet() else available},enabled=enabled) {
                            Text(if(selected==available)"取消全选" else "全选")
                        }
                    }
                    for (part in Part.entries.filter{it in available}) {
                        val on=part in selected
                        Row(Modifier.fillMaxWidth().heightIn(min=44.dp)
                            .toggleable(on,enabled,Role.Checkbox){ selected=if(it) selected+part else selected-part },
                            verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(on,null,enabled=enabled)
                            Text(part.title,Modifier.weight(1f).padding(horizontal=8.dp),fontSize=14.sp,lineHeight=20.sp)
                            if(archive!=null)Note(archive.summary(part))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Note(if(restoring)"仅显示文件包含的类别。若只恢复聊天等数据，缺少的角色将用备份中的名称创建。"
                        else "导出已保存的内容，不含 API 密钥。ZIP 未加密，可能包含私人对话和人设，请妥善保管。")
                }
            }
        },
        confirmButton={
            TextButton({
                when {
                    !restoring -> {vm.backupSelection=selected;close();save("backup")}
                    !confirm -> {vm.notice="";confirm=true}
                    else -> vm.restoreBackup(selected,appearance)
                }
            },enabled=enabled && selected.isNotEmpty()) {
                Text(if(confirm)"确认恢复" else if(restoring)"下一步" else "导出备份")
            }
        },
        dismissButton={TextButton({if(confirm)confirm=false else close()},enabled=enabled){Text(if(confirm)"返回" else "取消")}})
}
