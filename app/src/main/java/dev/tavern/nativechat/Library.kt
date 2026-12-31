package dev.tavern.nativechat

import androidx.compose.ui.res.stringResource

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

// Original, resolution-independent coastal scene for the library and sample avatar.
@Composable fun Coast(modifier:Modifier,portrait:Boolean=false) {
    val palette = LocalAppearance.current.palette
    val dark = LocalDark.current
    Canvas(modifier) {
        fun shade(original:Long, strength:Float=.7f):Color {
            val source = Color(original)
            val tint = if (palette == Palette.PINE) source else {
                val hue = if (source.luminance() > .12f) palette.night else palette.day
                lerp(source, hue, strength * .65f)
            }
            return if(dark) lerp(tint,Color.Black,.23f) else tint
        }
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
            drawPath(p,when(color) {
                0xff5c8980L,0xff173b3cL,0xff153538L,0xff102e32L -> shade(color)
                else -> Color(color)
            })
        }
        drawRect(Brush.verticalGradient(listOf(shade(0xff173c48,1f),shade(0xff49847f,1f),shade(0xfff4bf87,.22f)),endY=sea))
        val moon=point(-.14f,.32f)
        drawCircle(Brush.radialGradient(listOf(Color(0x6affcf88),Color.Transparent),moon,h*.38f),h*.38f,moon)
        drawCircle(Color(0xffffe3ae),h*.127f,moon)
        val random=Random(326)
        repeat(32) {
            drawCircle(Color(0xb5ffe7b8),h*(.001f+random.nextFloat()*.003f),point(random.nextFloat()*1.6f-1.1f,random.nextFloat()*.46f))
        }
        facet(0xff5c8980,-2f,.70f,-2f,.46f,-1f,.5f,-.66f,.61f,-.44f,.54f,-.27f,.60f,-.2f,.665f,.18f,.55f,.36f,.47f,.65f,.57f,.7f,.7f)
        drawRect(Brush.verticalGradient(listOf(shade(0xff427e79),shade(0xff173e48)),startY=sea),Offset(0f,sea),Size(w,h-sea))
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
        if(!portrait) drawRect(Brush.horizontalGradient(0f to shade(0xff102e32,.48f),.36f to shade(0xff123539,.48f).copy(alpha=.97f),.75f to Color.Transparent))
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

internal enum class LibraryTab(val label:String) {
    RECENT("最近"), FAVORITES("收藏"), ROLES("角色")
}

internal enum class LibraryFilter(val label:String) {
    ALL("全部"), FAVORITES("仅收藏"), MULTIPLE("多段对话"), WORLD("有世界书"), RULES("有正则")
}

private fun JSONObject.worldCount(settings:JSONObject):Int {
    val embedded=if(optBoolean("bookOn",true)) optJSONArray("world")?.length() ?: 0 else 0
    return embedded + WorldBooks.boundBooks(this,settings).sumOf { it.optJSONArray("world")?.length() ?: 0 }
}

internal data class LibraryRow(val roleIndex:Int, val chatIndex:Int, val chat:JSONObject?, val match:String?) {
    val updated=chat?.optLong("updated",chat.optLong("time")) ?: 0L
}

// Recent results keep the matching conversation index. Role rows open by character ID.
internal fun libraryRows(roles:List<JSONObject>, settings:JSONObject, tab:LibraryTab,
                         filter:LibraryFilter, query:String):List<LibraryRow> {
    val keyword=query.trim()
    val rows=mutableListOf<LibraryRow>()
    for((i,role) in roles.withIndex()) {
        if((tab==LibraryTab.FAVORITES || filter==LibraryFilter.FAVORITES) && !role.optBoolean("favorite")) continue
        val chats=role.list("chats")
        if(filter==LibraryFilter.MULTIPLE && chats.size<2) continue
        if(filter==LibraryFilter.WORLD && role.worldCount(settings)==0) continue
        if(filter==LibraryFilter.RULES && (role.optJSONArray("rules")?.length() ?: 0)==0) continue
        val profile=role.profile()
        val tags=profile.optJSONArray("tags")
        val roleMatches=keyword.isEmpty() || role.name().contains(keyword,true) ||
            profile.str("creator").contains(keyword,true) ||
            (tags!=null && (0 until tags.length()).any { tags.optString(it).contains(keyword,true) })
        if(chats.isEmpty() && roleMatches && tab!=LibraryTab.RECENT)rows.add(LibraryRow(i,0,null,null))
        for((j,chat) in chats.withIndex()) {
            if(tab==LibraryTab.RECENT && chat.optBoolean("hideFromRecent"))continue
            val match=if(roleMatches) null else chat.findMatch(keyword,ReplyBody.enabled(Presets.ruleSource(settings,chat))) ?: continue
            rows.add(LibraryRow(i,j,chat,match))
            if(tab!=LibraryTab.RECENT) break
        }
    }
    if(tab==LibraryTab.RECENT) rows.sortByDescending { it.updated }
    return rows
}

private fun JSONObject.findMatch(keyword:String,bodyOnly:Boolean):String? {
    val title=label()
    if(title.contains(keyword,true)) return title
    val messages=rows()
    for(i in messages.length()-1 downTo 0) {
        val message=messages.optJSONObject(i) ?: continue
        val raw=message.str("content")
        val text=if(bodyOnly && message.str("role")=="assistant") {
            if(!raw.contains(keyword,true)) continue
            ReplyBody.extract(raw)
        } else raw
        val at=text.indexOf(keyword,ignoreCase=true)
        if(at>=0) {
            val start=(at-8).coerceAtLeast(0)
            return (if(start>0) "…" else "") + text.substring(start,minOf(text.length,at+80)).replace('\n',' ')
        }
    }
    return null
}

@Composable private fun LibrarySearch(vm:Tavern) {
    var expanded by remember { mutableStateOf(false) }
    val focus=LocalFocusManager.current
    val filter=vm.libraryFilter
    val active=filter!=LibraryFilter.ALL
    OutlinedTextField(vm.search,{vm.search=it},Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=4.dp),
        singleLine=true,shape=RoundedCornerShape(16.dp),
        colors=OutlinedTextFieldDefaults.colors(unfocusedContainerColor=Panel,
            unfocusedBorderColor=MaterialTheme.colorScheme.outlineVariant),
        placeholder={Text("搜索角色、标签或对话",fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)},
        leadingIcon={Icon(I.Search,null,Modifier.size(21.dp),tint=Muted)},
        keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
        keyboardActions=KeyboardActions(onSearch={focus.clearFocus()}),
        trailingIcon={
            Row(verticalAlignment=Alignment.CenterVertically) {
                if(vm.search.isNotEmpty()) Action(I.Close,"清空搜索"){vm.search=""}
                VerticalDivider(Modifier.height(20.dp))
                Box {
                    TextButton({focus.clearFocus();expanded=true},contentPadding=PaddingValues(horizontal=12.dp)) {
                        Icon(I.FilterList,null,Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if(active)filter.label else "筛选")
                    }
                    DropdownMenu(expanded,{expanded=false}) {
                        LibraryFilter.entries.forEach { option ->
                            DropdownMenuItem(text={Text(option.label)},onClick={vm.libraryFilter=option;expanded=false},
                                trailingIcon={if(option==filter) Icon(I.Check,null,tint=Pine)})
                        }
                    }
                }
            }
        })
}

@Composable
private fun LibrarySelectionBar(vm:Tavern,selected:Set<String>,visible:List<LibraryRow>,change:(Set<String>)->Unit) {
    var deleting by remember { mutableStateOf(false) }
    val recent=vm.tab==LibraryTab.RECENT
    val roles=vm.roles
    val single=selected.size==1
    val contract=remember(single,recent) {
        ActivityResultContracts.CreateDocument(when {
            !single -> "application/zip"
            recent -> "application/octet-stream"
            else -> "application/json"
        })
    }
    val save=rememberLauncherForActivityResult(contract) { uri ->
        if(uri!=null) {
            if(recent)vm.exportChats(uri,selected) else vm.exportRoles(uri,selected)
        }
    }
    val ids=remember(visible,recent) { visible.map {
        (if(recent)checkNotNull(it.chat) else roles[it.roleIndex]).getString("id")
    }.toSet() }
    val enabled=!vm.busy && ids.containsAll(selected)
    val all=ids==selected
    Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=10.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Action(I.Close,"退出多选",!vm.busy){change(emptySet())}
        Text("已选 ${selected.size}",Modifier.weight(1f),fontSize=18.sp,fontWeight=FontWeight.SemiBold,maxLines=1)
        TextButton({change(if(all)emptySet() else ids)},
            enabled=enabled && visible.isNotEmpty()) { Text(if(all)"取消全选" else "全选") }
        TextButton({
            val name=when {
                !single && recent -> "对话历史-${selected.size}段.zip"
                !single -> "角色卡-${selected.size}张.zip"
                recent -> visible.first { it.chat?.str("id") in selected }.let { SavedChat(roles[it.roleIndex],checkNotNull(it.chat)).fileName() }
                else -> roles.first { it.str("id") in selected }.cardFileName()
            }
            save.launch(name)
        },enabled=enabled) { Text("导出") }
        TextButton({deleting=true},enabled=enabled) { Text("删除",color=MaterialTheme.colorScheme.error) }
    }
    if(deleting && recent) {
        Confirm("删除 ${selected.size} 段对话？","所选对话及其消息将永久删除，角色卡和未选中的对话会保留。此操作无法撤销。",
            {deleting=false}) { vm.removeChats(selected);change(emptySet()) }
    } else if(deleting) {
        val targets=roles.filter { it.str("id") in selected }
        val count=targets.sumOf { it.getJSONArray("chats").length() }
        val names=targets.take(3).joinToString("、") { it.name().take(24) }+
            if(targets.size>3)"等" else ""
        Confirm("删除 ${targets.size} 个角色？",
            "将删除${names}，以及这些角色的全部 ${count} 段对话（含分支）、头像和角色插件。此操作无法撤销。\n\n导出的角色卡不含聊天记录。如需保留对话，请先在设置中备份。",
            {deleting=false}) { vm.removeRoles(selected);change(emptySet()) }
    }
}

@Composable fun Library(vm:Tavern,pick:(String)->Unit) {
    val roles=vm.roles
    val settings=vm.settings
    fun bodyOnly(chat:JSONObject)=ReplyBody.enabled(Presets.ruleSource(settings,chat))
    val tab=vm.tab
    val recent=tab==LibraryTab.RECENT
    val filter=vm.libraryFilter
    val keyword=vm.search.trim()
    val searching=keyword.isNotEmpty() || filter!=LibraryFilter.ALL
    val state=rememberLazyListState()
    val focus=LocalFocusManager.current
    var selection by rememberSaveable(tab,filter,keyword) { mutableStateOf(emptySet<String>()) }
    val selecting=tab!=LibraryTab.FAVORITES && selection.isNotEmpty()
    val lastRole=if(recent && !searching && !selecting)roles.indexOfFirst { it.currentOrNull()?.optBoolean("hideFromRecent")==false } else -1
    fun toggle(id:String) {
        focus.clearFocus()
        selection=if(id in selection)selection-id else selection+id
    }
    // A new query or library snapshot invalidates the previous results and their indices.
    val all=key(roles,settings,tab,filter,keyword) {
        if(keyword.isEmpty()) remember { libraryRows(roles,settings,tab,filter,keyword) }
        else produceState<List<LibraryRow>?>(null) {
            value=withContext(Dispatchers.Default) { libraryRows(roles,settings,tab,filter,keyword) }
        }.value
    }
    LaunchedEffect(tab,filter,keyword) { state.scrollToItem(0) }
    BackHandler(searching) { focus.clearFocus();vm.clearLibrarySearch() }
    BackHandler(selecting) { if(!vm.busy)selection=emptySet() }
    Column(Modifier.fillMaxSize()) {
        if(selecting) {
            LibrarySelectionBar(vm,selection,all.orEmpty()) { selection=it }
        } else Row(Modifier.padding(20.dp,12.dp,14.dp,10.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(stringResource(R.string.app_name),fontSize=27.sp,fontWeight=FontWeight.Bold,letterSpacing=1.sp,modifier=Modifier.weight(1f))
            Action(I.Tune,"设置",!vm.busy){vm.openPage(Screen.Model)}
            FilledIconButton(onClick={pick("auto")},enabled=!vm.busy) { Icon(I.Add,"导入文件") }
        }
        if(!selecting)TranslationTasks(vm.cardTranslations) { vm.openRoleProfile(it.id) }
        LazyColumn(Modifier.fillMaxSize(),state=state,contentPadding=PaddingValues(bottom=32.dp)) {
            if(lastRole>=0) item {
                val first=roles[lastRole]
                Box(Modifier.padding(horizontal=20.dp,vertical=8.dp).fillMaxWidth().height(172.dp).clip(Rounded)
                    .combinedClickable(enabled=!vm.busy,onClick={vm.select(lastRole)},
                        onLongClickLabel="多选对话",onLongClick={toggle(first.current().getString("id"))})) {
                    Coast(Modifier.matchParentSize())
                    Column(Modifier.padding(21.dp,18.dp).fillMaxHeight().fillMaxWidth(.63f),verticalArrangement=Arrangement.SpaceBetween) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Icon(I.Bedtime,null,Modifier.size(15.dp),tint=Color(0xffffd69b))
                            Text("  上次对话",color=Color(0xffffdfab),fontSize=12.sp,letterSpacing=1.sp)
                        }
                        Column {
                            Text(first.name(),fontSize=23.sp,fontWeight=FontWeight.Bold,color=Color.White,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(chatText(first.current().snippet(bodyOnly(first.current())), LocalAppearance.current.palette.night, dark=true),fontSize=13.sp,lineHeight=20.sp,color=Color(0xffe0e4e6),maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text("继续对话  ",color=Color.White,fontSize=14.sp,fontWeight=FontWeight.Medium)
                            Icon(Icons.AutoMirrored.Rounded.ArrowForward,null,Modifier.size(17.dp),tint=Color.White)
                        }
                    }
                }
            }
            if(!selecting)stickyHeader(key="library-controls") {
                Column(Modifier.background(Paper).padding(bottom=6.dp)) {
                    Row(Modifier.padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
                        Row(Modifier.selectableGroup()) {
                            LibraryTab.entries.forEach { option ->
                                val selected=tab==option
                                Column(Modifier.clip(Rounded).selectable(selected,role=Role.Tab,onClick={vm.tab=option})
                                    .padding(10.dp,9.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                                    Text(option.label,color=if(selected) Ink else Muted,fontSize=17.sp,fontWeight=if(selected)FontWeight.Bold else FontWeight.Normal)
                                    Spacer(Modifier.height(6.dp))
                                    Box(Modifier.size(18.dp,3.dp).background(if(selected)Pine else Color.Transparent,CircleShape))
                                }
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        if(searching) {
                            TextButton({focus.clearFocus();vm.clearLibrarySearch()}) { Text("重置") }
                        } else {
                            Box {
                                var expanded by remember(tab) { mutableStateOf(false) }
                                IconButton(onClick={expanded=true},enabled=!vm.busy) {
                                    Icon(I.PersonAdd,"新建角色",tint=if(vm.busy)Muted else Pine)
                                }
                                DropdownMenu(expanded,{expanded=false}) {
                                    MenuLine("新建",I.PersonAdd){expanded=false;vm.openPage(Screen.Profile)}
                                    MenuLine("获取",I.Explore){expanded=false;vm.openPage(Screen.Chub)}
                                }
                            }
                        }
                    }
                    LibrarySearch(vm)
                }
            }
            if(all==null) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(20.dp)) }
            items(all.orEmpty(),key={if(recent)checkNotNull(it.chat).str("id") else roles[it.roleIndex].str("id")}) { row ->
                val (i,j,chat,match)=row
                val role=roles[i]
                val id=(if(recent)checkNotNull(chat) else role).getString("id")
                val checked=selecting && id in selection
                val click=if(tab!=LibraryTab.FAVORITES)Modifier.combinedClickable(enabled=!vm.busy,
                    onLongClickLabel=if(recent)"多选对话" else "多选角色",onLongClick={toggle(id)},
                    onClick={when {
                        selecting->toggle(id)
                        recent->vm.select(i,j)
                        else->vm.openRoleProfile(id)
                    }})
                else Modifier.clickable(enabled=!vm.busy){vm.select(i,j)}
                Row(Modifier.fillMaxWidth().background(if(checked)Mist else Color.Transparent)
                    .then(click).then(if(selecting)Modifier.semantics { selected=checked } else Modifier)
                    .padding(21.dp,13.dp),verticalAlignment=Alignment.CenterVertically) {
                    Portrait(vm,role,52)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                        val title=if(recent) chat?.label() else null
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text(if(title!=null)role.name()+" · "+title else role.name(),Modifier.weight(1f),fontWeight=FontWeight.SemiBold,fontSize=17.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                            if(recent) Text(shortDate(row.updated),color=Muted,fontSize=12.sp)
                        }
                        val summary=when {
                            match!=null && match!=title -> match
                            recent && chat!=null -> chat.snippet(bodyOnly(chat))
                            else -> {
                                val count=role.list("chats").count { !it.optBoolean("hideFromRecent") }
                                "$count 段对话  ·  ${role.worldCount(settings)} 条世界书 · ${role.list("rules").size} 条正则"
                            }
                        }
                        Text(chatText(summary),
                            fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=Muted)
                    }
                    if(selecting) {
                        Box(Modifier.size(48.dp),contentAlignment=Alignment.Center) {
                            Icon(if(checked)I.CheckBox else I.CheckBoxOutlineBlank,null,tint=if(checked)Pine else Muted)
                        }
                    } else if(!recent) {
                        val fav=role.optBoolean("favorite")
                        IconButton(onClick={vm.change { it.list("roles")[i].put("favorite",!fav) }},enabled=!vm.busy) {
                            Icon(if(fav) I.Star else I.StarBorder,if(fav)"取消收藏" else "收藏",tint=if(fav)Color(0xffcd893d) else Muted)
                        }
                    }
                }
            }
            if(all!=null && all.isEmpty()) item { Box(Modifier.fillMaxWidth().padding(30.dp),contentAlignment=Alignment.Center) {
                Note(when {
                    searching -> "没有匹配的结果，试试其他关键词或重置筛选"
                    tab==LibraryTab.FAVORITES -> "在「角色」页点星标即可收藏"
                    recent && roles.isNotEmpty() -> "暂无最近对话，去「角色」页开始聊天"
                    else -> "点右上角的加号导入角色卡，或点人像加号新建或获取角色"
                })
            }}
            if(vm.settings.str("model").isBlank() && !searching && !selecting) item {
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
