package dev.tavern.nativechat

import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebResourceRequest
import androidx.core.net.toUri
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.*
import androidx.core.view.descendants
import androidx.compose.ui.unit.dp
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="zh-rCN-w390dp-h860dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FlowTest {
    private fun runNode(src:ByteArray):ByteArray {
        val proc=ProcessBuilder("node","-e","let fs=require('fs');eval(fs.readFileSync(0,'utf8')).then(s=>process.stdout.write(s))")
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        proc.outputStream.use { it.write(src) }
        val data=proc.inputStream.readBytes()
        check(proc.waitFor()==0)
        return data
    }
    @Test @Config(sdk=[35],qualifiers="zh-rCN-w390dp-h860dp-xhdpi")
    fun conversationTracksKeyboardAndComposerHeight() {
        val ctl=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val act=ctl.get()
        val main=shadowOf(Looper.getMainLooper())
        val engine=Engine(act.assets.open("engine.js").bufferedReader().use{it.readText()},::runNode)
        val vm=Tavern(act.application,engine,OkHttpClient())
        val keyboard=mutableIntStateOf(0)
        val state=LazyListState()
        fun settle(){
            Snapshot.sendApplyNotifications()
            repeat(400) {
                main.idleFor(20,TimeUnit.MILLISECONDS)
                if(!vm.busy){ main.idleFor(450,TimeUnit.MILLISECONDS); return }
                Thread.sleep(15)
            }
            fail("Chat did not settle")
        }
        fun saveFrame(name:String){
            val view=act.window.decorView
            val image=Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            val file=File("build/reports/screens/keyboard-$name.png")
            file.parentFile!!.mkdirs()
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
            image.recycle()
        }
        fun checkLatest() {
            val info=state.layoutInfo
            assertTrue(info.visibleItemsInfo.isNotEmpty())
            assertFalse("Latest message clipped with keyboard at " + keyboard.intValue + " dp",state.canScrollBackward)
            assertEquals(if(vm.generating) "streaming" else 14,info.visibleItemsInfo.first().key)
        }
        try {
            settle()
            vm.editRole { role ->
                val rows=role.current().rows()
                for(i in 1..14) rows.put(JSONObject().put("role",if(i%2==1)"user" else "assistant")
                    .put("content","第 ${i} 条：灯塔亮起来了。"))
            }
            settle()
            act.setContent {
                TavernTheme {
                    // Simulate the space taken by the IME outside Chat, as in Root.
                    CompositionLocalProvider(LocalSaveFile provides { _:String -> }) {
                        Box(Modifier.fillMaxSize().padding(bottom=keyboard.intValue.dp)) { Chat(vm,state) }
                    }
                }
            }
            settle()
            checkLatest()
            val full=state.layoutInfo.viewportSize.height
            saveFrame("closed")
            for(height in listOf(48,136,224,316)){
                keyboard.intValue=height
                settle()
                assertTrue(state.layoutInfo.viewportSize.height<full)
                checkLatest()
            }
            val beforeDraft=state.layoutInfo.viewportSize.height
            saveFrame("open")
            vm.draft="第一行\n第二行\n第三行\n第四行"
            settle()
            saveFrame("multiline")
            assertTrue("Height after draft: ${state.layoutInfo.viewportSize.height}, before: $beforeDraft",state.layoutInfo.viewportSize.height<beforeDraft)
            checkLatest()
            vm.generating=true
            vm.partial="风拂过海面。\n".repeat(30)
            settle()
            checkLatest()
            vm.partial+="最后一行"
            settle()
            checkLatest()
            keyboard.intValue=0
            settle()
            checkLatest()
            vm.generating=false
            vm.draft=""
            settle()
            runBlocking { state.scrollToItem(6) }
            settle()
            val history=state.firstVisibleItemIndex
            val offset=state.firstVisibleItemScrollOffset
            assertTrue(history>0)
            keyboard.intValue=310
            settle()
            assertEquals(history,state.firstVisibleItemIndex)
            assertEquals(offset,state.firstVisibleItemScrollOffset)
            runBlocking { state.scrollToItem(0) }
            settle()
            checkLatest()
        } finally { ctl.pause().stop().destroy() }
    }

    @Test fun panelNavigationServesBundledDocument() {
        val ctl=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=ctl.get()
        val html=activity.assets.open("panel.html").bufferedReader().use{it.readText()}
        val session=PanelSession(html,"{}",Presets.starter("测试"),Screen.Chat)
        val events=mutableListOf<String>()
        val client=PanelClient(session,"{}"){events.add(it)}
        val view=createPanelWebView(activity,client)
        fun request(address:String,main:Boolean=true,verb:String="GET")=object:WebResourceRequest {
            override fun getUrl():Uri=address.toUri()
            override fun isForMainFrame()=main
            override fun isRedirect()=false
            override fun hasGesture()=false
            override fun getMethod()=verb
            override fun getRequestHeaders()=mutableMapOf<String,String>()
        }
        try{
            assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT,view.layoutParams.height)
            assertNull(shadowOf(view).lastLoadedUrl)
            view.measure(android.view.View.MeasureSpec.makeMeasureSpec(1140,android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(2282,android.view.View.MeasureSpec.EXACTLY))
            view.layout(0,0,1140,2282)
            val url=shadowOf(view).lastLoadedUrl
            assertEquals(PANEL_URL,url)
            assertTrue(url.startsWith("https://"))
            assertTrue(view.settings.blockNetworkLoads)
            assertFalse(view.settings.allowFileAccess)
            assertFalse(view.settings.allowContentAccess)
            val doc=request(url)
            val actual=view.webViewClient
            assertFalse(actual.shouldOverrideUrlLoading(view,doc))
            repeat(2){
                val response=actual.shouldInterceptRequest(view,doc)!!
                assertEquals(200,response.statusCode)
                assertEquals("text/html",response.mimeType)
                assertEquals("UTF-8",response.encoding)
                assertEquals(html,response.data.bufferedReader().use{it.readText()})
            }
            val frame=request("about:srcdoc",false)
            assertTrue(actual.shouldOverrideUrlLoading(view,frame))
            assertEquals(403,actual.shouldInterceptRequest(view,frame)!!.statusCode)
            assertFalse(html.contains("<iframe"))
            for(blocked in listOf(request(url,false),request(url,true,"POST"),request(url+"?other"),
                request("https://example.org/"),request("file:///android_asset/demo.json"),
                request("data:text/html;charset=utf-8;base64,"))){
                assertTrue(actual.shouldOverrideUrlLoading(view,blocked))
                assertEquals(403,actual.shouldInterceptRequest(view,blocked)!!.statusCode)
            }
            val forbidden=actual.shouldInterceptRequest(view,request("https://example.org/"))!!
            actual.onReceivedHttpError(view,request("https://example.org/favicon.ico",false),forbidden)
            assertTrue(events.isEmpty())
            actual.onReceivedHttpError(view,doc,forbidden)
            actual.onPageFinished(view,url)
            assertEquals(listOf("error"),events)
            assertNull(shadowOf(activity.application).nextStartedActivity)
        }finally{
            client.release()
            view.destroy()
            ctl.pause().stop().destroy()
        }
    }

    @Test @Config(qualifiers="zh-rCN-w360dp-h760dp-night-xhdpi")
    fun oldLibrarySurvivesUpdate() {
        val ctl=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val act=ctl.get()
        val file=File(act.application.filesDir,"library.json")
        file.writeText("""{"roles":[{"id":"old","profile":{"name":"旧角色","first_mes":"欢迎"},"world":[],"rules":[],"scripts":[],"chats":[{"id":"old-chat","time":1234,"messages":[{"role":"assistant","content":"原来的开场白"}],"vars":{"count":3}}]}],"settings":{"user":"旧称呼","url":"https://example.org/v1","model":"old-model","secret":"fake-encrypted-value"}}""")
        val engine=Engine(act.assets.open("engine.js").bufferedReader().use{it.readText()},::runNode)
        val vm=Tavern(act.application,engine,OkHttpClient())
        fun waitForLoad(){
            repeat(200){if(vm.busy){shadowOf(Looper.getMainLooper()).idleFor(20,TimeUnit.MILLISECONDS); Thread.sleep(15)}}
            assertFalse(vm.busy)
        }
        waitForLoad()
        vm.select(0)
        waitForLoad()
        val updated=JSONObject(file.readText())
        assertEquals("fake-encrypted-value",updated.getJSONObject("settings").str("secret"))
        assertTrue(BundledPreset.isBuiltIn(Presets.active(updated.getJSONObject("settings"))!!))
        val old=updated.list("roles").first().current()
        assertEquals("原来的开场白",old.rows().getJSONObject(0).str("content"))
        assertEquals(3,old.getJSONObject("vars").getInt("count"))
        ctl.pause().stop().destroy()
    }

    @Test fun nativeCardsToggleInCurrentChat() {
        val ctl=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val act=ctl.get()
        val main=shadowOf(Looper.getMainLooper())
        val engine=Engine(act.assets.open("engine.js").bufferedReader().use{it.readText()},::runNode)
        val vm=Tavern(act.application,engine,OkHttpClient())
        val state=LazyListState()
        lateinit var prefs:Appearance
        // Robolectric resets Choreographer between activities. Drive this composition
        // through the current main looper while the worker parses the visible row.
        val clock=object:MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame:(Long)->R):R {
                delay(16)
                return onFrame(android.os.SystemClock.elapsedRealtimeNanos())
            }
        }
        val ui=Dispatchers.Main.immediate+clock
        val recomposer=Recomposer(ui)
        val runner=CoroutineScope(ui).launch { recomposer.runRecomposeAndApplyChanges() }
        fun await(done:()->Boolean) {
            repeat(350) {
                Snapshot.sendApplyNotifications()
                main.idleFor(40,TimeUnit.MILLISECONDS)
                if(done())return
                Thread.sleep(12)
            }
            fail("Native card did not settle: "+vm.notice)
        }
        try {
            await{!vm.busy && vm.ready}
            val raw="潮水退去，礁石间露出一枚铜钥匙。\n[背包]"+
                "<TTL><时间天气>周六  14:42 · 晴</时间天气><地点>汐海镇 · 旧灯塔</地点>"+
                "<好感度>62</好感度><好感度阶段>三</好感度阶段><心情>期待</心情><钱>￥12,480</钱>"+
                "<附近的人>守塔人</附近的人><年龄>24</年龄></TTL><button>去灯塔看看</button>"
            vm.editRole { role->
                role.current().editMessage(0,raw)
                role.getJSONArray("rules").put(JSONObject().put("findRegex","/\\[背包\\]/g")
                    .put("markdownOnly",true).put("replaceString","<html><details><summary>随身物品 · 2</summary>钥匙、手电筒</details></html>"))
            }
            await{!vm.busy}
            val original=vm.output.toString()
            assertTrue(vm.cardSession(vm.role.current().list("messages")).load(0)!!.any{it is CardBlock.Fold})
            act.setContent(parent=recomposer) { TavernTheme {
                prefs=LocalAppearance.current
                CompositionLocalProvider(LocalSaveFile provides { _:String -> }) { Chat(vm,state) }
            } }
            fun find(text:String):SemanticsNode? {
                val root=(act.window.decorView as android.view.ViewGroup).descendants
                    .filterIsInstance<ViewRootForTest>().firstOrNull() ?: return null
                // In Robolectric an async projection may invalidate a lazy item without a draw pass.
                root.measureAndLayoutForTest()
                fun match(node:SemanticsNode):SemanticsNode? {
                    if(node.config.getOrNull(SemanticsProperties.Text)?.any{it.text==text}==true)return node
                    if(node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(text)==true)return node
                    return node.children.firstNotNullOfOrNull(::match)
                }
                return match(root.semanticsOwner.rootSemanticsNode)
            }
            fun click(text:String) {
                val action=find(text)?.config?.getOrNull(SemanticsActions.OnClick)?.action
                assertTrue(text,action?.invoke()==true)
            }
            await{state.layoutInfo.visibleItemsInfo.isNotEmpty()}
            assertFalse(prefs.nativeCards)
            assertNull(find("角色状态"))
            prefs.enableNativeCards(true)
            assertTrue(Appearance(act).nativeCards)
            await{find("角色状态")!=null}
            main.idleFor(300,TimeUnit.MILLISECONDS)
            val view=act.window.decorView
            val image=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            val png=File("build/reports/screens/native-card.png")
            png.parentFile!!.mkdirs()
            png.outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
            image.recycle()
            click("周边")
            await{find("守塔人")!=null}
            click("随身物品 · 2")
            await{find("钥匙、手电筒")!=null}
            click("去灯塔看看")
            assertEquals("去灯塔看看",vm.draft)
            prefs.enableNativeCards(false)
            await{find("角色状态")==null}
            assertFalse(Appearance(act).nativeCards)
            assertEquals(raw,vm.role.current().rows().getJSONObject(0).str("content"))
            assertEquals(original,vm.output.toString())
        } finally {
            ctl.pause().stop().destroy()
            recomposer.cancel()
            runner.cancel()
        }
    }

    @Test fun libraryToConversation() {
        val ctl=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val act=ctl.get()
        val main=shadowOf(Looper.getMainLooper())
        val engine=Engine(act.assets.open("engine.js").bufferedReader().use{it.readText()},::runNode)
        var attempt=0
        var sentPrompt=""
        var sentBody=""
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            val req=chain.request()
            val models=req.url.encodedPath.endsWith("/models")
            if(!models) attempt++
            val textApi=req.url.encodedPath=="/v1/completions"
            if(!models) {
                val buffer=okio.Buffer()
                req.body!!.writeTo(buffer)
                sentBody=buffer.readUtf8()
                if(textApi) sentPrompt=JSONObject(sentBody).getString("prompt")
            }
            val raw=if(textApi) "data: {\"choices\":[{\"text\":\"文本回复"+attempt+"\"}]}\n\ndata: [DONE]\n\n"
                else if(models) """{"data":[{"id":"test-model"}]}"""
                else "data: {\"choices\":[{\"delta\":{\"content\":\"回复"+attempt+"\"}}]}\n\ndata: [DONE]\n\n"
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(if(!models && attempt==4) 429 else 200)
                .message("Test").body(raw.toResponseBody((if(models)"application/json" else "text/event-stream").toMediaType())).build()
        }.build()
        val vm=Tavern(act.application,engine,http)
        fun settle() {
            repeat(400) {
                main.idleFor(20,TimeUnit.MILLISECONDS)
                if(!vm.busy) return
                Thread.sleep(15)
            }
            fail("UI did not settle")
        }
        fun paint(page:String,sheet:Boolean=false) {
            settle()
            Snapshot.sendApplyNotifications()
            main.idleFor(450,TimeUnit.MILLISECONDS)
            val view=if(sheet) org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
                else act.window.decorView
            check(view.width>0 && view.height>0)
            val image=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            val out=File("build/reports/screens/"+page+".png")
            out.parentFile!!.mkdirs()
            out.outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
            image.recycle()
        }
        settle()
        assertTrue(vm.notice,vm.ready)
        val themeSheet = mutableStateOf(false)
        lateinit var appearance: Appearance
        act.setContent { TavernTheme {
            appearance=LocalAppearance.current
            Root(vm)
            if(themeSheet.value) AppearanceSheet { themeSheet.value=false }
        } }
        paint("home")
        assertEquals(LibraryTab.RECENT,vm.tab)
        vm.tab=LibraryTab.ROLES
        vm.search="灯塔"
        vm.libraryFilter=LibraryFilter.WORLD
        paint("home-search")
        vm.tab=LibraryTab.FAVORITES
        vm.clearLibrarySearch()
        paint("home-favorites")
        vm.tab=LibraryTab.RECENT
        assertEquals(NightMode.SYSTEM,appearance.mode)
        assertEquals(Palette.PINE,appearance.palette)
        vm.openPage(Screen.Model)
        paint("settings")
        appearance.choose(NightMode.LIGHT,Palette.OCEAN)
        themeSheet.value=true
        paint("appearance-light",sheet=true)
        appearance.choose(NightMode.DARK,Palette.LILAC)
        paint("appearance-dark",sheet=true)
        val reloaded=Appearance(act)
        assertEquals(NightMode.DARK,reloaded.mode)
        assertEquals(Palette.LILAC,reloaded.palette)
        themeSheet.value=false
        paint("settings-dark")
        appearance.choose(NightMode.SYSTEM,Palette.PINE)
        vm.inspectModel("https://example.org/v1","","",false,true)
        settle()
        assertEquals(vm.notice,listOf("test-model"),vm.fetched)
        vm.inspectModel("https://example.org/v1","test-model","",false,false)
        settle()
        assertTrue(vm.networkStatus,vm.networkStatus.contains("成功"))
        vm.saveSettings(vm.settings.copyJson().put("model","test-model").put("url","https://example.org/v1"),"",false)
        settle()
        vm.notice=""
        vm.select(0)
        paint("chat")
        assertTrue(vm.notice,BundledPreset.isBuiltIn(Presets.active(vm.settings)!!))
        vm.screen=Screen.Preset
        paint("default-preset")
        vm.back()
        vm.openPanel()
        paint("default-panel")
        assertEquals(Screen.WebPanel,vm.screen)
        assertTrue(vm.panel!!.scriptNames.isEmpty())
        val opts=BundledPreset.options(vm.panel!!.snapshot().getJSONObject("preset"))
        val custom=opts.singleOrNull{it.title=="自定义文风"}
        vm.editPanel { preset ->
            if(custom!=null) BundledPreset.editOption(preset,custom,"文风测试：写一段海边的对话")
            else preset.list("prompts").single{it.str("identifier")=="main"}.put("content","文风测试：写一段海边的对话")
        }
        settle()
        assertTrue(vm.panel!!.dirty)
        vm.savePanel()
        settle()
        assertFalse(vm.notice,vm.panel!!.dirty)
        assertTrue(vm.output.list("prompt").any{it.str("content").contains("文风测试")})
        val text=vm.output.list("prompt").joinToString{it.str("content")}
        for(key in listOf("catgodml","soliumbra_reply","{{","<run_tool_replacement>"))assertFalse(key,text.contains(key))
        vm.back()
        vm.openPanel()
        settle()
        val reopened=vm.panel!!.snapshot().getJSONObject("preset")
        if(custom!=null) assertTrue(BundledPreset.options(reopened).single{it.id==custom.id}.enabled)
        else assertTrue(reopened.list("prompts").any{it.str("content").contains("文风测试")})
        vm.back()
        vm.screen=Screen.Preset
        vm.resetPreset(vm.settings.getInt("activePreset"))
        settle()
        assertFalse(vm.output.list("prompt").any{it.str("content").contains("文风测试")})
        vm.back()
        vm.notice=""
        vm.draft="我想听听灯塔的故事"
        vm.showPreview()
        paint("preview")
        assertEquals(vm.notice,"旧灯塔",vm.preview.getJSONArray("active").getString(0))
        vm.back()
        vm.send()
        paint("reply")
        assertEquals(vm.notice,"回复2",vm.role.current().rows().getJSONObject(2).str("content"))
        vm.send(Generation.REGENERATE)
        settle()
        assertEquals(vm.notice,"回复3",vm.role.current().rows().getJSONObject(2).str("content"))
        assertTrue(sentBody.contains("我想听听灯塔的故事"))
        assertFalse(sentBody.contains("回复2"))
        vm.send(Generation.REGENERATE)
        settle()
        assertEquals("回复3",vm.role.current().rows().getJSONObject(2).str("content"))
        assertTrue(sentBody.contains("我想听听灯塔的故事"))
        assertFalse(sentBody.contains("回复2") || sentBody.contains("回复3"))
        assertTrue(vm.lastFailure.isNotEmpty())
        vm.notice=""
        vm.editRole { it.current().switchAnswer(0) }
        settle()
        assertEquals("回复2",vm.role.current().rows().getJSONObject(2).str("content"))
        vm.openPage(Screen.Model)
        vm.saveSettings(vm.settings.copyJson().put("api","text").put(PromptProcessing.key,"single"),"",false)
        settle()
        vm.draft="继续讲故事"
        vm.showPreview()
        paint("preview-text")
        assertEquals(CompletionApi.TEXT,CompletionApi.from(vm.preview))
        assertEquals(1,vm.preview.list("prompt").size)
        val expected=CompletionApi.textPrompt(vm.preview.list("prompt"))
        assertTrue(expected.contains("旅人: 继续讲故事"))
        vm.back()
        vm.send()
        settle()
        assertEquals(expected,sentPrompt)
        assertEquals("文本回复5",vm.role.current().list("messages").last().str("content"))
        vm.send(Generation.REGENERATE)
        settle()
        assertEquals(expected,sentPrompt)
        assertEquals("文本回复6",vm.role.current().list("messages").last().str("content"))
        assertFalse(sentBody.contains("文本回复5"))
        assertTrue(sentBody.contains("回复2"))
        assertFalse(sentBody.contains("回复3"))
        vm.editRole { it.current().editMessage(4,"*她抬起手*，指着**灯塔**说：“快看，*灯亮了*！”\n他轻声回答：\"**我看到了。**\"") }
        settle()
        vm.notice=""
        paint("chat-format")
        vm.editRole { it.current().editMessage(4,
            "*她笑了*，轻声说：「灯亮了。」『快看！』\n“你好” \"你好\" «你好» ＂你好＂\n" +
            "一封__来信__，_一段往事_，~~旧约定~~。\n" +
            "> 风从海面吹来。\n> 远处的灯塔终于亮起。\n" +
            "查看[航海日志](https://example.org) 中的 `*坐标*`。") }
        paint("chat-colors")
        appearance.choose(NightMode.DARK,Palette.LILAC)
        paint("chat-dark")
        appearance.choose(NightMode.SYSTEM,Palette.PINE)
        vm.editRole { it.branch(1) }
        settle()
        assertEquals(2,vm.role.list("chats").size)
        vm.screen=Screen.History
        paint("history")
        vm.screen=Screen.Plugins
        paint("plugins")
        vm.editRole { it.list("scripts").first().put("enabled",true) }
        settle()
        vm.runScript(0,"签到")
        settle()
        assertEquals(1,vm.role.current().getJSONObject("vars").getInt("visits"))
        vm.screen=Screen.Preset
        val file=File(act.cacheDir,"preset.json")
        val sample=System.getenv("SAMPLE")
        if(sample!=null)File(sample).copyTo(file,true) else file.writeText(Presets.starter("日常对话").toString())
        vm.importFile(android.net.Uri.fromFile(file),"preset")
        settle()
        val current=Presets.active(vm.settings)
        assertNotNull(vm.notice,current)
        if(sample!=null)assertEquals(36,Presets.rules(current!!).size)
        vm.notice=""
        paint("preset")
        assertTrue(vm.notice,vm.output.optInt("tokenCount")>0)
        for(i in 1..5){vm.presetTab=i;paint("preset-"+i)}
        vm.openPanel()
        settle()
        assertEquals(Screen.WebPanel,vm.screen)
        assertNull(shadowOf(act.application).nextStartedActivity)
        val session=vm.panel!!
        paint("panel-list")
        val payload=session.snapshot()
        val entry=Presets.entries(payload.getJSONObject("preset")).first()
        val was=entry.optBoolean("enabled",true)
        vm.togglePanel(entry.str("identifier"),!was)
        settle()
        assertTrue(session.dirty)
        if(sample!=null){
            val selected=JSONObject(session.payload(0))
            assertFalse(selected.has("scripts"))
            assertTrue(selected.getJSONObject("script").str("code").isNotBlank())
            assertEquals(!was,Presets.entries(selected.getJSONObject("preset")).first().getBoolean("enabled"))
        }
        vm.savePanel()
        settle()
        assertFalse(vm.notice,session.dirty)
        assertEquals(!was,Presets.entries(Presets.active(vm.settings)!!).first().getBoolean("enabled"))
        vm.back()
        assertEquals(Screen.Preset,vm.screen)
        assertNull(vm.panel)
        vm.screen=Screen.Chat
        vm.openPanel()
        settle()
        assertEquals(Screen.WebPanel,vm.screen)
        assertNull(shadowOf(act.application).nextStartedActivity)
        vm.back()
        assertEquals(Screen.Chat,vm.screen)
        vm.openPage(Screen.Profile)
        paint("profile")
        val screens=File("build/reports/screens")
        assertFalse(File(screens,"home.png").readBytes().contentEquals(File(screens,"chat.png").readBytes()))
        assertFalse(File(screens,"chat.png").readBytes().contentEquals(File(screens,"reply.png").readBytes()))
        val restored=Tavern(act.application,engine,http)
        repeat(400){ if(restored.busy){ main.idleFor(20,TimeUnit.MILLISECONDS);Thread.sleep(20) } }
        assertEquals(current!!.str("name"),Presets.active(restored.settings)!!.str("name"))
        assertEquals(CompletionApi.TEXT,CompletionApi.from(restored.settings))
        assertEquals("single",PromptProcessing.mode(restored.settings))
        assertEquals(2,restored.role.list("chats").size)
        assertEquals(1,restored.role.current().getJSONObject("vars").getInt("visits"))
        // Real PNG with a ccv3 text chunk, imported through the same file flow as the handset.
        val avatar=Bitmap.createBitmap(960,960,Bitmap.Config.ARGB_8888)
        avatar.eraseColor(android.graphics.Color.rgb(25,91,109))
        val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.color=android.graphics.Color.rgb(245,205,143)
        Canvas(avatar).drawCircle(450f,410f,220f,paint)
        val fixture=java.io.ByteArrayOutputStream()
        avatar.compress(Bitmap.CompressFormat.PNG,100,fixture)
        avatar.recycle()
        val png=fixture.toByteArray()
        val card="""{"data":{"name":"望舒","description":"旅人","first_mes":"灯塔有光",
            "character_book":{"name":"岛屿手记","entries":[{"keys":["灯塔"],"comment":"灯塔的来信","content":"信使在岛上等候。","enabled":true}]},
            "extensions":{"regex_scripts":[{"scriptName":"改写","findRegex":"有光","replaceString":"亮了","placement":[2],"markdownOnly":true}]}}}"""
        val body=("tEXtccv3\u0000"+java.util.Base64.getEncoder().encodeToString(card.encodeToByteArray())).encodeToByteArray()
        val pic=File(act.cacheDir,"island.png")
        java.io.DataOutputStream(pic.outputStream()).use{stream->
            stream.write(png,0,png.size-12)
            stream.writeInt(body.size-4)
            stream.write(body)
            stream.writeInt(java.util.zip.CRC32().apply{update(body)}.value.toInt())
            stream.write(png,png.size-12,12)
        }
        vm.change{it.getJSONObject("settings").put("activePreset",-1)}
        settle()
        vm.importFile(Uri.fromFile(pic),"role")
        settle()
        assertEquals(vm.notice,"望舒",vm.role.name())
        val fileAvatar=vm.avatar(vm.role.str("id"))
        assertTrue(vm.notice,fileAvatar.length()>0)
        assertTrue(android.graphics.BitmapFactory.decodeFile(fileAvatar.path).width in 1..768)
        assertEquals("灯塔亮了",vm.output.getJSONArray("display").getString(0))
        assertEquals("灯塔的来信",vm.output.getJSONArray("active").getString(0))
        vm.notice=""
        vm.back()
        settle()
        main.idleFor(450,TimeUnit.MILLISECONDS)
        Thread.sleep(120)
        paint("avatar-list")
        vm.select(0)
        settle()
        vm.screen=Screen.Plugins
        paint("world")
        val book=File(act.cacheDir,"extra.json")
        book.writeText("""{"name":"额外设定","entries":{"5":{"constant":true,"content":"岸边有船。"}}}""")
        vm.importFile(Uri.fromFile(book),"world")
        settle()
        assertEquals(vm.notice,2,vm.output.getJSONArray("active").length())
        assertEquals("额外设定",vm.book().getJSONObject("meta").str("name"))
        vm.deleteBook()
        settle()
        assertEquals(1,vm.output.getJSONArray("active").length())
        vm.selectScope(true)
        assertFalse(vm.hasBook)
        paint("world-global-empty")
        vm.importFile(Uri.fromFile(book),"globalWorld")
        settle()
        assertTrue(vm.globalBooks && vm.hasBook)
        assertEquals(2,vm.output.getJSONArray("active").length())
        paint("world-global")
        vm.changeBook { it.put("bookOn", false) }
        settle()
        assertEquals(1,vm.output.getJSONArray("active").length())
        vm.selectScope(false)
        assertTrue(vm.hasBook && !vm.globalBooks)
        vm.openPage(Screen.Model)
        vm.notice=""
        appearance.choose(NightMode.DARK,Palette.OCEAN)
        val backupFile=File(act.cacheDir,"backup.zip")
        val backupUri=Uri.fromFile(backupFile)
        val picture=fileAvatar.readBytes()
        vm.backupSelection=Part.entries.toSet()
        appearance.enableNativeCards(true)
        vm.exportBackup(backupUri,appearance)
        settle()
        assertTrue(vm.notice,backupFile.length()>0)
        vm.editRole { it.profile().put("name","临时修改") }
        settle()
        assertTrue(fileAvatar.delete())
        appearance.choose(NightMode.LIGHT,Palette.AMBER)
        appearance.enableNativeCards(false)
        vm.inspectBackup(backupUri)
        settle()
        val inspected=requireNotNull(vm.pendingBackup){vm.notice}
        assertEquals(Part.entries.toSet(),inspected.parts)
        assertEquals("1 张",inspected.summary(Part.AVATARS))
        val rollback=File(act.cacheDir,"rollback").apply{mkdirs()}
        val sentinel=File(rollback,vm.role.str("id")).apply{writeText("previous")}
        assertThrows(java.io.IOException::class.java) {
            inspected.withAvatars({File(rollback,it)}) { throw java.io.IOException("test write failure") }
        }
        assertEquals("previous",sentinel.readText())
        paint("restore",sheet=true)
        vm.restoreBackup(inspected.parts,appearance)
        settle()
        assertNull(vm.notice,vm.pendingBackup)
        assertEquals("望舒",vm.role.name())
        assertArrayEquals(picture,fileAvatar.readBytes())
        assertEquals(NightMode.DARK,appearance.mode)
        assertEquals(Palette.OCEAN,appearance.palette)
        assertTrue(appearance.nativeCards)
        appearance.enableNativeCards(false)
        assertFalse(inspected.file.exists())
        assertEquals(1,WorldBooks.inScope(vm.settings,true).size)
        assertTrue(vm.role.current().rows().length()>0)
        assertEquals(2,vm.roles.size)
        val reopenedBackup=Tavern(act.application,engine,http)
        repeat(400) { if(reopenedBackup.busy){main.idleFor(20,TimeUnit.MILLISECONDS);Thread.sleep(15)} }
        assertEquals("望舒",reopenedBackup.role.name())
        appearance.choose(NightMode.SYSTEM,Palette.PINE)
        ctl.pause().stop().destroy()
    }
}
