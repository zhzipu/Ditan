package dev.tavern.nativechat

import android.annotation.SuppressLint
import android.net.Uri
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.webkit.*
import androidx.core.net.toUri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject

private fun isCatalog(url:Uri)=Chub.accountHost(url.toString())=="chat.chub.ai" &&
    url.path?.trimEnd('/')=="/characters"

/** Use the system renderer for the site's public client-rendered list. Dispose it after parsing. */
@SuppressLint("SetJavaScriptEnabled","ClickableViewAccessibility")
@Composable
internal fun ChubReader(query:ChubQuery,finish:(ChubResults?,String)->Unit) {
    val context=LocalContext.current
    val view=remember { runCatching { WebView(context) }.getOrNull() }
    if(view==null) {
        LaunchedEffect(Unit){finish(null,"系统 WebView 不可用，请更新后重试。")}
        return
    }
    var active by remember { mutableStateOf(true) }
    fun complete(result:ChubResults?,message:String="") {
        if(active) {
            active=false
            finish(result,message)
        }
    }
    val denied="Chub 限制了本次访问。可打开官网查看，或粘贴公开角色链接。"
    val failed=if(query.tagDirectory)"无法读取标签，请重试或手动添加。" else "无法读取公开角色列表，请检查网络或前往官网查看。"
    DisposableEffect(view) {
        val read=object:Runnable {
            var emptyReads=0
            override fun run() {
                if(!active || !isCatalog(view.url.orEmpty().toUri()))return
                view.evaluateJavascript(Chub.extract) { raw ->
                    if(!active)return@evaluateJavascript
                    val json=runCatching { JSONObject(raw) }.getOrNull()
                    if(json!=null) {
                        if(json.optBoolean("denied"))return@evaluateJavascript complete(null,denied)
                        val result=Chub.results(json)
                        if(if(query.tagDirectory)result.topics.isNotEmpty() else result.rows.isNotEmpty())
                            return@evaluateJavascript complete(result)
                        // Some pages mount the empty component before the list request finishes.
                        val badCards=!query.tagDirectory && json.list("cards").isNotEmpty()
                        emptyReads=if(json.optBoolean("empty") || badCards)emptyReads+1 else 0
                        if(emptyReads>=4) {
                            if(badCards)
                                return@evaluateJavascript complete(null,"网站卡片格式已变化，请打开官网查看。")
                            return@evaluateJavascript complete(result)
                        }
                    }
                    view.postDelayed(this,600)
                }
            }
        }
        val timeout=Runnable { complete(null,failed) }
        view.apply {
            layoutParams=LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT)
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            isSaveEnabled=false
            isFocusable=false
            setOnTouchListener { _,_->true }
            settings.apply {
                javaScriptEnabled=true
                domStorageEnabled=true
                allowFileAccess=false
                allowContentAccess=false
                blockNetworkImage=true
                mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                mediaPlaybackRequiresUserGesture=true
            }
            webViewClient=object:WebViewClient(){
                override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest):Boolean {
                    if(!request.isForMainFrame || isCatalog(request.url))return false
                    complete(null,"请点右上角的登录按钮，在 Chub 官网完成登录或验证。")
                    return true
                }
                override fun onReceivedError(view:WebView,request:WebResourceRequest,error:WebResourceError) {
                    if(request.isForMainFrame)complete(null,failed)
                }
                override fun onReceivedHttpError(view:WebView,request:WebResourceRequest,response:WebResourceResponse) {
                    if(request.isForMainFrame)complete(null,if(response.statusCode in listOf(401,403,429))denied
                        else "Chub 返回 HTTP ${response.statusCode}，请稍后重试。")
                }
                override fun onPageFinished(view:WebView,url:String) {
                    if(active && isCatalog(url.toUri())) {
                        view.removeCallbacks(read)
                        view.postDelayed(read,450)
                    }
                }
                override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean {
                    complete(null,failed)
                    return true
                }
            }
            postDelayed(timeout,30000)
            loadUrl(query.url)
        }
        onDispose {
            active=false
            view.removeCallbacks(read)
            view.removeCallbacks(timeout)
        }
    }
    AndroidView(factory={view},modifier=Modifier.fillMaxSize().alpha(0f),onRelease={it.destroy()})
}
