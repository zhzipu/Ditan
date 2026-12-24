package dev.tavern.nativechat

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

// Original, resolution-independent coastal scene for the library and sample avatar.
@Composable fun Coast(modifier:Modifier,portrait:Boolean=false) {
    Canvas(modifier) {
        val h=size.height
        val w=size.width
        val center=if(portrait) w*.5f else w-h*.48f
        val sea=h*.66f
        fun point(x:Float,y:Float)=Offset(center+x*h,h*y)
        fun facet(color:Long,vararg pts:Float) {
            val p=Path()
            for(i in pts.indices step 2) {
                val v=point(pts[i],pts[i+1])
                if(i==0) p.moveTo(v.x,v.y) else p.lineTo(v.x,v.y)
            }
            p.close()
            drawPath(p,Color(color))
        }
        drawRect(Brush.verticalGradient(listOf(Color(0xff173c48),Color(0xff49847f),Color(0xfff4bf87)),endY=sea))
        val moon=point(-.14f,.32f)
        drawCircle(Brush.radialGradient(listOf(Color(0x6affcf88),Color.Transparent),moon,h*.38f),h*.38f,moon)
        drawCircle(Color(0xffffe3ae),h*.127f,moon)
        val random=Random(326)
        repeat(32) {
            drawCircle(Color(0xb5ffe7b8),h*(.001f+random.nextFloat()*.003f),point(random.nextFloat()*1.6f-1.1f,random.nextFloat()*.46f))
        }
        facet(0xff5c8980,-2f,.70f,-2f,.46f,-1f,.5f,-.66f,.61f,-.44f,.54f,-.27f,.60f,-.2f,.665f,.18f,.55f,.36f,.47f,.65f,.57f,.7f,.7f)
        drawRect(Brush.verticalGradient(listOf(Color(0xff427e79),Color(0xff173e48)),startY=sea),Offset(0f,sea),Size(w,h-sea))
        repeat(54) {
            val y=.67f+random.nextFloat()*.31f
            val x=-.14f+(random.nextFloat()-.5f)*(y-.51f)*.98f
            drawLine(Color(0x72ffda9c),point(x,y),point(x+random.nextFloat()*.128f,y),h*.005f)
        }
        facet(0xff173b3c,-.12f,.85f,.01f,.75f,.062f,.65f,.21f,.617f,.28f,.67f,.56f,.61f,.56f,.89f)
        facet(0xffffe4b6,.078f,.655f,.113f,.356f,.17f,.356f,.203f,.645f)
        facet(0xffc88859,.16f,.356f,.17f,.356f,.203f,.645f,.163f,.645f)
        facet(0xff153538,.09f,.36f,.09f,.33f,.19f,.33f,.19f,.36f)
        facet(0xfffcd386,.111f,.329f,.111f,.264f,.17f,.264f,.17f,.329f)
        facet(0xff153538,.084f,.269f,.14f,.215f,.198f,.269f)
        facet(0x50fff1be,-.56f,.19f,.125f,.28f,.125f,.316f,-.56f,.44f)
        for(y in listOf(.41f,.515f,.605f)) drawLine(Color(0xff265052),point(.127f,y),point(.127f,y+.031f),h*.014f)
        facet(0xff102e32,-.14f,1f,.12f,.89f,.26f,.79f,.6f,.74f,.6f,1f)
        if(!portrait) drawRect(Brush.horizontalGradient(0f to Color(0xff102e32),.36f to Color(0xf5123539),.75f to Color.Transparent))
    }
}

fun shortDate(time:Long):String {
    val date=Date(time)
    val day=SimpleDateFormat("yyyyMMdd",Locale.ROOT)
    return SimpleDateFormat(if(day.format(date)==day.format(Date()))"HH:mm" else "MM/dd",Locale.ROOT).format(date)
}

@Composable fun MenuLine(title:String,icon:ImageVector,action:()->Unit) {
    DropdownMenuItem(text={Text(title)},leadingIcon={Icon(icon,null,tint=Pine)},onClick=action)
}

@Composable fun SearchField(query:String,label:String,onChange:(String)->Unit) {
    OutlinedTextField(query,onChange,Modifier.fillMaxWidth(),placeholder={Text(label)},shape=RoundedCornerShape(16.dp),
        leadingIcon={Icon(I.Search,null)},singleLine=true,
        trailingIcon={if(query.isNotEmpty())Action(I.Close,"清空"){onChange("")}})
}

@Composable fun Library(vm:Tavern,pick:(String)->Unit) {
    var adding by remember {mutableStateOf(false)}
    var searching by remember {mutableStateOf(vm.search.isNotBlank())}
    val roles=vm.roles
    val bodyOnly=remember(vm.settings){ReplyBody.enabled(Presets.active(vm.settings))}
    val keyword=vm.search.trim()
    val all=remember(roles,vm.tab,keyword) {
        roles.flatMapIndexed { index,role ->
            val chats=role.list("chats")
            (if(vm.tab==1)chats else chats.take(1)).mapIndexedNotNull { j,chat ->
                if(vm.tab==2 && !role.optBoolean("favorite")) null
                else if(keyword.isNotEmpty() && !role.name().contains(keyword,true) &&
                    !chat.label().contains(keyword,true) && !chat.list("messages").any { it.str("content").contains(keyword,true) }) null
                else Triple(index,j,chat)
            }
        }.let { if(vm.tab==1) it.sortedByDescending { t-> t.third.optLong("updated",t.third.optLong("time")) } else it }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(20.dp,12.dp,14.dp,10.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(stringResource(R.string.app_name),fontSize=27.sp,fontWeight=FontWeight.Bold,letterSpacing=1.sp,modifier=Modifier.weight(1f))
            Action(I.Search,"搜索",!vm.busy){ searching=!searching;vm.search="" }
            Action(I.Tune,"模型与对话",!vm.busy){vm.openPage(Screen.Model)}
            Box {
                FilledIconButton(onClick={adding=true},enabled=!vm.busy) { Icon(I.Add,"添加角色") }
                DropdownMenu(adding,{adding=false}) {
                    MenuLine("导入角色卡",I.FileOpen){adding=false;pick("role")}
                    MenuLine("新建角色",I.PersonAdd){adding=false;vm.openPage(Screen.Profile)}
                }
            }
        }
        if(searching) Box(Modifier.padding(20.dp,4.dp)) {SearchField(vm.search,"搜索角色或聊天内容"){vm.search=it}}
        LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=32.dp)) {
            if(roles.isNotEmpty() && !searching) item {
                val first=roles.first()
                Box(Modifier.padding(horizontal=20.dp,vertical=8.dp).fillMaxWidth().height(172.dp).clip(Rounded)
                    .clickable(enabled=!vm.busy){vm.select(0)}) {
                    Coast(Modifier.matchParentSize())
                    Column(Modifier.padding(21.dp,18.dp).fillMaxHeight().fillMaxWidth(.63f),verticalArrangement=Arrangement.SpaceBetween) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Icon(I.Bedtime,null,Modifier.size(15.dp),tint=Color(0xffffd69b))
                            Text("  上次对话",color=Color(0xffffdfab),fontSize=12.sp,letterSpacing=1.sp)
                        }
                        Column {
                            Text(first.name(),fontSize=23.sp,fontWeight=FontWeight.Bold,color=Color.White,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(chatText(first.current().snippet(bodyOnly), Color(0xff9fdac9), dark=true),fontSize=13.sp,lineHeight=20.sp,color=Color(0xffd2e1dc),maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text("继续对话  ",color=Color.White,fontSize=14.sp,fontWeight=FontWeight.Medium)
                            Icon(Icons.AutoMirrored.Rounded.ArrowForward,null,Modifier.size(17.dp),tint=Color.White)
                        }
                    }
                }
            }
            item {
                Row(Modifier.padding(14.dp,8.dp,12.dp,2.dp),verticalAlignment=Alignment.CenterVertically) {
                    listOf("角色","最近","收藏").forEachIndexed { i,label ->
                        val selected=vm.tab==i
                        Column(Modifier.clip(Rounded).clickable{vm.tab=i}.padding(10.dp,9.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                            Text(label,color=if(selected) Ink else Muted,fontSize=17.sp,fontWeight=if(selected)FontWeight.Bold else FontWeight.Normal)
                            Spacer(Modifier.height(6.dp))
                            Box(Modifier.size(18.dp,3.dp).background(if(selected)Pine else Color.Transparent,CircleShape))
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton({pick("role")},enabled=!vm.busy){ Icon(I.FileDownload,null,Modifier.size(17.dp));Text(" 导入") }
                }
            }
            items(all,key={it.third.str("id")}) { (i,j,chat) ->
                val role=roles[i]
                Row(Modifier.fillMaxWidth().clickable(enabled=!vm.busy){vm.select(i,j)}.padding(21.dp,13.dp),verticalAlignment=Alignment.CenterVertically) {
                    Portrait(vm,role,52)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text(if(vm.tab==1)role.name()+" · "+chat.label() else role.name(),Modifier.weight(1f),fontWeight=FontWeight.SemiBold,fontSize=17.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                            if(vm.tab==1) Text(shortDate(chat.optLong("updated",chat.optLong("time"))),color=Muted,fontSize=12.sp)
                        }
                        val embeddedCount=if(role.optBoolean("bookOn",true))role.optJSONArray("world")?.length()?:0 else 0
                        Text(chatText(if(vm.tab==1)chat.snippet(bodyOnly) else role.list("chats").size.toString()+" 段对话  ·  "+(embeddedCount+WorldBooks.boundBooks(role,vm.settings).sumOf{it.optJSONArray("world")?.length()?:0})+" 条世界书 · "+role.list("rules").size+" 条正则"),
                            fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=Muted)
                    }
                    if(vm.tab!=1) {
                        val fav=role.optBoolean("favorite")
                        IconButton(onClick={vm.change { it.list("roles")[i].put("favorite",!fav) }},enabled=!vm.busy) {
                            Icon(if(fav) I.Star else I.StarBorder,if(fav)"取消收藏" else "收藏",tint=if(fav)Color(0xffcd893d) else Muted)
                        }
                    }
                }
            }
            if(all.isEmpty()) item { Box(Modifier.fillMaxWidth().padding(30.dp),contentAlignment=Alignment.Center) {
                Note(when {keyword!="" -> "未找到相关内容"; vm.tab==2 -> "点角色旁的星标即可收藏";else -> "点右上角的加号新建角色" })
            }}
            if(vm.settings.str("model").isBlank() && !searching) item {
                Surface(onClick={vm.openPage(Screen.Model)},modifier=Modifier.padding(20.dp,16.dp),enabled=!vm.busy,shape=Rounded,color=Mist) {
                    Row(Modifier.fillMaxWidth().padding(17.dp),verticalAlignment=Alignment.CenterVertically) {
                        Icon(I.Cable,null,tint=Pine)
                        Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                            Text("连接模型",fontWeight=FontWeight.SemiBold,color=Ink)
                            Note("添加接口和密钥，获取可用模型")
                        }
                        Icon(I.ChevronRight,null,tint=Pine)
                    }
                }
            }
        }
    }
}
