package dev.tavern.nativechat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val cardWorkers=Dispatchers.Default.limitedParallelism(2)
private val soft=RoundedCornerShape(14.dp)

@Composable
internal fun NativeCardMessage(session:CardSession,index:Int,fallback:String,modifier:Modifier,
                               enabled:Boolean,choose:(String)->Unit) {
    // A new snapshot must not briefly show another greeting, branch, or character.
    key(session,index) {
        val cached=remember { session.cached(index) }
        val blocks by produceState(cached) {
            if(cached==null)value=withContext(cardWorkers) { session.load(index).orEmpty() }
        }
        val model=blocks
        if(model==null) MessageText(fallback,modifier)
        else if(model.isEmpty()) ChatMessage(fallback,modifier)
        else Column(modifier,verticalArrangement=Arrangement.spacedBy(10.dp)) {
            CardContents(model,enabled,choose)
        }
    }
}

@Composable
private fun CardContents(blocks:List<CardBlock>,enabled:Boolean,choose:(String)->Unit) {
    for(block in blocks) when(block) {
        is CardBlock.Words -> {
            val plain=block.text.spanStyles.isEmpty()
            val text=if(plain)chatText(block.text.text) else block.text
            Text(text,color=LocalContentColor.current,fontSize=if(block.heading)19.sp else 16.sp,
                lineHeight=if(block.heading)26.sp else 27.sp,fontWeight=if(block.heading)FontWeight.Bold else FontWeight.Normal)
        }
        is CardBlock.Boxed -> {
            val bg=block.background
            val ink=if(bg==null) Ink else if(bg.luminance()>.35f)Color(0xff181b1e) else Color.White
            Surface(shape=soft,color=bg ?: Mist.copy(alpha=.57f),contentColor=ink) {
                Column(Modifier.fillMaxWidth().padding(13.dp,11.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                    if(block.title.isNotEmpty())Text(block.title,color=Pine,fontSize=14.sp,fontWeight=FontWeight.Bold)
                    CardContents(block.blocks,enabled,choose)
                }
            }
        }
        is CardBlock.Fold -> Disclosure(block.title,block.open) {
            CardContents(block.blocks,enabled,choose)
        }
        is CardBlock.Status -> CardStatus(block.fields)
        is CardBlock.Picture -> CardPicture(block)
        is CardBlock.Choice -> OutlinedButton(onClick={choose(block.label)},enabled=enabled,
            modifier=Modifier.fillMaxWidth()) {
            Icon(I.EditNote,"填入输入框",Modifier.size(19.dp))
            Spacer(Modifier.width(8.dp))
            Text(block.label)
        }
        is CardBlock.Bar -> {
            if(block.label.isNotBlank())Text(block.label,fontSize=14.sp)
            LinearProgressIndicator(progress={block.fraction},modifier=Modifier.fillMaxWidth())
        }
        is CardBlock.Table -> Column(Modifier.fillMaxWidth().clip(soft).background(Panel)) {
            for((index,row) in block.rows.withIndex()) {
                Row(Modifier.fillMaxWidth().background(if(index==0)Mist else Panel).padding(8.dp)) {
                    for(cell in row)Text(cell,Modifier.weight(1f).padding(horizontal=4.dp),color=Ink,fontSize=14.sp,
                        fontWeight=if(index==0)FontWeight.Bold else FontWeight.Normal)
                }
                if(index!=block.rows.lastIndex)HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
            }
        }
        CardBlock.Rule -> HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun Disclosure(title:String,initial:Boolean,content:@Composable ColumnScope.()->Unit) {
    var open by remember { mutableStateOf(initial) }
    Surface(Modifier.fillMaxWidth(),shape=soft,color=Panel,border=BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant)) {
        Column {
            Row(Modifier.fillMaxWidth().clickable(role=Role.Button) { open=!open }
                .semantics { stateDescription=if(open)"已展开" else "已收起" }
                .padding(14.dp,12.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(title,Modifier.weight(1f),color=Pine,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
                Icon(if(open)I.ExpandLess else I.ExpandMore,null,tint=Pine)
            }
            if(open)Column(Modifier.fillMaxWidth().padding(horizontal=14.dp).padding(bottom=14.dp),
                verticalArrangement=Arrangement.spacedBy(9.dp),content=content)
        }
    }
}

private val overview=setOf("时间天气","地点","好感度","好感度阶段","bgm")
private val social=setOf("未读消息","附近的人")
private val basics=setOf("年龄","服装","心情","内心","钱","姿势","道具")

@Composable
private fun CardStatus(fields:Map<String,String>) {
    val tabs=remember(fields) {
        val items=fields.filter{it.key !in overview && it.value.isNotBlank()}
        listOf("基本" to items.filterKeys{it in basics},"周边" to items.filterKeys{it in social},
            "详情" to items.filterKeys{it !in basics && it !in social}).filter{it.second.isNotEmpty()}
    }
    Disclosure("角色状态",true) {
        for(label in listOf("时间天气","地点")) {
            val value=fields[label].orEmpty()
            if(value.isNotBlank())Row(verticalAlignment=Alignment.CenterVertically) {
                Icon(if(label=="地点")I.Place else I.Schedule,label,Modifier.size(17.dp),tint=Muted)
                Text(value,Modifier.padding(start=8.dp),color=Ink,fontSize=14.sp,lineHeight=21.sp)
            }
        }
        val score=fields["好感度"].orEmpty()
        val stage=fields["好感度阶段"].orEmpty()
        if(score.isNotEmpty() || stage.isNotEmpty()) {
            val value=score.removeSuffix("%").trim().toFloatOrNull()?.takeIf{it.isFinite()}
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(if(stage.isEmpty())"好感度" else "好感度 · 阶段$stage",Modifier.weight(1f),fontSize=14.sp,color=Muted)
                Text(if(value==null || score.endsWith("%"))score else "$score%",color=Pine,fontWeight=FontWeight.Bold)
            }
            if(value!=null) LinearProgressIndicator(progress={(value/100f).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
        }
        if(tabs.isNotEmpty()) {
            var current by remember(tabs){mutableIntStateOf(0)}
            if(tabs.size>1) Row(Modifier.fillMaxWidth().clip(soft).background(Mist.copy(alpha=.55f)).padding(3.dp)) {
                for((i,tab) in tabs.withIndex()){
                    val selected=i==current
                    Box(Modifier.weight(1f).clip(soft).background(if(selected)Panel else Color.Transparent)
                        .clickable(role=Role.Tab){current=i}.padding(vertical=8.dp),contentAlignment=Alignment.Center) {
                        Text(tab.first,color=if(selected)Pine else Muted,fontWeight=FontWeight.SemiBold,fontSize=14.sp)
                    }
                }
            }
            for((name,value) in tabs[current].second) Row(Modifier.fillMaxWidth()) {
                Text(name,Modifier.width(78.dp),color=Muted,fontSize=14.sp,lineHeight=22.sp)
                Text(value,Modifier.weight(1f),color=Ink,fontSize=14.sp,lineHeight=22.sp)
            }
        }
    }
}

@Composable
internal fun CardPicture(image:CardBlock.Picture) {
    val context=LocalContext.current
    val request=remember(context,image.url){chatImageRequest(context,image.url)}
    var viewing by remember(image){mutableStateOf(false)}
    var failed by remember(image){mutableStateOf(false)}
    if(!failed) AsyncImage(model=request,contentDescription=image.label,contentScale=ContentScale.Fit,
        modifier=Modifier.fillMaxWidth().heightIn(min=84.dp,max=420.dp).clip(soft).background(Mist)
            .clickable(enabled=!failed){viewing=true},
        onError={failed=true},onSuccess={failed=false})
    if(failed) TextButton(onClick={failed=false}) { Text("图片加载失败 · 重试") }
    if(viewing) NativeImageViewer(image,close={viewing=false})
}
