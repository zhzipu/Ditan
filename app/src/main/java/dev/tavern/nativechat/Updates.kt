package dev.tavern.nativechat

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.core.content.edit
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class ReleaseInfo(val version:String, val notes:String, val url:String?, val bytes:Long) {
    fun newerThan(current:String):Boolean {
        val local=parts(current.substringBefore('-'))
        val published=parts(version)
        for (i in 0..2) if(published[i]!=local[i])return published[i]>local[i]
        return false
    }
    companion object {
        private const val project="zhzipu/Ditan"
        const val repository="https://github.com/$project"
        const val endpoint="https://api.github.com/repos/$project/releases/latest"
        private fun parts(s:String):List<Int> {
            require(Regex("""\d{1,8}\.\d{1,8}\.\d{1,8}""").matches(s))
            return s.split('.').map(String::toInt)
        }
        fun parse(json:JSONObject):ReleaseInfo {
            require(!json.optBoolean("draft") && !json.optBoolean("prerelease"))
            val tag=json.getString("tag_name")
            val version=tag.removePrefix("v")
            parts(version)
            val url="$repository/releases/download/$tag/Ditan-$version.apk"
            val apk=json.list("assets").firstOrNull { it.str("browser_download_url")==url && it.str("state")=="uploaded" }
            return ReleaseInfo(version,json.str("body").take(5000),apk?.str("browser_download_url"),apk?.optLong("size")?:0)
        }
        fun fetch(client:OkHttpClient):ReleaseInfo {
            val req=Request.Builder().url(endpoint).header("Accept","application/vnd.github+json")
                .header("User-Agent","Ditan-Android").build()
            client.newCall(req).execute().use { response ->
                when(response.code) {
                    403,429 -> error("GitHub 暂时限制了请求，请稍后重试")
                    404 -> error("暂时没有可用的正式版")
                }
                if(!response.isSuccessful) throw IOException()
                val source=requireNotNull(response.body).source()
                require(!source.request(1024*1024L))
                return parse(JSONObject(source.readUtf8()))
            }
        }
    }
}

internal class UpdateChecker(context:Context,private val scope:CoroutineScope,
    private val fetch:suspend ()->ReleaseInfo={
        withContext(Dispatchers.IO) {
            ReleaseInfo.fetch(Model.client.newBuilder().callTimeout(20,TimeUnit.SECONDS).build())
        }
    }) {
    private val prefs=context.getSharedPreferences("updates",Context.MODE_PRIVATE)
    var automatic by mutableStateOf(prefs.getBoolean("auto",true))
        private set
    var checking by mutableStateOf(false)
        private set
    var result by mutableStateOf<ReleaseInfo?>(null)
    var error by mutableStateOf("")
    var status by mutableStateOf("")
        private set
    // Only suppress rapid foreground transitions in the same activity's ViewModel.
    // A new launch must never inherit yesterday's failed request or stale version.
    private var lastSuccess:Long?=null
    private var manual=false
    fun setAuto(on:Boolean) {
        if(automatic==on)return
        automatic=on
        prefs.edit { putBoolean("auto",on) }
        if(on)lastSuccess=null
    }
    fun check(startup:Boolean=false) {
        if(startup && (!automatic || result!=null || error.isNotEmpty()))return
        if (checking) { if(!startup)manual=true; return }
        val previous=lastSuccess
        if(startup && previous!=null && SystemClock.elapsedRealtime()-previous in 0 until TimeUnit.MINUTES.toMillis(5))return
        manual=!startup
        checking=true
        result=null
        error=""
        val kind=if(startup)"自动检查" else "手动检查"
        status=if(startup)"正在自动检查更新…" else "正在检查更新…"
        fun report(message:String) {
            val time=SimpleDateFormat("MM-dd HH:mm",Locale.getDefault()).format(Date())
            status="$time · $kind · $message"
        }
        scope.launch {
            try {
                val release=fetch()
                val newer=release.newerThan(BuildConfig.VERSION_NAME)
                lastSuccess=SystemClock.elapsedRealtime()
                report(if(newer)"发现新版本 ${release.version}" else "已是最新版本")
                if(manual || (automatic && newer))result=release
            } catch (e:CancellationException) { throw e }
            catch(e:Exception) {
                lastSuccess=null
                val message=if(e is IllegalStateException) e.message.orEmpty().ifBlank{"版本信息异常"}
                    else "无法获取 GitHub 正式版信息，请检查网络后重试"
                report("失败，$message")
                if(manual)error=message
            } finally { checking=false }
        }
    }
}

@Composable internal fun UpdateDialog(vm:Tavern) {
    val updates=vm.updates
    val release=updates.result
    val context=LocalContext.current
    val newer=release?.newerThan(BuildConfig.VERSION_NAME)==true
    val dismiss={updates.result=null;updates.error=""}
    if(release==null && updates.error.isEmpty())return
    AlertDialog(onDismissRequest=dismiss,
        title={Text(when { release==null -> "检查更新失败"; newer -> "发现新版本";else -> "已是最新版本" })},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text("当前版本  "+BuildConfig.VERSION_NAME)
                if(release==null) Text(updates.error)
                else {
                    Text("最新正式版  "+release.version,color=Pine)
                    if(newer && release.bytes>0)Note("安装包大小  %.1f MB".format(release.bytes/1048576.0))
                    if (newer && BuildConfig.DEBUG) Text("当前为开发版。正式版会单独安装，不会覆盖开发版。可先备份，再在正式版中恢复。")
                    if(newer && release.url==null) Note("此版本暂未提供通用 APK。")
                    if(release.notes.isNotBlank()) {
                        HorizontalDivider()
                        Text(release.notes.replace(Regex("(?m)^#{1,6} +"),"").replace("**","")
                            .replace(Regex("""\[([^\]]+)]\(https://[^)]+\)"""),"$1").replace("`",""),
                            fontSize=14.sp,lineHeight=21.sp)
                    }
                }
            }
        },confirmButton={
            when {
                release==null -> TextButton({dismiss();updates.check()}) {Text("重试")}
                newer && release.url!=null -> TextButton({
                    runCatching {
                        val request=DownloadManager.Request(release.url.toUri())
                            .setTitle("地摊 "+release.version)
                            .setMimeType("application/vnd.android.package-archive")
                            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        if(Build.VERSION.SDK_INT>=29)request.setDestinationInExternalPublicDir(
                            Environment.DIRECTORY_DOWNLOADS,"Ditan-"+release.version+".apk")
                        context.getSystemService(DownloadManager::class.java).enqueue(request)
                    }.onSuccess {vm.notice="已提交系统下载，请在通知中查看进度"}
                        .onFailure {vm.notice="系统下载不可用，请稍后重试"}
                    dismiss()
                }){Text("下载 APK")}
                else -> TextButton(dismiss){Text("知道了")}
            }
        },dismissButton={if(newer || release==null) TextButton(dismiss){Text("关闭")}})
}

@Composable internal fun GeneralSettings(vm:Tavern,openThemes:()->Unit,openBackup:()->Unit) {
    val updates=vm.updates
    var about by remember { mutableStateOf(false) }
    if(about)AboutDialog { about=false }
    Surface(shape=Rounded,color=Panel) {
        Column {
            AppearanceRow(openThemes)
            HorizontalDivider(Modifier.padding(horizontal=16.dp),color=MaterialTheme.colorScheme.outlineVariant)
            Surface(onClick=openBackup,enabled=!vm.busy,color=Panel) {
                Row(Modifier.fillMaxWidth().padding(16.dp,13.dp),verticalAlignment=Alignment.CenterVertically) {
                    Icon(I.Backup,null,tint=Pine)
                    Text("备份与恢复",Modifier.weight(1f).padding(start=10.dp))
                    Icon(I.ChevronRight,null,tint=Muted)
                }
            }
            HorizontalDivider(Modifier.padding(horizontal=16.dp),color=MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.padding(horizontal=16.dp).padding(bottom=6.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Icon(I.SystemUpdate,null,tint=Pine)
                    Text("版本 "+BuildConfig.VERSION_NAME,Modifier.weight(1f).padding(start=10.dp),fontSize=14.sp)
                    TextButton({updates.check()},enabled=!updates.checking){Text(if(updates.checking)"检查中…" else "检查更新")}
                }
                Toggle("启动时检查更新",updates.automatic) { enabled->
                    updates.setAuto(enabled)
                    if(enabled)updates.check(startup=true)
                }
                if(updates.status.isNotEmpty())Note(updates.status)
            }
            HorizontalDivider(Modifier.padding(horizontal=16.dp),color=MaterialTheme.colorScheme.outlineVariant)
            Surface(onClick={about=true},color=Panel) {
                Row(Modifier.fillMaxWidth().padding(16.dp,13.dp),verticalAlignment=Alignment.CenterVertically) {
                    Icon(I.Info,null,tint=Pine)
                    Text("关于",Modifier.weight(1f).padding(start=10.dp))
                    Icon(I.ChevronRight,null,tint=Muted)
                }
            }
        }
    }
}

@Composable private fun AboutDialog(close:()->Unit) {
    val context=LocalContext.current
    val links=LocalUriHandler.current
    var copied by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var showLicense by remember { mutableStateOf(false) }
    if(showLicense) {
        val license=remember { context.assets.open("licenses/Ditan.txt").bufferedReader().use { it.readText() } }
        AlertDialog(onDismissRequest={showLicense=false},title={Text("项目许可证")},
            text={
                SelectionContainer {
                    Text(license,Modifier.verticalScroll(rememberScrollState()),style=MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton={TextButton({showLicense=false}){Text("返回")}})
        return
    }
    AlertDialog(onDismissRequest=close,title={Text("关于"+stringResource(R.string.app_name))},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("版本 "+BuildConfig.VERSION_NAME,color=Muted)
                Text("在 Android 上导入角色卡，连接自己的模型服务，开始角色对话。")
                Surface(onClick={
                    try { links.openUri(ReleaseInfo.repository) }
                    catch(_:IllegalArgumentException) { failed=true }
                },shape=Rounded,color=Mist) {
                    Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text("GitHub 项目主页",Modifier.weight(1f),color=Pine)
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew,null,Modifier.size(18.dp),tint=Pine)
                        }
                        Text(ReleaseInfo.repository,fontSize=14.sp)
                    }
                }
                if(failed)Note("无法打开浏览器，请复制链接后访问。")
                Surface(onClick={showLicense=true},color=MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                        Text("项目许可证",Modifier.weight(1f))
                        Text("MITNC-1.1",color=Pine,style=MaterialTheme.typography.labelLarge)
                        Icon(I.ChevronRight,null,tint=Muted)
                    }
                }
            }
        },
        dismissButton={TextButton({
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("GitHub",ReleaseInfo.repository))
            copied=true
        }){Text(if(copied)"已复制" else "复制链接")}},
        confirmButton={TextButton(close){Text("关闭")}})
}
