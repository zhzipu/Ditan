package dev.tavern.nativechat

import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil3.SingletonImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

val Pine @Composable get() = MaterialTheme.colorScheme.primary
val Ink @Composable get() = MaterialTheme.colorScheme.onSurface
val Muted @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
val Mist @Composable get() = MaterialTheme.colorScheme.primaryContainer
val Paper @Composable get() = MaterialTheme.colorScheme.background
val Panel @Composable get() = MaterialTheme.colorScheme.surface
val Copper @Composable get() = MaterialTheme.colorScheme.tertiary
val Rounded = RoundedCornerShape(20.dp)
val I = Icons.Rounded

class MainActivity: ComponentActivity() {
    private val vm by viewModels<Tavern>()
    override fun onStart() {
        super.onStart()
        vm.updates.check(startup=true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SingletonImageLoader.setSafe { context -> chatImageLoader(context) }
        enableEdgeToEdge()
        setContent {
            TavernTheme {
                Root(vm)
            }
        }
    }
}

val LocalPickFile=staticCompositionLocalOf<(String)->Unit>{error("未初始化文件选择器")}
val LocalSaveFile=staticCompositionLocalOf<(String)->Unit>{error("未初始化导出")}
@Composable fun Root(vm:Tavern) {
    val appearance=LocalAppearance.current
    val openBackup=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){
        if(it!=null)vm.inspectBackup(it)
    }
    val saveBackup=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){
        if(it!=null)vm.exportBackup(it,appearance)
    }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm.notice) {
        if (vm.notice.isNotEmpty()) {
            val msg = vm.notice
            snack.showSnackbar(msg, duration=SnackbarDuration.Short)
            if (vm.notice == msg) vm.notice = ""
        }
    }
    var kind by rememberSaveable { mutableStateOf("role") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) vm.importFile(it,kind)
    }
    val pick:(String)->Unit = {
        if(it=="backup")openBackup.launch(arrayOf("*/*"))
        else {kind=it; picker.launch(arrayOf(if(it=="avatar") "image/*" else "*/*"))}
    }
    val saveDialog=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        if(it!=null) vm.export(it)
    }
    val save:(String)->Unit=save@{ type ->
        if(type=="backup"){
            saveBackup.launch("地摊备份-"+java.text.SimpleDateFormat("yyyyMMdd-HHmmss",java.util.Locale.ROOT).format(java.util.Date())+".zip")
            return@save
        }
        vm.exportKind=type
        val title=when(type) {
            "preset","prompts","bias","presetRules" -> vm.currentPreset!!.str("name")
            "world" -> vm.book().optJSONObject(if(vm.bookId.isEmpty())"worldMeta" else "meta")?.str("name")?.ifBlank{vm.role.name()} ?: vm.role.name()
            else -> vm.role.name()
        }
        saveDialog.launch(title.replace('/','_').take(60)+"-"+type+if(type=="chat")".jsonl" else ".json")
    }
    BackHandler(vm.screen != Screen.Library) { if (!vm.busy) vm.back() }
    CompositionLocalProvider(LocalPickFile provides pick,LocalSaveFile provides save,LocalContentColor provides Ink) {
    Box(Modifier.fillMaxSize().background(Paper).safeDrawingPadding().imePadding().widthIn(max=780.dp)) {
        if (vm.ready) key(vm.screen) {
            when(vm.screen) {
                Screen.Library -> Library(vm,pick)
                Screen.Chub -> ChubPage(vm)
                Screen.Chat -> Chat(vm)
                Screen.Plugins -> Plugins(vm,pick)
                Screen.Model -> key(vm.restoredVersion){Settings(vm)}
                Screen.Profile -> key(if(vm.creatingRole)null else vm.role.str("id")) { Profile(vm) }
                Screen.History -> History(vm)
                Screen.Preview -> Preview(vm)
                Screen.Preset -> PresetPage(vm)
                Screen.WebPanel -> PanelPage(vm)
            }
        } else if (!vm.busy) Text("无法打开本地记录，请保留应用数据并重新启动。",Modifier.padding(24.dp))
        UpdateDialog(vm)
        vm.pendingBackup?.let { BackupChoices(vm,it,vm::cancelRestore) }
        if (vm.busy && !vm.generating) LinearProgressIndicator(Modifier.fillMaxWidth())
        val hasBottomAction=vm.screen==Screen.Chat || (vm.screen==Screen.Profile && !vm.creatingRole)
        SnackbarHost(snack,Modifier.align(Alignment.BottomCenter).padding(bottom=if(hasBottomAction)86.dp else 0.dp))
    }
    }
}

@Composable fun Action(icon:ImageVector,label:String,enabled:Boolean=true,click:()->Unit) {
    IconButton(onClick=click,enabled=enabled) { Icon(icon,label) }
}

@Composable fun Heading(vm:Tavern,title:String,sub:String="",onBack:()->Unit=vm::back,actions:@Composable RowScope.()->Unit={}) {
    Row(Modifier.fillMaxWidth().padding(8.dp,10.dp), verticalAlignment=Alignment.CenterVertically) {
        Action(Icons.AutoMirrored.Rounded.ArrowBack,"返回",!vm.busy,onBack)
        Column(Modifier.weight(1f)) {
            Text(title,fontWeight=FontWeight.Bold,fontSize=20.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            if (sub.isNotBlank()) Text(sub,color=Muted,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        actions()
    }
}

@Composable fun Portrait(vm:Tavern,role:JSONObject,size:Int=58) {
    val id = role.str("id")
    val bitmap by key(id) { produceState<ImageBitmap?>(null,id,vm.avatarVersion) {
        value=withContext(Dispatchers.IO) { vm.avatar(id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path)?.asImageBitmap() } }
    } }
    Box(Modifier.size(size.dp).clip(CircleShape).background(Mist),contentAlignment=Alignment.Center) {
        if (bitmap != null) Image(bitmap!!,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        else Text(role.name().trim().let{it.substring(0,it.offsetByCodePoints(0,if(it.isEmpty())0 else 1))},color=Pine,fontWeight=FontWeight.SemiBold,fontSize=(size*0.41f).sp)
    }
}

private val markup = Regex("""(?i)<(?:!doctype|html|head|script|style|iframe|div|body)\b|```(?:html|js|css)""")
fun JSONObject.snippet(bodyOnly:Boolean=false):String {
    val rows=getJSONArray("messages")
    val last=rows.optJSONObject(rows.length()-1)
    val raw=last?.str("content").orEmpty()
    val text=(if(bodyOnly && last?.str("role")=="assistant")ReplyBody.extract(raw) else raw).take(140)
    return text.substringBeforeMarkup().replace('\n',' ').trim().ifBlank {
        if (rows.length()==0) "开始新对话" else "查看对话"
    }
}
fun String.substringBeforeMarkup() = take(markup.find(this)?.range?.first ?: length)

fun buttons(s:JSONObject):List<String> {
    val rows = s.optJSONObject("button")?.list("buttons") ?: s.list("buttons")
    return rows.filter { it.optBoolean("visible",true) }.map { it.str("name") }.filter { it.isNotBlank() }
}




