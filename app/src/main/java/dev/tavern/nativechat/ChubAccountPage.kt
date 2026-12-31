package dev.tavern.nativechat

import android.annotation.SuppressLint
import android.view.ViewGroup.LayoutParams
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

// Sign-in runs entirely on Chub. No form inspection, JS bridge or session export.
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ChubAccountPage(accountVisible:Boolean,close:()->Unit) {
    val context=LocalContext.current
    val start=if(accountVisible)Chub.origin else Chub.login
    var attempt by remember { mutableIntStateOf(0) }
    val web=remember(attempt) { runCatching { WebView(context) }.getOrNull() }
    var host by remember(attempt) { mutableStateOf("chat.chub.ai") }
    var error by remember(attempt) { mutableStateOf(if(web==null)"系统 WebView 不可用，请更新后再试。" else "") }
    var hint by remember(attempt) { mutableStateOf("") }
    var loading by remember(attempt) { mutableStateOf(web!=null) }

    fun assetFailed(request:WebResourceRequest) {
        val url=request.url
        if(Chub.accountHost(url.toString())==null)return
        when(url.lastPathSegment?.substringAfterLast('.')?.lowercase()) {
            "js","mjs","css" -> hint="Chub 的部分网页资源加载失败。如果页面空白，请点右上角刷新。"
        }
    }

    fun back() {
        if(web!=null && error.isEmpty() && web.canGoBack())web.goBack() else close()
    }
    BackHandler { back() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically) {
            Action(Icons.AutoMirrored.Rounded.ArrowBack,"返回",click=::back)
            Column(Modifier.weight(1f)) {
                Text("Chub 账号",fontSize=18.sp,fontWeight=FontWeight.Bold)
                Note(host)
            }
            Action(I.Home,"Chub 首页",web!=null && error.isEmpty()){web?.loadUrl(Chub.origin)}
            Action(I.Refresh,"重新加载登录页"){attempt++}
            TextButton(close){Text("完成")}
        }
        if(loading && error.isEmpty())LinearProgressIndicator(Modifier.fillMaxWidth())
        else HorizontalDivider()
        if(web==null || error.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().weight(1f).padding(24.dp),verticalArrangement=Arrangement.Center,
                horizontalAlignment=Alignment.CenterHorizontally) {
                Text(error)
                TextButton({attempt++}){Text("重试")}
            }
        } else key(web) {
            Column(Modifier.padding(horizontal=16.dp,vertical=8.dp)) {
                Note(hint.ifEmpty {
                    if(accountVisible)"请在 Chub 账号设置中调整内容偏好。网站保存后，点「完成」刷新角色库。"
                    else "请在官网使用用户名或邮箱登录。登录后点「完成」，角色库会跟随账号的内容设置。"
                })
            }
            AndroidView(modifier=Modifier.fillMaxWidth().weight(1f),factory={
                web.apply {
                    // A wrapping WebView can give Chub's full-height root a zero CSS viewport.
                    layoutParams=LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT)
                    isSaveEnabled=false
                    settings.apply {
                        javaScriptEnabled=true
                        domStorageEnabled=true
                        useWideViewPort=true
                        loadWithOverviewMode=true
                        if(attempt>0)cacheMode=WebSettings.LOAD_NO_CACHE
                        allowFileAccess=false
                        allowContentAccess=false
                        javaScriptCanOpenWindowsAutomatically=false
                        mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    }
                    webViewClient=object:WebViewClient() {
                        override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest):Boolean {
                            if(!request.isForMainFrame)return false
                            if(Chub.accountHost(request.url.toString())!=null)return false
                            hint="内置登录页仅支持 Chub 官网，请使用用户名或邮箱登录。"
                            return true
                        }
                        override fun onPageStarted(view:WebView,url:String,icon:android.graphics.Bitmap?) {
                            val site=Chub.accountHost(url)
                            if(site==null) {
                                view.stopLoading()
                                error="已停止加载非 Chub 页面，请返回官网重试。"
                                return
                            }
                            host=site
                            hint=""
                            loading=true
                        }
                        override fun onPageFinished(view:WebView,url:String) {
                            view.settings.cacheMode=WebSettings.LOAD_DEFAULT
                            loading=false
                        }
                        override fun onReceivedError(view:WebView,request:WebResourceRequest,failure:WebResourceError) {
                            if(request.isForMainFrame)error="无法连接 Chub，请检查网络后重试。"
                            else assetFailed(request)
                        }
                        override fun onReceivedHttpError(view:WebView,request:WebResourceRequest,response:WebResourceResponse) {
                            if(request.isForMainFrame)error="Chub 返回 HTTP ${response.statusCode}，请稍后重试。"
                            else assetFailed(request)
                        }
                        override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean {
                            error="登录页已停止运行，请重新打开。"
                            return true
                        }
                    }
                    loadUrl(start)
                }
            },onRelease={it.destroy()})
        }
    }
}
