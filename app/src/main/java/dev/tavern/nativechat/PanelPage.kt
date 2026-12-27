package dev.tavern.nativechat

import android.annotation.SuppressLint
import android.content.Context
import androidx.core.net.toUri
import android.webkit.*
import android.view.ViewGroup.LayoutParams
import androidx.core.view.doOnLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import java.io.ByteArrayInputStream

private const val PANEL_ORIGIN="https://appassets.androidplatform.net"
internal const val PANEL_URL="$PANEL_ORIGIN/assets/panel.html"

// The picker stays native. Each explicitly opened script gets a new offline WebView.
internal class PanelClient(private val session:PanelSession,private val payload:String,
    private val document:String=session.html,private val report:(String)->Unit):WebViewClient() {
    private var port:WebMessagePort?=null
    private var released=false
    private var failed=false
    fun release() {
        released=true
        session.cancelPending()
        port?.close()
        port=null
    }

    // WebView also intercepts data: loads. Serve the bundled page at one fixed origin
    // so the initial navigation, document response and message target always agree.
    private fun isDocument(request:WebResourceRequest)=request.isForMainFrame &&
        request.method=="GET" && request.url.toString()==PANEL_URL

    override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest)=!isDocument(request)

    override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest):WebResourceResponse? {
        if(isDocument(request))return WebResourceResponse("text/html","UTF-8",200,"OK",
            mapOf("Cache-Control" to "no-store","X-Content-Type-Options" to "nosniff",
                "Referrer-Policy" to "no-referrer","X-Frame-Options" to "DENY"),
            document.byteInputStream())
        if(!request.isForMainFrame && request.url.scheme=="data" && request.url.toString().startsWith("data:image/"))return null
        return WebResourceResponse("text/plain","UTF-8",403,"Blocked",emptyMap(),ByteArrayInputStream(byteArrayOf()))
    }

    private fun fail() {
        if(released || failed)return
        failed=true
        report("error")
    }
    override fun onReceivedError(view:WebView,request:WebResourceRequest,error:WebResourceError) {
        if(request.isForMainFrame)fail()
    }
    override fun onReceivedHttpError(view:WebView,request:WebResourceRequest,response:WebResourceResponse) {
        if(request.isForMainFrame)fail()
    }
    override fun onPageFinished(view:WebView,url:String?) {
        if(released || failed || port!=null || url!=PANEL_URL)return
        val channel=view.createWebMessageChannel()
        port=channel[0]
        channel[0].setWebMessageCallback(object:WebMessagePort.WebMessageCallback(){
            override fun onMessage(port:WebMessagePort,message:WebMessage) {
                if(released || failed)return
                val text=message.data ?: return
                when {
                    text=="editing" -> session.changing()
                    text.startsWith("draft:") -> session.receive(text.substring(6))
                    text in setOf("starting","visible","empty","scriptError","saveError") -> report(text)
                }
            }
        })
        view.postWebMessage(WebMessage(payload,arrayOf(channel[1])),PANEL_ORIGIN.toUri())
    }

    override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean {
        fail()
        return true
    }
}

@SuppressLint("SetJavaScriptEnabled")
internal fun createPanelWebView(context:Context,client:PanelClient)=WebView(context).apply {
    // A wrapping WebView can calculate vh as zero when all panel content is fixed.
    layoutParams=LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT)
    settings.apply {
        javaScriptEnabled=true
        allowFileAccess=false
        allowContentAccess=false
        blockNetworkLoads=true
        mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
        javaScriptCanOpenWindowsAutomatically=false
        cacheMode=WebSettings.LOAD_NO_CACHE
    }
    isSaveEnabled=false
    webViewClient=client
    webChromeClient=WebChromeClient()
    doOnLayout { loadUrl(PANEL_URL) }
}

private data class PanelSwitch(val id:String,val name:String,val enabled:Boolean)
private fun switches(p:JSONObject):List<PanelSwitch>{
    val byId=p.list("prompts").associateBy{it.str("identifier")}
    return Presets.entries(p).mapNotNull {entry->
        val id=entry.str("identifier")
        val prompt=byId[id] ?: return@mapNotNull null
        PanelSwitch(id,prompt.str("name").ifBlank{id},entry.optBoolean("enabled",true))
    }
}

@Composable fun PanelPage(vm:Tavern) {
    val session=vm.panel ?: return
    var ask by remember {mutableStateOf(false)}
    var selected by remember {mutableIntStateOf(-1)}
    val meow=remember(session){BundledPreset.isMeow(session.source)}
    var group by remember {mutableStateOf("文风")}
    var query by remember {mutableStateOf("")}
    val listState=rememberLazyListState()
    fun back(){
        if(vm.busy)return
        if(selected>=0){if(!session.waiting)selected=-1;return}
        if(session.dirty)ask=true else vm.back()
    }
    BackHandler { back() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
            Action(Icons.AutoMirrored.Rounded.ArrowBack,"返回",!vm.busy && !session.waiting){back()}
            Column(Modifier.weight(1f)) {
                Text("预设设置",fontWeight=FontWeight.Bold,fontSize=18.sp)
                val subtitle=when{
                    vm.busy || session.waiting -> "正在更新…"
                    session.dirty -> "有未保存的更改"
                    else -> session.scriptNames.getOrNull(selected) ?: session.source.str("name")
                }
                val scope=if(vm.role.current().has("sessionPreset"))"仅本会话" else "全局默认"
                Text("$scope · $subtitle",color=Muted,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            if(selected>=0)TextButton({back()},enabled=!vm.busy && !session.waiting){Text("列表")}
            TextButton(vm::savePanel,enabled=session.dirty && !session.waiting && !vm.busy){Text("保存")}
        }
        if(meow) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=12.dp),
                horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                for(label in listOf("文风","角色","输出","其他","全部提示词")) {
                    FilterChip(group==label,{group=label},label={Text(label,fontSize=14.sp)})
                }
            }
        }
        if(meow && group!="全部提示词") {
            key(group){MeowPanel(vm,session,group)}
        }else if(selected>=0) {
            key(selected){ScriptView(session,selected){selected=-1}}
        }else{
            val rows by produceState<List<PanelSwitch>?>(null,session.draft){
                value=withContext(Dispatchers.Default){switches(session.snapshot().getJSONObject("preset"))}
            }
            val shown=remember(rows,query){rows?.filter{it.name.contains(query.trim(),true)}.orEmpty()}
            LazyColumn(state=listState,contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if(session.scriptNames.isNotEmpty())item {
                    Section("酒馆助手面板") {
                        Note("只打开可信的内嵌脚本。面板仅使用本预设的提示词和变量，无法联网。")
                        session.scriptNames.forEachIndexed {i,title->
                            Text(title,fontWeight=FontWeight.Medium)
                            Button({selected=i},Modifier.fillMaxWidth(),enabled=!vm.busy){Text("打开面板")}
                        }
                    }
                }
                item {
                    Text("提示词开关",fontWeight=FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    SearchField(query,"搜索条目"){query=it}
                    if(rows==null)LinearProgressIndicator(Modifier.fillMaxWidth())
                    else if(shown.isEmpty())Note("没有匹配的提示词")
                }
                items(shown){row->
                    Surface(shape=Rounded,color=Panel){
                        Box(Modifier.padding(horizontal=14.dp,vertical=5.dp)){
                            Toggle(row.name,row.enabled,!vm.busy){on->vm.togglePanel(row.id,on)}
                        }
                    }
                }
            }
        }
    }
    if(ask)AlertDialog(onDismissRequest={ask=false},title={Text("还有更改未保存")},
        text={Text("退出后，未保存的面板调整将丢失。")},
        confirmButton={TextButton({ask=false}){Text("继续编辑")}},
        dismissButton={TextButton({ask=false;vm.back()}){Text("放弃更改")}})
}

@Composable private fun ScriptView(session:PanelSession,index:Int,leave:()->Unit){
    var attempt by remember {mutableIntStateOf(0)}
    key(attempt) {
        var state by remember {mutableStateOf("loading")}
        val payload by produceState<String?>(null){
            value=withContext(Dispatchers.Default){session.payload(index)}
        }
        val content=payload
        val unavailable=remember{WebView.getCurrentWebViewPackage()==null}
        val failure=when{
            unavailable -> "未找到可用的 Android 系统 WebView。"
            state=="error" -> "内置面板页面加载失败。"
            state=="timeout" -> "面板启动超时，暂未收到控件就绪信号。"
            state=="scriptError" -> "面板脚本启动失败，可能需要其他酒馆扩展。"
            state=="empty" -> "脚本没有显示可用控件。可以返回列表直接修改提示词。"
            state=="saveError" -> "无法读取面板修改，请返回列表重试。"
            else -> null
        }
        LaunchedEffect(content){
            if(content!=null){
                delay(12000)
                if(state=="loading" || state=="starting")state="timeout"
            }
        }
        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
            if(failure!=null){
                Column(Modifier.padding(24.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                    Text(failure)
                    Button(leave,Modifier.fillMaxWidth()){Text("返回提示词列表")}
                    if(!unavailable)OutlinedButton({attempt++},Modifier.fillMaxWidth()){Text("重新打开面板")}
                }
            }else{
                if(content!=null){
                    val colors=MaterialTheme.colorScheme
                    val dark=LocalDark.current
                    val client=remember{PanelClient(session,content,panelDocument(session.html,colors,dark)){state=it}}
                    AndroidView(
                        modifier=Modifier.fillMaxSize(),
                        factory={context->createPanelWebView(context,client).apply{setBackgroundColor(colors.background.toArgb())}},
                        onRelease={view->client.release();view.destroy()}
                    )
                }
                if(state!="visible"){
                    Surface(color=Paper,modifier=Modifier.fillMaxSize()){
                        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                            CircularProgressIndicator()
                            Spacer(Modifier.height(14.dp))
                            Note(if(state=="starting")"正在展开面板…" else "正在打开面板…")
                        }
                    }
                }
            }
        }
    }
}

