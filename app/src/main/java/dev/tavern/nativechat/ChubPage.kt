package dev.tavern.nativechat

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.core.net.toUri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException

@Composable
internal fun ChubPage(vm:Tavern,
    download:suspend (ChubEntry)->ChubDownload={Chub.download(it)},
    reader:@Composable (ChubQuery,(ChubResults?,String)->Unit)->Unit={q,done->ChubReader(q,done)}) {
    val context=LocalContext.current
    val focus=LocalFocusManager.current
    var text by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(ChubSort.HOT) }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var refresh by remember { mutableIntStateOf(0) }
    var accountPage by rememberSaveable { mutableStateOf(false) }
    var filters by rememberSaveable { mutableStateOf(ChubFilters()) }
    var tags by rememberSaveable { mutableStateOf(ChubTags()) }
    var filterOpen by rememberSaveable { mutableStateOf(false) }
    var tagsOpen by rememberSaveable { mutableStateOf(false) }
    var translationOpen by rememberSaveable { mutableStateOf(false) }
    val locale=LocalConfiguration.current.locales[0]
    val options=vm.chubTranslation.resolved(vm.settings,locale)
    val translator=remember(options,vm.settings,vm.baiduCredentials){vm.translator(options)}
    val cache=vm.chubPreviews
    val previews=remember(options.copy(enabled=false),cache.generation){mutableStateMapOf<ChubEntry,ChubEntry>()}
    var translating by remember { mutableStateOf(false) }
    var translationError by remember { mutableStateOf("") }
    var translationRetry by remember { mutableIntStateOf(0) }
    val labels=vm.chubLabels
    val query=ChubQuery(search,sort,page,filters,tags)
    val home=remember { ChubQuery() }
    val list=rememberLazyListState()
    val chipScroll=rememberScrollState()
    var selected by remember { mutableStateOf<ChubEntry?>(null) }
    var linkedPath by remember { mutableStateOf<String?>(null) }
    // A short, screen-local history lets Back/Next return to the same ranking.
    val pages=remember(search,sort,filters,tags,refresh) {
        object:LinkedHashMap<Int,ChubResults>(6,0.75f,true) {
            override fun removeEldestEntry(eldest:MutableMap.MutableEntry<Int,ChubResults>?)=size>5
        }
    }
    var results by remember(query,refresh) { mutableStateOf(pages[query.page]) }
    var error by remember(query,refresh) { mutableStateOf("") }
    if(accountPage) {
        ChubAccountPage(results?.accountVisible==true) {
            // Login, logout and preference edits can all change the result set.
            page=1
            previews.clear()
            refresh++
            accountPage=false
        }
        return
    }
    fun back() {
        if(vm.busy)return
        if(query==home && text.isEmpty() && linkedPath==null) {
            vm.back()
            return
        }
        focus.clearFocus()
        linkedPath=null
        text=""
        search=home.search
        sort=home.sort
        page=home.page
        filters=home.filters
        tags=home.tags
    }
    BackHandler { back() }
    val imported=remember(vm.roles){vm.roles.mapNotNull { it.str("chubPath").ifBlank { null } }.toSet()}
    fun browse(url:String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,url.toUri())) }
            .onFailure { vm.notice="无法打开系统浏览器" }
    }
    fun applyTags(next:ChubTags) {
        tags=next
        page=1
        selected=null
        tagsOpen=false
    }
    fun submit() {
        focus.clearFocus()
        val input=text.trim()
        if(input.contains("://")) {
            val path=Chub.path(input)
            if(path==null)vm.notice="请粘贴 Chub 的 HTTPS 角色链接"
            else linkedPath=path
        } else if(input.startsWith("#") || " #" in input) {
            var next=tags
            val keyword=input.substringBefore('#').trim()
            if(keyword.isNotBlank())search=keyword
            input.substringAfter('#').split('#',',','，').forEach { next=next.select(labels.original(it),toggle=false) }
            text=search
            applyTags(next)
        } else {
            search=input
            page=1
            refresh++
        }
    }
    linkedPath?.let { path->
        LaunchedEffect(path,options,cache.generation) {
            val listed=results?.rows?.find { it.path==path }
            val saved=if(listed==null && options.enabled) {
                try { cache.byPath(options,path) } catch(_:android.database.sqlite.SQLiteException){null}
            } else null
            if(saved!=null)previews[saved.first]=saved.second
            selected=listed ?: saved?.first ?: ChubEntry(path,path.substringAfter('/'))
            linkedPath=null
        }
    }
    LaunchedEffect(query,refresh){
        list.scrollToItem(0)
        if(query==home)chipScroll.scrollTo(0)
    }
    LaunchedEffect(query,results,refresh,options.engine,options.model,vm.baiduCredentials) {
        labels.translate(tags.include+tags.exclude+results?.rows.orEmpty().flatMap { it.tags })
    }
    // Clearing the cache should not immediately trigger a paid translation of the same page.
    val pageGeneration=remember(query,translator,translationRetry,refresh){cache.generation}
    LaunchedEffect(query,results,translator,translationRetry,refresh,cache.generation) {
        translationError=""
        translating=false
        if(!options.enabled || pageGeneration!=cache.generation)return@LaunchedEffect
        val missing=results?.rows.orEmpty().filterNot { it in previews }
        if(missing.isEmpty())return@LaunchedEffect
        try {
            translator.listing(missing,cache,onMiss={translating=true}) { original,translated->
                if(previews.size>=200)previews.remove(previews.keys.first())
                previews[original]=translated
            }
        } catch(e:CancellationException){throw e}
        catch(e:Exception){translationError=translationMessage(e)}
        finally {translating=false}
    }
    CompositionLocalProvider(LocalChubLabels provides labels) {
        Column(Modifier.fillMaxSize()) {
            val subtitle=when {
                translating->"正在翻译名称和简介…"
                results?.accountVisible==true->"Chub · 跟随账号设置"
                else->"Chub · 公开角色"
            }
            Heading(vm,"角色卡浏览器",subtitle,onBack=::back) {
                TextButton(onClick={focus.clearFocus();accountPage=true}) {
                    Text(if(results?.accountVisible==true)"账号" else "登录")
                }
                Action(I.Refresh,"刷新榜单"){ refresh++ }
                TranslationButton("翻译设置",active=options.enabled){focus.clearFocus();translationOpen=true}
            }
            OutlinedTextField(text,{text=it.take(512)},Modifier.fillMaxWidth().padding(horizontal=16.dp),
                placeholder={Text("搜索角色、#标签或粘贴链接",fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)},singleLine=true,shape=Rounded,
                trailingIcon={Row {
                    if(text.isNotEmpty())SmallAction(I.Close,"清空",true){text="";submit()}
                    SmallAction(I.Search,"搜索",true,::submit)
                }},keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={submit()}))
            Row(Modifier.fillMaxWidth().horizontalScroll(chipScroll).padding(horizontal=16.dp,vertical=4.dp),
                horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                FilterChip(filters!=ChubFilters(),{focus.clearFocus();filterOpen=true},label={Text("筛选")},
                    leadingIcon={Icon(Icons.Rounded.Tune,null,Modifier.size(17.dp))})
                FilterChip(tags.count>0,{focus.clearFocus();tagsOpen=true},label={Text("标签")},
                    leadingIcon={Icon(Icons.Rounded.Tag,null,Modifier.size(17.dp))})
                for(option in ChubSort.entries)FilterChip(sort==option,{
                    focus.clearFocus()
                    sort=option
                    page=1
                },label={Text(option.title)})
            }
            if(tags.count>0 || filters!=ChubFilters())Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    if(filters!=ChubFilters())Note(filters.summary().joinToString(" · "))
                    SelectedTags(tags,::applyTags)
                }
                TextButton({filters=ChubFilters();applyTags(ChubTags())}){Text("清除条件")}
            }
            val current=results
            if(translationError.isNotEmpty() && options.enabled)Row(Modifier.padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(translationError,Modifier.weight(1f),fontSize=13.sp,color=Muted)
                TextButton({translationRetry++}){Text("重试翻译")}
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if(current==null && error.isEmpty()) {
                    key(query,refresh){reader(query){data,msg->
                        if(data!=null) {
                            // A session can expire while paging through the same ranking.
                            if(pages.values.any { it.accountVisible!=data.accountVisible })pages.clear()
                            pages[query.page]=data
                        }
                        results=data
                        error=msg
                    }}
                    Column(Modifier.align(Alignment.Center),horizontalAlignment=Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(14.dp))
                        Note("正在读取 Chub 公开角色…")
                    }
                } else if(current==null || current.rows.isEmpty()) {
                    Column(Modifier.align(Alignment.Center).padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        Text(if(error.isBlank())"没有匹配的角色" else "角色库暂时无法加载",fontWeight=FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Note(error.ifBlank { "可换个关键词，或直接粘贴角色详情页链接。" })
                        Row {
                            TextButton({refresh++}){Text("重新加载")}
                            TextButton({browse(query.url)}){Text("打开官网")}
                        }
                    }
                } else LazyColumn(state=list,contentPadding=PaddingValues(16.dp,4.dp,16.dp,16.dp),
                    verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    if(current.sort.isNotBlank() && current.sort!=sort.siteLabel)
                        item { Note("网站当前返回的排序为 "+current.sort) }
                    itemsIndexed(current.rows,key={_,item->item.path}) { i,item ->
                        val preview=if(options.enabled)previews[item] ?: item else item
                        ChubRow(preview,(page-1)*20+i+1,item.path in imported,{applyTags(tags.select(it))}) { selected=item }
                    }
                }
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),horizontalArrangement=Arrangement.SpaceBetween,
                verticalAlignment=Alignment.CenterVertically) {
                TextButton({page--},enabled=page>1){Text("上一页")}
                Note("第 $page 页")
                TextButton({page++},enabled=current?.next==true){Text("下一页")}
            }
        }
        if(translationOpen)TranslationDialog(vm,locale,TranslationScope.BROWSER){translationOpen=false}
        if(filterOpen)ChubFilterDialog(filters,{filterOpen=false}) {filters=it;page=1;filterOpen=false}
        if(tagsOpen)ChubTagDialog(tags,reader,{tagsOpen=false},::applyTags)
        selected?.let { entry ->
            val preview=if(options.enabled)previews[entry] else null
            ChubDetail(vm,entry,preview,entry.path in imported,download,{browse(entry.link)},
                {applyTags(tags.select(it))}){selected=null}
        }
    }
}

@Composable
private fun ChubCover(entry:ChubEntry) {
    Box(Modifier.size(98.dp,132.dp).clip(Rounded).background(Mist),contentAlignment=Alignment.Center) {
        Text(entry.title.take(1),fontSize=28.sp,color=Pine)
        AsyncImage(entry.avatar,entry.title,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
    }
}

@Composable
private fun ChubRow(entry:ChubEntry,rank:Int,imported:Boolean,onTag:(String)->Unit,open:()->Unit) {
    Surface(onClick=open,color=Panel,shape=Rounded,modifier=Modifier.fillMaxWidth()) {
        Row(Modifier.padding(10.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            ChubCover(entry)
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Text("#$rank  ·  @${entry.author}"+if(imported)"  ·  已导入" else "",
                    fontSize=12.sp,color=Pine,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(entry.title,fontSize=17.sp,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
                if(entry.description.isNotBlank())Text(entry.description,fontSize=13.sp,lineHeight=18.sp,
                    maxLines=2,overflow=TextOverflow.Ellipsis,color=Muted)
                if(entry.tags.isNotEmpty())key(entry.path) {
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                        entry.tags.forEach { ChubTag(it,onTag) }
                    }
                }
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    if(entry.likes.isNotBlank()){Icon(I.FavoriteBorder,null,Modifier.size(15.dp),Pine);Note(entry.likes)}
                    if(entry.downloads.isNotBlank()){Icon(I.Download,null,Modifier.size(15.dp),Pine);Note(entry.downloads)}
                    if(entry.tokens.isNotBlank())Note("· "+entry.tokens+" tokens")
                }
            }
        }
    }
}

@Composable
private fun ChubTag(name:String,onTag:(String)->Unit) {
    Surface(onClick={onTag(name)},shape=Rounded,color=Mist) {
        Text("#"+LocalChubLabels.current.display(name),Modifier.padding(horizontal=8.dp,vertical=5.dp),
            fontSize=12.sp,lineHeight=17.sp,color=Pine)
    }
}

@Composable
private fun ChubDetail(vm:Tavern,entry:ChubEntry,preview:ChubEntry?,imported:Boolean,
    download:suspend (ChubEntry)->ChubDownload,browse:()->Unit,onTag:(String)->Unit,close:()->Unit) {
    var detail by remember(entry){mutableStateOf<ChubDownload?>(null)}
    var retry by remember {mutableIntStateOf(0)}
    var error by remember {mutableStateOf("")}
    var confirm by remember {mutableStateOf(false)}
    val card=detail
    val title=preview?.title ?: card?.role?.name() ?: entry.title
    val summary=preview?.description ?: entry.description
    fun save(value:ChubDownload) {
        close()
        vm.importChub(value)
    }
    LaunchedEffect(entry,retry) {
        if(detail!=null)return@LaunchedEffect
        error=""
        try { detail=download(entry) }
        catch(e:CancellationException){throw e}
        catch(e:Exception){error=if(e is java.io.IOException || e is IllegalArgumentException)e.message.orEmpty().ifBlank{"下载失败"} else "无法解析角色卡，请检查原始页面。"}
    }
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.widthIn(max=680.dp).fillMaxWidth().fillMaxHeight(.92f).padding(12.dp),shape=Rounded,color=Paper) {
            Column(Modifier.padding(16.dp)) {
                val role=card?.role
                val profile=role?.profile()
                val sections=remember(role){role?.let(::cardSections).orEmpty()}
                val allTags=remember(card,entry) {
                    (entry.tags+profile?.let { Chub.labels(it) }.orEmpty()).distinctBy { it.lowercase() }
                }
                val labels=LocalChubLabels.current
                LaunchedEffect(allTags) { labels.translate(allTags-entry.tags.toSet()) }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("角色卡详情",Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=19.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Action(Icons.AutoMirrored.Rounded.OpenInNew,"查看原页",click=browse)
                    Action(I.Close,"关闭",click=close)
                }
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    item {
                        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                            ChubCover(entry.copy(title=title))
                            Column(Modifier.weight(1f)) {
                                Text(title,fontWeight=FontWeight.Bold,fontSize=19.sp)
                                Note("@"+entry.author)
                            }
                        }
                    }
                    if(allTags.isNotEmpty())item {
                        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            allTags.forEach { ChubTag(it,onTag) }
                        }
                    }
                    if(summary.isNotEmpty())item {Note(summary)}
                    if(role!=null && profile!=null) {
                        item {Note("世界书 ${role.list("world").size} 条 · 正则 ${role.list("rules").size} 条 · 脚本 ${role.list("scripts").size} 个（关闭）")}
                        items(sections) { field->
                            Text(field.title,color=Pine,fontWeight=FontWeight.Bold)
                            Text(field.text,fontSize=14.sp,lineHeight=21.sp)
                        }
                    } else if(error.isNotBlank())item {
                        Note(error)
                        TextButton({retry++}){Text("重试下载")}
                    } else item {LinearProgressIndicator(Modifier.fillMaxWidth())}
                }
                Button({
                    if(imported)confirm=true else card?.let(::save)
                },Modifier.fillMaxWidth(),enabled=card!=null && !vm.busy){
                    Text(when {
                        imported -> "已导入 · 再导入一份"
                        preview!=null -> "导入原文并编辑"
                        else -> "导入并编辑"
                    })
                }
            }
        }
    }
    if(confirm)Confirm("再次导入？","将新建一张角色卡，保留已有角色和全部对话。",{confirm=false}){
        card?.let(::save)
    }
}
