package dev.tavern.nativechat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun ChubOptions(title:String,close:()->Unit,reset:()->Unit,apply:()->Unit,valid:Boolean=true,
    body:@Composable ColumnScope.()->Unit) {
    Dialog(close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.widthIn(max=560.dp).fillMaxWidth().fillMaxHeight(.9f).padding(12.dp),shape=Rounded,color=Paper) {
            Column(Modifier.padding(horizontal=16.dp,vertical=10.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(title,Modifier.weight(1f),fontSize=19.sp,fontWeight=FontWeight.Bold)
                    TextButton(reset){Text("重置")}
                    Action(I.Close,"关闭",click=close)
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical=6.dp),
                    verticalArrangement=Arrangement.spacedBy(8.dp),content=body)
                HorizontalDivider()
                Button(apply,Modifier.fillMaxWidth().padding(top=10.dp),enabled=valid){Text("应用")}
            }
        }
    }
}

@Composable
internal fun ChubFilterDialog(value:ChubFilters,close:()->Unit,apply:(ChubFilters)->Unit) {
    var draft by rememberSaveable { mutableStateOf(value) }
    var low by rememberSaveable { mutableStateOf(value.minTokens.toString()) }
    var high by rememberSaveable { mutableStateOf(value.maxTokens.toString()) }
    var days by rememberSaveable { mutableStateOf(value.days?.toString().orEmpty()) }
    val min=low.toIntOrNull() ?: 50
    val max=high.toIntOrNull() ?: 100000
    val valid=min<=max && max>0 && (days.isEmpty() || (days.toIntOrNull() ?: 0)>0)
    ChubOptions("筛选角色",close,{
        draft=ChubFilters()
        low=draft.minTokens.toString()
        high=draft.maxTokens.toString()
        days=""
    },{apply(draft.copy(minTokens=min,maxTokens=max,days=days.toIntOrNull()))},valid) {
        Text("角色卡长度",fontWeight=FontWeight.Bold)
        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            NumberField("最少 tokens",low,Modifier.weight(1f)){low=it}
            NumberField("最多 tokens",high,Modifier.weight(1f)){high=it}
        }
        NumberField("近多少天发布（留空不限）",days,Modifier.fillMaxWidth()){days=it}
        if(!valid)Text("请检查长度范围，最大值和天数须大于零。",color=MaterialTheme.colorScheme.error)
        HorizontalDivider(Modifier.padding(vertical=4.dp))
        FilterToggle("仅看站点推荐",draft.recommended){draft=draft.copy(recommended=it)}
        FilterToggle("包含衍生卡",draft.includeForks){draft=draft.copy(includeForks=it)}
        FilterToggle("带世界书",draft.lore){draft=draft.copy(lore=it)}
        FilterToggle("带示例对话",draft.examples){draft=draft.copy(examples=it)}
        FilterToggle("多个开场白",draft.greetings){draft=draft.copy(greetings=it)}
        FilterToggle("按当前排序升序显示",draft.ascending){draft=draft.copy(ascending=it)}
    }
}

@Composable
internal fun FilterToggle(label:String,value:Boolean,change:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).toggleable(value,role=Role.Switch,onValueChange=change),
        verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f),fontWeight=FontWeight.Medium)
        Switch(value,null)
    }
}

@Composable
private fun NumberField(label:String,value:String,modifier:Modifier,change:(String)->Unit) {
    OutlinedTextField(value,{s->if(s.length<=6 && s.all { it in '0'..'9' })change(s)},modifier,
        label={Text(label,fontSize=13.sp)},shape=Rounded,singleLine=true,
        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
}

@Composable
internal fun SelectedTags(tags:ChubTags,change:(ChubTags)->Unit) {
    if(tags.count==0)return
    val labels=LocalChubLabels.current
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        for(negative in listOf(false,true))for(tag in if(negative)tags.exclude else tags.include) {
            val title=labels.display(tag)
            InputChip(true,{change(tags.select(tag,negative))},label={Text(if(negative)"排除 $title" else "#$title")},
                trailingIcon={Icon(I.Close,"移除 $title",Modifier.size(15.dp))})
        }
    }
}

@Composable
internal fun ChubTagDialog(value:ChubTags,reader:@Composable (ChubQuery,(ChubResults?,String)->Unit)->Unit,
    close:()->Unit,apply:(ChubTags)->Unit) {
    var tags by rememberSaveable { mutableStateOf(value) }
    var negative by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var reload by remember { mutableIntStateOf(0) }
    val labels=LocalChubLabels.current
    val query=ChubQuery(search,ChubSort.POPULAR,page,tagDirectory=true)
    var results by remember(query,reload) { mutableStateOf<ChubResults?>(null) }
    var error by remember(query,reload) { mutableStateOf("") }
    LaunchedEffect(results){labels.translate(results?.topics.orEmpty())}
    ChubOptions("选择标签",close,{tags=ChubTags();negative=false},{apply(tags)}) {
        val focus=LocalFocusManager.current
        fun submit() {
            focus.clearFocus()
            search=labels.original(input)
            page=1
            reload++
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilterChip(!negative,{negative=false},label={Text("包含")})
            FilterChip(negative,{negative=true},label={Text("排除")})
        }
        SelectedTags(tags){tags=it}
        if(tags.include.size>1)FilterToggle("匹配任一包含标签",tags.any){tags=tags.copy(any=it)}
        OutlinedTextField(input,{input=it.take(160)},Modifier.fillMaxWidth(),singleLine=true,shape=Rounded,
            placeholder={Text("搜索或输入中英文标签",fontSize=14.sp)},
            trailingIcon={Row {
                if(input.isNotEmpty())SmallAction(I.Close,"清空标签搜索",true){input="";submit()}
                SmallAction(I.Search,"搜索标签",true,::submit)
            }},keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={submit()}))
        if(input.isNotBlank())TextButton({
            input.split(',','，').forEach { tags=tags.select(labels.original(it),negative,toggle=false) }
            input=""
            submit()
        }) { Text(if(negative)"排除输入的标签" else "添加输入的标签") }
        Note(if(search.isEmpty())"热门标签 · 可用逗号分隔多个标签" else "“${labels.display(search)}”的标签搜索结果")
        val current=results
        if(current==null && error.isEmpty()) {
            Box(Modifier.fillMaxWidth().height(120.dp),contentAlignment=Alignment.Center) {
                key(query,reload){reader(query){data,msg->results=data;error=msg}}
                CircularProgressIndicator()
            }
        } else if(current==null || current.topics.isEmpty()) {
            Note(error.ifBlank { "没有匹配的标签，可以直接添加输入的标签。" })
            if(error.isNotBlank())TextButton({reload++}){Text("重试")}
        } else {
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                for(tag in current.topics) {
                    val excluded=tags.exclude.any { it.equals(tag,true) }
                    val included=tags.include.any { it.equals(tag,true) }
                    FilterChip(excluded || included,{tags=tags.select(tag,negative)},
                        label={Text((if(excluded)"− " else if(included)"+ " else "")+labels.display(tag))})
                }
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
            TextButton({page--},enabled=page>1){Text("上一页")}
            Note("第 $page 页")
            TextButton({page++},enabled=current?.next==true){Text("下一页")}
        }
        Note(labels.status.ifEmpty { "生僻标签用当前模型翻译并缓存，仅发送标签名。" })
    }
}
