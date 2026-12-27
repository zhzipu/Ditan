package dev.tavern.nativechat

import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.content.edit

internal enum class NightMode(val label: String) {
    SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色");

    fun isDark(systemDark: Boolean) = this == DARK || (this == SYSTEM && systemDark)
}

internal enum class Palette(val label: String, light: Long, dark: Long) {
    PINE("松青", 0xff14685b, 0xff9fdac9),
    MOSS("苔绿", 0xff49631f, 0xffbedc8c),
    LAGOON("湖蓝", 0xff006479, 0xff79d7eb),
    OCEAN("海蓝", 0xff2358a3, 0xff9ec6ff),
    IRIS("鸢尾", 0xff5047a6, 0xffbcb5ff),
    LILAC("藤紫", 0xff78429b, 0xffd7acfa),
    ROSE("玫瑰", 0xff993b72, 0xffffabd9),
    BERRY("莓红", 0xffa33446, 0xffffaeb6),
    SUNSET("落霞", 0xffa0441e, 0xffffb292),
    AMBER("琥珀", 0xff805608, 0xffffcf77),
    COCOA("可可", 0xff75503e, 0xffdfb8a1),
    GRAPHITE("石墨", 0xff4c5562, 0xffc2c9d3);

    val day = Color(light)
    val night = Color(dark)
    fun accent(dark: Boolean) = if (dark) night else day

    fun scheme(dark: Boolean): ColorScheme {
        val tone = accent(dark)
        fun tint(dayBase: Long, nightBase: Long, amount: Float) =
            tone.copy(alpha = amount).compositeOver(Color(if (dark) nightBase else dayBase))
        val base = if (dark) darkColorScheme() else lightColorScheme()
        val ink = tint(0xff191a1c, 0xfff4f5f6, .07f)
        val muted = tint(0xff55575c, 0xffbdc0c5, .10f)
        val paper = tint(0xfffdfdfc, 0xff0e1013, .035f)
        val panel = if (dark) tint(0xffffffff, 0xff15171b, .055f) else Color.White
        val bubble = tint(0xffffffff, 0xff13161a, if (dark) .18f else .105f)
        val foreground = if (dark) tint(0xffffffff, 0xff0b0e12, .09f) else Color.White
        return base.copy(
            primary=tone, onPrimary=foreground, primaryContainer=bubble, onPrimaryContainer=ink,
            inversePrimary=accent(!dark), secondary=tone, onSecondary=foreground,
            secondaryContainer=bubble, onSecondaryContainer=ink, surfaceTint=tone,
            tertiary=if (dark) Color(0xffffc296) else Color(0xff8c491b),
            background=paper, onBackground=ink, surface=panel, onSurface=ink,
            surfaceVariant=tint(0xffe8eaed,0xff303237,.08f), onSurfaceVariant=muted,
            surfaceBright=tint(0xffffffff,0xff33353b,.04f), surfaceDim=tint(0xffe2e3e5,0xff101215,.04f),
            surfaceContainerLowest=if (dark) paper else panel, surfaceContainerLow=paper,
            surfaceContainer=tint(0xfff8f9fa,0xff191b20,.05f),
            surfaceContainerHigh=tint(0xfffcfcfc,0xff22242a,.04f),
            surfaceContainerHighest=tint(0xffeeeff1,0xff2b2e33,.055f),
            outline=tint(0xff878a90,0xff929599,.10f),
            outlineVariant=tint(0xffe4e6e9,0xff35383c,.075f),
            inverseSurface=if (dark) Color(0xffe9eaec) else Color(0xff25282b),
            inverseOnSurface=if (dark) Color(0xff161719) else Color.White
        )
    }
}

// Kept apart from model settings so a theme change never saves unfinished API fields.
@Stable
internal class Appearance(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    var mode by mutableStateOf(NightMode.entries.find { it.name == prefs.getString("mode",null) } ?: NightMode.SYSTEM)
        private set
    var palette by mutableStateOf(Palette.entries.find { it.name == prefs.getString("palette",null) } ?: Palette.PINE)
        private set
    var nativeCards by mutableStateOf(prefs.getBoolean("nativeCards",false))
        private set
    var readFromStart by mutableStateOf(prefs.getBoolean("readFromStart",true))
        private set

    fun enableReadFromStart(enabled:Boolean) {
        readFromStart=enabled
        prefs.edit { putBoolean("readFromStart",enabled) }
    }

    fun enableNativeCards(enabled:Boolean) {
        nativeCards=enabled
        prefs.edit { putBoolean("nativeCards",enabled) }
    }

    fun choose(newMode: NightMode = mode, newPalette: Palette = palette) {
        mode = newMode
        palette = newPalette
        prefs.edit { putString("mode",mode.name); putString("palette",palette.name) }
    }
}

internal val LocalAppearance = staticCompositionLocalOf<Appearance> { error("主题未初始化") }
internal val LocalDark = compositionLocalOf { false }

@Composable fun TavernTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val appearance = remember(context) { Appearance(context) }
    val dark = appearance.mode.isDark(isSystemInDarkTheme())
    val palette = appearance.palette
    val colors = remember(palette,dark) { palette.scheme(dark) }
    val activity = LocalActivity.current
    LaunchedEffect(activity,dark) {
        val window = activity?.window ?: return@LaunchedEffect
        WindowCompat.getInsetsController(window,window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    CompositionLocalProvider(LocalAppearance provides appearance, LocalDark provides dark) {
        MaterialTheme(colorScheme=colors, content=content)
    }
}

@Composable internal fun AppearanceRow(onClick: () -> Unit) {
    val prefs = LocalAppearance.current
    Surface(onClick=onClick, shape=Rounded, color=Panel) {
        Row(Modifier.fillMaxWidth().padding(16.dp,14.dp),verticalAlignment=Alignment.CenterVertically) {
            Icon(I.Palette,null,tint=Pine)
            Text("主题外观",Modifier.weight(1f).padding(start=10.dp),fontWeight=FontWeight.Medium)
            Text(prefs.palette.label + " · " + prefs.mode.label, color=Pine,fontSize=14.sp)
            Icon(I.ChevronRight,null,tint=Muted)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun AppearanceSheet(close: () -> Unit) {
    ModalBottomSheet(onDismissRequest=close,containerColor=Panel,
        sheetState=rememberBottomSheetState(SheetValue.Hidden,setOf(SheetValue.Hidden,SheetValue.Expanded))) {
        AppearanceOptions(close)
    }
}

@Composable internal fun AppearanceOptions(close: () -> Unit) {
    val prefs = LocalAppearance.current
    val dark = LocalDark.current
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=20.dp)
        .padding(bottom=20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("主题外观",Modifier.weight(1f),fontSize=21.sp,fontWeight=FontWeight.Bold,color=Ink)
            TextButton(onClick=close) { Text("完成") }
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            NightMode.entries.forEachIndexed { i, mode ->
                SegmentedButton(selected=prefs.mode==mode,onClick={prefs.choose(newMode=mode)},
                    shape=SegmentedButtonDefaults.itemShape(i,NightMode.entries.size), icon={}) {
                    Text(mode.label)
                }
            }
        }
        Column(Modifier.fillMaxWidth().clip(Rounded).background(Paper).padding(16.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text(chatText("*风铃响了。* “一起去看海吗？”"),color=Ink,fontSize=15.sp)
            Text("好，等我一下。",Modifier.align(Alignment.End).clip(Rounded).background(Mist)
                .padding(14.dp,9.dp),color=Ink,fontSize=15.sp)
        }
        Column(Modifier.selectableGroup(),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Palette.entries.chunked(4).forEach { group ->
                Row(Modifier.fillMaxWidth()) {
                    for (palette in group) {
                        val active = palette==prefs.palette
                        val color = palette.accent(dark)
                        Column(Modifier.weight(1f).clip(Rounded).selectable(
                            selected=active,role=Role.RadioButton,onClick={prefs.choose(newPalette=palette)}
                        ).padding(vertical=6.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                            Box(Modifier.size(42.dp).then(if(active) Modifier.border(2.dp,color,CircleShape) else Modifier)
                                .padding(5.dp).background(color,CircleShape),contentAlignment=Alignment.Center) {
                                if(active) Icon(I.Check,null,Modifier.size(20.dp),tint=MaterialTheme.colorScheme.onPrimary)
                            }
                            Text(palette.label,color=if(active) Pine else Ink,fontSize=14.sp,
                                fontWeight=if(active) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                }
            }
        }
    }
}

internal fun panelDocument(html: String,colors: ColorScheme,dark: Boolean): String {
    fun Color.css() = "#" + (toArgb() and 0xffffff).toString(16).padStart(6,'0')
    val css = """<style>
        :root { color-scheme:${if(dark)"dark" else "light"}; accent-color:${colors.primary.css()}; }
        html,body {background:${colors.background.css()};color:${colors.onBackground.css()}}
        #tavern-reopen {background:${colors.primary.css()};color:${colors.onPrimary.css()}}
    </style>"""
    return html.replaceFirst("</head>",css+"</head>")
}
