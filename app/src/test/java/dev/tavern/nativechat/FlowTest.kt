package dev.tavern.nativechat

import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebResourceRequest
import androidx.core.net.toUri
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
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
    // Robolectric replaces Choreographer between activities. Use the current test looper for frames.
    private fun testRecomposer():Recomposer {
        val clock=object:MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame:(Long)->R):R {
                delay(16)
                return onFrame(SystemClock.elapsedRealtimeNanos())
            }
        }
        val ui=Dispatchers.Main.immediate+clock
        val recomposer=Recomposer(ui)
        CoroutineScope(ui).launch { recomposer.runRecomposeAndApplyChanges() }
        return recomposer
    }

    // After dismissing a nested confirmation the latest created dialog may already be closed.
    private fun activeDialog()=org.robolectric.shadows.ShadowDialog.getShownDialogs().last { it.isShowing }

    private fun findNode(act:ComponentActivity,text:String,dialog:Boolean=false,popup:Boolean=false):SemanticsNode? {
        val window=if(dialog)activeDialog().window!! else act.window
        val decor=if(popup)android.view.inspector.WindowInspector.getGlobalWindowViews().last() else window.decorView
        val root=(decor as android.view.ViewGroup).descendants
            .filterIsInstance<ViewRootForTest>().firstOrNull() ?: return null
        // In Robolectric an async projection may invalidate a lazy item without a draw pass.
        root.measureAndLayoutForTest()
        fun match(node:SemanticsNode):SemanticsNode? {
            if(node.config.getOrNull(SemanticsProperties.Text)?.any{it.text==text}==true)return node
            if(node.config.getOrNull(SemanticsProperties.EditableText)?.text==text)return node
            if(node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(text)==true)return node
            return node.children.firstNotNullOfOrNull(::match)
        }
        return match(root.semanticsOwner.rootSemanticsNode)
    }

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
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val ctl=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val act=ctl.get()
        val main=shadowOf(Looper.getMainLooper())
        val engine=Engine(act.assets.open("engine.js").bufferedReader().use{it.readText()},::runNode)
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            val reply=JSONObject.quote("回复第一行\n"+"灯塔亮起来了。\n".repeat(70))
            val raw="data: {\"choices\":[{\"delta\":{\"content\":" + reply + "}}]}\n\ndata: [DONE]\n\n"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("Test").body(raw.toResponseBody("text/event-stream".toMediaType())).build()
        }.build()
        val vm=Tavern(act.application,engine,http)
        lateinit var appearance:Appearance
        val keyboard=mutableIntStateOf(0)
        val state=LazyListState()
        fun drag(x:Float,start:Float,end:Float) {
            val down=SystemClock.uptimeMillis()
            fun touch(action:Int,y:Float) {
                val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0)
                act.window.decorView.dispatchTouchEvent(event)
                event.recycle()
                main.idleFor(16,TimeUnit.MILLISECONDS)
            }
            touch(MotionEvent.ACTION_DOWN,start)
            for(step in 1..6)touch(MotionEvent.ACTION_MOVE,start+(end-start)*step/6)
            touch(MotionEvent.ACTION_UP,end)
        }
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
                    appearance=LocalAppearance.current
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
            assertTrue(findNode(act,"回顶")!!.config[SemanticsActions.OnClick].action?.invoke()==true)
            settle()
            assertFalse(state.canScrollForward)
            assertEquals(0,state.layoutInfo.visibleItemsInfo.last().key)
            keyboard.intValue=0
            vm.change { it.getJSONObject("settings").put("model","test") }
            settle()
            assertTrue(appearance.readFromStart)
            vm.draft="请写一封长信"
            vm.send()
            settle()
            assertEquals(vm.notice,1,vm.completedReplies)
            saveFrame("reply-start")
            val info=state.layoutInfo
            val reply=info.visibleItemsInfo.first()
            assertEquals(16,reply.key)
            assertTrue(reply.size>info.viewportSize.height)
            assertEquals(info.viewportEndOffset-info.afterContentPadding,reply.offset+reply.size)
            assertNull(findNode(act,"会话滚动条"))
            drag(320f,1200f,700f)
            main.idleFor(80,TimeUnit.MILLISECONDS)
            val handle=checkNotNull(findNode(act,"会话滚动条")).boundsInWindow.center
            saveFrame("scrollbar")
            drag(handle.x,handle.y,50f)
            settle()
            assertFalse(state.canScrollForward)
            assertFalse(state.isScrollInProgress)
            // The composition's coroutine delay can use a real-time scheduler on the JVM.
            for(i in 1..130) {
                main.idleFor(40,TimeUnit.MILLISECONDS)
                if(findNode(act,"会话滚动条")==null)break
                Thread.sleep(20)
            }
            assertNull(findNode(act,"会话滚动条"))
            runBlocking { state.seekChat(.5f,16f) }
            settle()
            assertTrue(state.firstVisibleItemIndex in 1..14)
            appearance.enableReadFromStart(false)
            assertFalse(Appearance(act).readFromStart)
            vm.send(Generation.REGENERATE)
            settle()
            assertEquals(vm.notice,2,vm.completedReplies)
            assertFalse(state.canScrollBackward)
        } finally { ctl.pause().stop().destroy() }
    }

    @Test fun interruptedReplySurvivesRestartAndCommitsOnce() {
        val app=org.robolectric.RuntimeEnvironment.getApplication()
        val main=shadowOf(Looper.getMainLooper())
        val engine=Engine(app.assets.open("engine.js").bufferedReader().use{it.readText()},::runNode)
        val requests=mutableListOf<JSONObject>()
        val start="从这里开始，海面升起一轮红日"
        val http=OkHttpClient.Builder().addInterceptor { chain->
            val buffer=okio.Buffer()
            chain.request().body!!.writeTo(buffer)
            requests.add(JSONObject(buffer.readUtf8()))
            val raw=when(requests.size) {
                1->"""{"choices":[{"message":{"content":"$start"},"finish_reason":"length"}]}"""
                2->"{}"
                else->"""{"choices":[{"message":{"content":"海面升起一轮红日。"},"finish_reason":"stop"}]}"""
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if(requests.size==2)401 else 200).message("Test")
                .body(raw.toResponseBody("application/json".toMediaType())).build()
        }.build()
        var vm=Tavern(app,engine,http)
        fun settle() {
            repeat(500) {
                main.idleFor(20,TimeUnit.MILLISECONDS)
                if(!vm.busy)return
                Thread.sleep(10)
            }
            fail(vm.notice)
        }
        settle()
        vm.change(Screen.Chat) { db->
            db.getJSONObject("settings").put("model","test")
            db.list("roles").first().current().put("sessionPreset",Presets.starter("独立"))
        }
        settle()
        val count=vm.role.current().rows().length()
        vm.draft="看日出"
        vm.send()
        settle()
        assertEquals(vm.notice,2,requests.size)
        assertTrue(vm.canResumeReply())
        assertEquals(count+1,vm.role.current().rows().length())
        vm=Tavern(app,engine,http)
        settle()
        assertEquals(2,requests.size)
        assertTrue(vm.canResumeReply())
        vm.send(Generation.RETRY,resume=true)
        settle()
        assertEquals(vm.notice,3,requests.size)
        assertTrue(requests.last().toString().contains(start))
        val messages=vm.role.current().list("messages")
        assertEquals(count+2,messages.size)
        assertEquals("看日出",messages[count].str("content"))
        assertEquals("$start。",messages.last().str("content"))
        assertEquals(1,vm.completedReplies)
        assertFalse(vm.canResumeReply())
        assertTrue(java.io.File(app.noBackupFilesDir,"unfinished_replies").list().isNullOrEmpty())
    }

    @Test fun compressionUsesFilteredHistoryAndFallsBackOnError() {
        val app=org.robolectric.RuntimeEnvironment.getApplication()
        val main=shadowOf(Looper.getMainLooper())
        val engine=Engine(app.assets.open("engine.js").bufferedReader().use{it.readText()},::runNode)
        val requests=mutableListOf<JSONObject>()
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            val buffer=okio.Buffer()
            chain.request().body!!.writeTo(buffer)
            val request=JSONObject(buffer.readUtf8())
            requests.add(request)
            val summary=request.toString().contains("会话记录员")
            val text=when {
                request.str("model")=="cheap" && requests.size!=8 -> """{"scene":"海边见面","state":"等日出","chapter":"相遇"}"""
                summary -> "约定日出时见面。"
                else -> "正常回复"
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if(summary && requests.size==3)503 else 200).message("Test")
                .body("""{"choices":[{"message":{"content":${JSONObject.quote(text)}}}]}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val vm=Tavern(app,engine,http)
        fun settle() {
            repeat(500) {
                main.idleFor(20,TimeUnit.MILLISECONDS)
                if(!vm.busy)return
                Thread.sleep(15)
            }
            fail(vm.notice)
        }
        settle()
        assertFalse(Compression.enabled(vm.settings,vm.role.current()))
        vm.change(Screen.Chat) { db ->
            val cfg=db.getJSONObject("settings").put("model","test")
            cfg.put("compression",JSONObject().put("enabled",true).put("threshold",512).put("keep",2).put("model","summary-only"))
            val role=db.list("roles").first()
            val chat=role.current().put("note","手写记忆")
            val local=Presets.starter("独立").put("temperature",0.37)
            Presets.setRules(local,listOf(JSONObject("""{"findRegex":"私密内容","replaceString":"过滤后","promptOnly":true,"placement":[1]}""")))
            chat.put("sessionPreset",local)
            chat.rows().put(JSONObject().put("role","user").put("content","私密内容"+"很久以前".repeat(300)))
            chat.rows().put(JSONObject().put("role","assistant").put("content","最新原句"))
        }
        settle()
        val draft="{{user}}问{{char}}今天的安排"
        val rendered="旅人问Seraphina今天的安排"
        vm.draft=draft
        vm.showPreview()
        settle()
        assertEquals(draft,vm.draft)
        assertTrue(vm.preview.list("prompt").any { it.str("content").contains(rendered) })
        assertTrue(requests.isEmpty())
        vm.back()
        vm.send()
        settle()
        assertEquals(vm.notice,2,requests.size)
        assertEquals("summary-only",requests.first().str("model"))
        assertEquals("test",requests.last().str("model"))
        assertTrue(requests.first().toString().contains("过滤后"))
        assertFalse(requests.first().toString().contains("私密内容"))
        assertFalse(requests.first().toString().contains("今天的安排"))
        assertEquals(0.37,requests.last().getDouble("temperature"),0.001)
        val actual=requests.last().toString()
        assertTrue(actual.contains(rendered))
        assertEquals(draft,vm.role.current().rows().getJSONObject(3).str("content"))
        assertEquals(rendered,vm.output.getJSONArray("display").getString(3))
        for(text in listOf("最新原句","今天的安排","约定日出时见面","手写记忆"))assertTrue(text,actual.contains(text))
        assertFalse(actual.contains("很久以前"))
        assertTrue(vm.role.current().rows().getJSONObject(1).str("content").startsWith("私密内容"))
        assertEquals(2,Compression.valid(vm.settings,vm.role)!!.getInt("count"))
        vm.draft="第二条"+"海浪".repeat(500)
        vm.send()
        settle()
        assertEquals(vm.notice,4,requests.size)
        assertTrue(requests[2].toString().contains("约定日出时见面"))
        assertFalse(requests[2].toString().contains("很久以前"))
        assertTrue(requests[3].toString().contains("第二条"))
        assertEquals(2,vm.completedReplies)
        assertEquals(2,Compression.valid(vm.settings,vm.role)!!.getInt("count"))
        vm.draft="再试一次"
        vm.send()
        settle()
        assertEquals(vm.notice,6,requests.size)
        assertTrue(requests[4].toString().contains("约定日出时见面"))
        assertTrue(requests[4].toString().contains("第二条"))
        assertFalse(requests[4].toString().contains("很久以前"))
        assertFalse(requests[5].toString().contains("第二条"))
        assertEquals(6,Compression.valid(vm.settings,vm.role)!!.getInt("count"))
        vm.setChatCompression(false)
        settle()
        assertTrue(vm.settings.getJSONObject("compression").getBoolean("enabled"))
        assertFalse(Compression.enabled(vm.settings,vm.role.current()))
        assertTrue(vm.output.getJSONArray("prompt").toString().contains("很久以前"))
        vm.setChatCompression(true)
        settle()
        assertEquals(512,vm.role.current().getJSONObject("compression").getInt("threshold"))
        assertEquals(2,vm.role.current().getJSONObject("compression").getInt("keep"))
        assertFalse(vm.output.getJSONArray("prompt").toString().contains("很久以前"))
        assertEquals(6,requests.size)
        vm.editRole { it.current().editMessage(1,"旧消息已更正") }
        settle()
        assertNull(Compression.valid(vm.settings,vm.role))
        assertFalse(vm.role.current().has("summary"))
        assertEquals("手写记忆",vm.role.current().str("note"))
        vm.editRole { it.current().put("compression",Compression.defaults().put("enabled",true).put("keep",2).put("model","cheap")) }
        settle()
        val raw=vm.role.current().rows().toString()
        vm.compactChat(false)
        settle()
        assertEquals(vm.notice,7,requests.size)
        assertEquals("cheap",requests.last().str("model"))
        assertEquals("test",vm.settings.str("model"))
        val saved=Compression.valid(vm.settings,vm.role)!!
        assertEquals("等日出",saved.str("state"))
        assertTrue(vm.output.getJSONArray("prompt").toString().contains("海边见面"))
        vm.compactChat(true) // Bad response must leave previous memories and originals in place.
        settle()
        assertEquals(8,requests.size)
        assertEquals(saved.toString(),Compression.valid(vm.settings,vm.role).toString())
        assertEquals(raw,vm.role.current().rows().toString())
        assertEquals(3,vm.completedReplies)
        vm.editRole { role ->
            val chat=role.current()
            chat.getJSONObject("compression").put("threshold",2048)
            repeat(12) { i -> chat.rows().put(JSONObject().put("role","user")
                .put("content","片段${i}号"+"灯塔".repeat(300))) }
        }
        settle()
        vm.compactChat(true)
        settle()
        val rebuilt=checkNotNull(Compression.valid(vm.settings,vm.role)){vm.notice}
        assertEquals(vm.notice,vm.role.current().rows().length()-2,rebuilt.getInt("count"))
        assertTrue(rebuilt.list("scenes").size>1)
        assertEquals(requests.size-8,rebuilt.list("scenes").size)
        for(i in 0..9)assertEquals(1,requests.drop(8).count { it.toString().contains("片段${i}号") })
        assertFalse(requests.drop(8).any { it.toString().contains("片段10号") })
    }

    @Test fun roleRowsOpenProfileBeforeStartingChat() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val ctl=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val act=ctl.get()
        val main=shadowOf(Looper.getMainLooper())
        val engine=Engine(act.assets.open("engine.js").bufferedReader().use{it.readText()},::runNode)
        val vm=Tavern(act.application,engine,OkHttpClient())
        val recomposer=testRecomposer()
        fun settle() {
            Snapshot.sendApplyNotifications()
            repeat(400) {
                main.idleFor(20,TimeUnit.MILLISECONDS)
                if(!vm.busy){ main.idleFor(350,TimeUnit.MILLISECONDS); return }
                Thread.sleep(12)
            }
            fail(vm.notice)
        }
        fun click(label:String,dialog:Boolean=false) {
            val node=checkNotNull(findNode(act,label,dialog)){label}
            assertTrue(label,node.config[SemanticsActions.OnClick].action?.invoke()==true)
            settle()
        }
        try {
            settle()
            vm.updates.setAuto(false)
            val active=vm.role.str("id")
            vm.draft="保留草稿"
            val card=Cards.parse("""{"name":"云舟","first_mes":"旧开场","alternate_greetings":["再见，{{char}}"]}""".encodeToByteArray(),"旅人")
            val old=card.current().toString()
            vm.change { it.getJSONArray("roles").put(card) }
            settle()
            vm.tab=LibraryTab.ROLES
            act.setContent(parent=recomposer){ TavernTheme { Root(vm) } }
            settle()
            click("云舟")
            assertEquals(Screen.Profile,vm.screen)
            assertEquals("云舟",vm.role.name())
            assertEquals(active,vm.roles.first().str("id"))
            click("返回")
            assertEquals(Screen.Library,vm.screen)
            assertEquals(active,vm.role.str("id"))
            assertEquals("保留草稿",vm.draft)
            click("云舟")
            click("保存")
            assertEquals(Screen.Profile,vm.screen)
            assertNotNull(findNode(act,"保存成功"))
            assertEquals(active,vm.roles.first().str("id"))
            assertEquals(old,vm.role.list("chats").single().toString())
            click("返回")
            assertEquals(Screen.Library,vm.screen)
            assertEquals(active,vm.role.str("id"))
            click("云舟")
            val edit=checkNotNull(findNode(act,"云舟")).config[SemanticsActions.SetText]
            assertTrue(edit.action?.invoke(androidx.compose.ui.text.AnnotatedString("白云舟"))==true)
            settle()
            click("新会话")
            click("取消",true)
            assertEquals("云舟",vm.role.name())
            assertEquals(old,vm.role.list("chats").single().toString())
            click("新会话")
            click("再见，白云舟",true)
            click("开始",true)
            assertEquals(Screen.Chat,vm.screen)
            assertEquals("白云舟",vm.role.name())
            assertEquals(2,vm.role.list("chats").size)
            assertEquals(old,vm.role.list("chats")[1].toString())
            assertEquals("再见，白云舟",vm.role.current().list("messages").single().str("content"))
            assertEquals("",vm.draft)
            val history=vm.role.getJSONArray("chats").toString()
            vm.openPage(Screen.Profile)
            settle()
            click("保存")
            assertEquals(Screen.Profile,vm.screen)
            click("返回")
            assertEquals(Screen.Chat,vm.screen)
            assertEquals(history,vm.role.getJSONArray("chats").toString())
            vm.back()
            vm.openPage(Screen.Profile)
            settle()
            val name=checkNotNull(findNode(act,"")).config[SemanticsActions.SetText]
            assertTrue(name.action?.invoke(androidx.compose.ui.text.AnnotatedString("新旅人"))==true)
            settle()
            click("保存")
            assertEquals(Screen.Profile,vm.screen)
            assertFalse(vm.creatingRole)
            assertEquals("新旅人",vm.role.name())
            assertNotNull(findNode(act,"新会话"))
            click("保存")
            assertEquals(1,vm.roles.count { it.name()=="新旅人" })
            assertTrue(vm.role.list("chats").isEmpty())
        } finally {
            ctl.pause().stop().destroy()
            recomposer.cancel()
        }
    }

    @Test fun multiSelectCardsAndRecentChats() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val ctl=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val act=ctl.get()
        val main=shadowOf(Looper.getMainLooper())
        val engine=Engine(act.assets.open("engine.js").bufferedReader().use{it.readText()},::runNode)
        val vm=Tavern(act.application,engine,OkHttpClient())
        val recomposer=testRecomposer()
        fun settle() {
            Snapshot.sendApplyNotifications()
            repeat(400) {
                main.idleFor(20,TimeUnit.MILLISECONDS)
                if(!vm.busy){ main.idleFor(350,TimeUnit.MILLISECONDS); return }
                Thread.sleep(12)
            }
            fail(vm.notice)
        }
        fun click(label:String,dialog:Boolean=false,long:Boolean=false) {
            val node=checkNotNull(findNode(act,label,dialog)){label}
            val action=if(long)SemanticsActions.OnLongClick else SemanticsActions.OnClick
            assertTrue(label,node.config[action].action?.invoke()==true)
            settle()
        }
        try {
            settle()
            val kept=vm.role.getString("id")
            vm.change { db ->
                for(name in listOf("小/鱼","小:鱼")) {
                    val card=Cards.parse(JSONObject().put("name",name).put("first_mes","你好").toString().encodeToByteArray(),"旅人")
                    card.current().rows().put(JSONObject().put("role","user").put("content","不导出聊天"))
                    card.branch(1)
                    db.getJSONArray("roles").put(card)
                }
            }
            settle()
            val selected=vm.roles.drop(1).map { it.getString("id") }.toSet()
            val avatar=vm.avatar(selected.first())
            avatar.outputStream().use {
                Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG,90,it)
            }
            vm.tab=LibraryTab.ROLES
            act.setContent(parent=recomposer) { TavernTheme { Library(vm){} } }
            settle()
            click("小/鱼",long=true)
            assertNotNull(findNode(act,"已选 1"))
            click("导出")
            val save=shadowOf(act).nextStartedActivityForResult.intent
            assertEquals("application/json",save.type)
            val json=File(act.cacheDir,"one.json")
            shadowOf(act).receiveResult(save,android.app.Activity.RESULT_OK,android.content.Intent().setData(Uri.fromFile(json)))
            settle()
            var image:ByteArray?=null
            assertEquals("小/鱼",Cards.parse(json.readBytes(),"旅人"){image=it}.name())
            assertArrayEquals(avatar.readBytes(),image)
            click("小:鱼")
            assertNotNull(findNode(act,"已选 2"))
            assertTrue(findNode(act,"小:鱼")!!.config[SemanticsProperties.Selected])
            val view=act.window.decorView
            val screen=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            view.draw(Canvas(screen))
            File("build/reports/screens/role-selection.png").apply { parentFile!!.mkdirs() }
                .outputStream().use { screen.compress(Bitmap.CompressFormat.PNG,100,it) }
            screen.recycle()
            click("导出")
            val zipSave=shadowOf(act).nextStartedActivityForResult.intent
            assertEquals("application/zip",zipSave.type)
            val file=File(act.cacheDir,"selected.zip")
            shadowOf(act).receiveResult(zipSave,android.app.Activity.RESULT_OK,android.content.Intent().setData(Uri.fromFile(file)))
            settle()
            java.util.zip.ZipFile(file).use { zip ->
                assertEquals(2,zip.size())
                val names=zip.entries().asSequence().map { entry ->
                    assertFalse(entry.name.contains('/'))
                    val bytes=zip.getInputStream(entry).use { it.readBytes() }
                    assertFalse(bytes.decodeToString().contains("不导出聊天"))
                    Cards.parse(bytes,"旅人").name()
                }.toSet()
                assertEquals(setOf("小/鱼","小:鱼"),names)
            }
            click("删除")
            click("取消",dialog=true)
            assertEquals(3,vm.roles.size)
            click("删除")
            click("确认",dialog=true)
            assertEquals(kept,vm.roles.single().str("id"))
            assertFalse(avatar.exists())
            assertEquals(1,libraryRows(vm.roles,vm.settings,LibraryTab.RECENT,LibraryFilter.ALL,"").size)
            assertFalse(File(act.filesDir,"library.json").readText().contains("不导出聊天"))
            click(vm.role.name(),long=true)
            click("删除")
            click("确认",dialog=true)
            assertTrue(vm.roles.isEmpty())
            assertNotNull(findNode(act,"新建角色"))
            vm.importFile(Uri.fromFile(json),"auto")
            settle()
            assertEquals("小/鱼",vm.role.name())
            assertEquals(Screen.Profile,vm.screen)
            assertEquals(Screen.Library,vm.origin)
            assertTrue(vm.role.list("chats").isEmpty())
            vm.saveProfile(vm.role.profile().copyJson().put("first_mes","你好，{{user}}，我是{{char}}"),null)
            settle()
            assertEquals(Screen.Profile,vm.screen)
            assertEquals("保存成功",vm.notice)
            assertTrue(vm.role.list("chats").isEmpty())
            vm.saveProfile(vm.role.profile(),null,newGreeting=0)
            settle()
            assertEquals(Screen.Chat,vm.screen)
            assertEquals("你好，"+vm.settings.str("user")+"，我是小/鱼",vm.role.current().list("messages").single().str("content"))
            assertEquals(1,vm.role.list("chats").size)
            assertEquals(1,vm.role.current().rows().length())
            vm.change(Screen.Library) { db ->
                val first=db.list("roles").first()
                first.current().put("title","保留这段")
                first.newChat("旅人")
                first.current().put("title","出发")
                val other=Cards.parse("""{"name":"海星","first_mes":"晚安"}""".encodeToByteArray(),"旅人")
                other.current().put("title","晚风")
                db.getJSONArray("roles").put(other)
            }
            settle()
            vm.draft="草稿"
            vm.tab=LibraryTab.RECENT
            settle()
            click("小/鱼 · 出发",long=true)
            click("导出")
            val chatSave=shadowOf(act).nextStartedActivityForResult.intent
            assertTrue(chatSave.getStringExtra(android.content.Intent.EXTRA_TITLE)!!.endsWith(".jsonl"))
            val history=File(act.cacheDir,"one.jsonl")
            shadowOf(act).receiveResult(chatSave,android.app.Activity.RESULT_OK,android.content.Intent().setData(Uri.fromFile(history)))
            settle()
            assertEquals("小/鱼",JSONObject(history.readLines().first()).str("character_name"))
            click("海星 · 晚风")
            click("导出")
            val chatsSave=shadowOf(act).nextStartedActivityForResult.intent
            val histories=File(act.cacheDir,"chats.zip")
            shadowOf(act).receiveResult(chatsSave,android.app.Activity.RESULT_OK,android.content.Intent().setData(Uri.fromFile(histories)))
            settle()
            java.util.zip.ZipFile(histories).use { zip ->
                assertEquals(2,zip.size())
                val names=zip.entries().asSequence().map { entry ->
                    assertTrue(entry.name.endsWith(".jsonl"))
                    val lines=zip.getInputStream(entry).bufferedReader().use { it.readLines() }
                    assertEquals(2,lines.size)
                    JSONObject(lines.first()).str("character_name")
                }.toSet()
                assertEquals(setOf("小/鱼","海星"),names)
            }
            click("删除")
            click("确认",dialog=true)
            assertEquals(2,vm.roles.size)
            assertTrue(vm.draft.isEmpty())
            assertTrue(vm.avatar(vm.role.str("id")).exists())
            assertEquals("保留这段",vm.role.current().label())
            assertEquals(1,libraryRows(vm.roles,vm.settings,LibraryTab.RECENT,LibraryFilter.ALL,"").size)
            click("小/鱼 · 保留这段",long=true)
            click("删除")
            click("确认",dialog=true)
            assertTrue(libraryRows(vm.roles,vm.settings,LibraryTab.RECENT,LibraryFilter.ALL,"").isEmpty())
            assertEquals(2,libraryRows(vm.roles,vm.settings,LibraryTab.ROLES,LibraryFilter.ALL,"").size)
            vm.tab=LibraryTab.ROLES
            settle()
            assertNotNull(findNode(act,"0 段对话  ·  0 条世界书 · 0 条正则"))
            vm.select(1)
            settle()
            assertEquals("海星",vm.role.name())
            assertFalse(vm.role.current().optBoolean("hideFromRecent"))
            vm.importFile(Uri.fromFile(histories),"auto")
            settle()
            assertEquals(vm.notice,2,vm.roles.size)
            assertEquals("出发",vm.roles.single { it.name()=="小/鱼" }.current().label())
            assertEquals("晚风",vm.roles.single { it.name()=="海星" }.current().label())
            assertNull(vm.pendingBackup)
            vm.importFile(Uri.fromFile(history),"auto")
            settle()
            assertEquals("小/鱼",vm.role.name())
            assertEquals("出发",vm.role.current().label())
            vm.removeRoles(vm.roles.map {it.getString("id")}.toSet())
            settle()
            vm.importFile(Uri.fromFile(file),"auto")
            settle()
            assertEquals(vm.notice,setOf("小/鱼","小:鱼"),vm.roles.map{it.name()}.toSet())
            assertEquals(LibraryTab.ROLES,vm.tab)
            assertEquals(Screen.Profile,vm.screen)
            assertTrue(vm.roles.all { it.list("chats").isEmpty() })
            vm.back()
            assertEquals(Screen.Library,vm.screen)
            assertTrue(vm.avatar(vm.roles.single {it.name()=="小/鱼"}.str("id")).exists())
            val corrupt=File(act.cacheDir,"broken.zip")
            val before=File(act.filesDir,"library.json").readBytes()
            val icons=act.filesDir.listFiles()!!.filter{it.name.startsWith("avatar-")}.toSet()
            java.util.zip.ZipOutputStream(corrupt.outputStream()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("good.json"))
                zip.write(json.readBytes())
                zip.closeEntry()
                zip.putNextEntry(java.util.zip.ZipEntry("bad.json"))
                zip.write("{}".encodeToByteArray())
                zip.closeEntry()
            }
            vm.importFile(Uri.fromFile(corrupt),"auto")
            settle()
            assertTrue(vm.notice,vm.notice.startsWith("导入失败"))
            assertArrayEquals(before,File(act.filesDir,"library.json").readBytes())
            assertEquals(icons,act.filesDir.listFiles()!!.filter{it.name.startsWith("avatar-")}.toSet())
        } finally { ctl.pause().stop().destroy();recomposer.cancel() }
    }

    private fun request(address:String,main:Boolean=true,verb:String="GET")=object:WebResourceRequest {
        override fun getUrl():Uri=address.toUri()
        override fun isForMainFrame()=main
        override fun isRedirect()=false
        override fun hasGesture()=false
        override fun getMethod()=verb
        override fun getRequestHeaders()=mutableMapOf<String,String>()
    }

    @Test fun panelNavigationServesBundledDocument() {
        val ctl=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=ctl.get()
        val html=activity.assets.open("panel.html").bufferedReader().use{it.readText()}
        val session=PanelSession(html,"{}",Presets.starter("测试"),Screen.Chat)
        val events=mutableListOf<String>()
        val client=PanelClient(session,"{}"){events.add(it)}
        val view=createPanelWebView(activity,client)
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
                request("https://example.org/"),request("file:///android_asset/Seraphina.png"),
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
        val old=updated.list("roles").single().current()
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
        val recomposer=testRecomposer()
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
            fun find(text:String)=findNode(act,text)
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
        }
    }

    @Test fun chubTagTranslationCache()=runBlocking {
        val prefs=org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("translations",0)
        val requests=mutableListOf<List<String>>()
        val labels=ChubLabels(prefs) {
            requests.add(it)
            """{"0":"星际航行","1":"山间小屋"}"""
        }
        val input=listOf("Fantasy","中文","Interstellar travel","interstellar Travel","Cabin")
        labels.translate(input)
        labels.translate(input)
        assertEquals(listOf(listOf("Interstellar travel","Cabin")),requests)
        assertEquals("奇幻",labels.display("Fantasy"))
        assertEquals("fantasy",labels.original("#奇幻"))
        val restored=ChubLabels(prefs) { error("unexpected request") }
        restored.translate(input)
        assertEquals("",restored.status)
        assertEquals("星际航行",restored.display("INTERSTELLAR TRAVEL"))
        assertEquals("cabin",restored.original("山间小屋"))
        restored.translate(listOf("new tag"))
        assertEquals("new tag",restored.display("new tag"))
        assertTrue(restored.status.isNotEmpty())
    }

    @Test fun libraryToConversation() {
        // Advance frames with idleFor so the looping marquee never blocks the test looper.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val ctl=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val act=ctl.get()
        val main=shadowOf(Looper.getMainLooper())
        val engine=Engine(act.assets.open("engine.js").bufferedReader().use{it.readText()},::runNode)
        var attempt=0
        var sentPrompt=""
        var sentBody=""
        val translations=java.util.concurrent.atomic.AtomicInteger()
        val translateInBackground=java.util.concurrent.CountDownLatch(1)
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            val req=chain.request()
            val request=okio.Buffer().also { req.body?.writeTo(it) }.readUtf8()
            if(request.isNotBlank() && JSONObject(request).str("model")=="translation-test") {
                if(translations.incrementAndGet()==2)return@addInterceptor Response.Builder().request(req)
                    .protocol(Protocol.HTTP_1_1).code(429).message("Busy")
                    .body("insufficient_quota private-server-error".toResponseBody("text/plain".toMediaType())).build()
                if(translations.get()==3)check(translateInBackground.await(20,TimeUnit.SECONDS))
                val body=JSONObject(request)
                assertTrue(body.getJSONArray("messages").getJSONObject(0).str("content").contains("to en."))
                val input=JSONObject(body.getJSONArray("messages").getJSONObject(1).str("content"))
                val texts=input.getJSONObject("texts")
                for(k in texts.keys().asSequence().toList())texts.put(k,when(texts.str(k)) {
                    "灯塔守望者" -> "Keeper"
                    "欢迎来到海边。" -> "Welcome."
                    "雾港" -> "Fog Harbor"
                    "一段从海边开始的旅程" -> "A seaside journey"
                    else -> texts.str(k)
                })
                val reply=JSONObject().put("texts",texts).toString()
                val msg=JSONObject().put("message",JSONObject().put("content",reply))
                return@addInterceptor Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(JSONObject().put("choices",org.json.JSONArray().put(msg)).toString().toResponseBody("application/json".toMediaType())).build()
            }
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
        val shared=TranslationOptions(model="translation-test",target="en",engine=TranslationEngine.BAIDU_LLM)
        val prefs=act.getSharedPreferences("chub_translation",0)
        shared.save(prefs)
        prefs.edit().putString("baiduAppId","123").putString("baiduSecret","mock").apply()
        val vm=Tavern(act.application,engine,http)
        assertEquals(shared,vm.chubTranslation)
        assertEquals(shared,vm.cardTranslation)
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
            val view=if(sheet) activeDialog().window!!.decorView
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
        val demo=vm.roles.single()
        assertEquals("Seraphina",demo.name())
        assertEquals("OtisAlejandro",demo.profile().str("creator"))
        assertEquals(4,demo.list("world").size)
        assertTrue(demo.profile().str("description").isNotBlank())
        val opening=demo.current().list("messages").single().str("content")
        assertTrue(opening.startsWith("*You wake with a start"))
        assertEquals(demo.greet("旅人"),opening)
        val portrait=android.graphics.BitmapFactory.decodeFile(vm.avatar(demo.str("id")).path)
        assertNotNull(portrait)
        assertEquals(400,portrait.width)
        assertEquals(600,portrait.height)
        portrait.recycle()
        val themeSheet = mutableStateOf(false)
        assertTrue(vm.updates.automatic)
        vm.updates.setAuto(false) // Keep tests offline.
        assertFalse(UpdateChecker(act,CoroutineScope(Dispatchers.Main)).automatic)
        lateinit var appearance: Appearance
        val catalogRequests=mutableListOf<ChubQuery>()
        var accountVisible=false
        var accountTitle="账号榜单"
        act.setContent { TavernTheme {
            appearance=LocalAppearance.current
            if(vm.screen==Screen.Chub) {
                CompositionLocalProvider(androidx.compose.ui.platform.LocalInspectionMode provides true) {
                    ChubPage(vm,download={entry->
                        val raw=JSONObject().put("name",entry.title).put("first_mes","欢迎来到海边。")
                            .put("personality","沉静").put("scenario","灯塔下").put("mes_example","示例文本")
                        val role=Cards.parseRole(raw.toString().encodeToByteArray()).put("chubPath",entry.path)
                        role.put("world",org.json.JSONArray().put(JSONObject().put("content","雾港")
                            .put("key",org.json.JSONArray().put("雾港")).put("disable",true)))
                        val bytes=java.io.ByteArrayOutputStream()
                        Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG,100,bytes)
                        ChubDownload(role,bytes.toByteArray())
                    }) { query,finish ->
                        androidx.compose.runtime.LaunchedEffect(query) {
                            catalogRequests.add(query)
                            if(query.tagDirectory) {
                                finish(ChubResults(emptyList(),query.page==1,"",topics=listOf("Fantasy","Horror","Adventure")),"")
                                return@LaunchedEffect
                            }
                            if(query.sort==ChubSort.RECENT) {
                                finish(null,"站点暂不可用")
                                return@LaunchedEffect
                            }
                            val first=if(accountVisible)accountTitle else "灯塔守望者"
                            val cards=listOf(first,"星海旅人","森林来信").mapIndexed { i,name ->
                                ChubEntry("sample/role$i",name,"一段从海边开始的旅程。",listOf("Ocean","Fantasy","Adventure"),likes="46",downloads="121",tokens="980")
                            }
                            finish(ChubResults(cards,query.page==1,query.sort.siteLabel,accountVisible),"")
                        }
                    }
                }
            } else Root(vm)
            if(themeSheet.value) AppearanceSheet { themeSheet.value=false }
        } }
        paint("home")
        assertEquals(LibraryTab.RECENT,vm.tab)
        vm.tab=LibraryTab.ROLES
        vm.search="Seraphina"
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
        fun press(label:String,dialog:Boolean=true,popup:Boolean=false) {
            val node=checkNotNull(findNode(act,label,dialog,popup)){label}
            assertTrue(label,node.config[SemanticsActions.OnClick].action?.invoke()==true)
            Snapshot.sendApplyNotifications()
            main.idleFor(400,TimeUnit.MILLISECONDS)
        }
        fun systemBack() {
            act.onBackPressedDispatcher.onBackPressed()
            Snapshot.sendApplyNotifications()
            main.idleFor(400,TimeUnit.MILLISECONDS)
        }
        fun awaitBrowserRows() {
            repeat(100) {
                Snapshot.sendApplyNotifications()
                main.idleFor(40,TimeUnit.MILLISECONDS)
                if(findNode(act,"#海洋")!=null)return
            }
            fail("Missing browser rows for "+catalogRequests.last())
        }
        fun assertBrowserHome() {
            assertEquals(Screen.Chub,vm.screen)
            awaitBrowserRows()
            assertEquals(ChubQuery(),catalogRequests.last())
            assertNotNull(findNode(act,"第 1 页"))
            assertNull(findNode(act,"清除条件"))
            assertNull(findNode(act,"清空"))
        }
        press("关于",false)
        paint("about",sheet=true)
        assertNotNull(findNode(act,"关于地摊",true))
        assertNotNull(findNode(act,"MITNC-1.1",true))
        press("项目许可证")
        paint("project-license",sheet=true)
        val license=act.assets.open("licenses/Ditan.txt").bufferedReader().use { it.readText() }
        assertEquals(File("../LICENSE").readText(),license)
        assertTrue(license.contains("SPDX-License-Identifier: LicenseRef-MITNC-1.1"))
        assertNotNull(findNode(act,license,true))
        press("返回")
        val repository="https://github.com/zhzipu/Ditan"
        assertNotNull(findNode(act,repository,true))
        press("复制链接")
        assertEquals(repository,act.getSystemService(android.content.ClipboardManager::class.java)
            .primaryClip!!.getItemAt(0).text.toString())
        press("GitHub 项目主页")
        assertEquals(repository,shadowOf(act).nextStartedActivity.dataString)
        press("关闭")
        press("会话默认设置",false)
        press("正则")
        assertNotNull(findNode(act,"默认正则",true))
        press("压缩")
        paint("compression",sheet=true)
        assertNotNull(findNode(act,"长对话压缩（实验性）",true))
        val originalModel=vm.settings.str("model")
        press("获取模型")
        for(i in 0..100) {
            main.idleFor(40,TimeUnit.MILLISECONDS)
            if(findNode(act,"选择压缩模型",true)!=null)break
            Thread.sleep(10)
        }
        press("test-model")
        assertNotNull(findNode(act,"test-model",true))
        press("跟随对话模型")
        assertNull(findNode(act,"test-model",true))
        press("选择模型")
        press("test-model")
        press("保存")
        settle()
        assertEquals("test-model",vm.settings.getJSONObject("compression").str("model"))
        assertEquals(originalModel,vm.settings.str("model"))
        assertEquals("translation-test",vm.chubTranslation.model)
        val banner=checkNotNull(findNode(act,"低价AI中转站，稳定，便宜，全面"))
        assertTrue(banner.config[SemanticsActions.OnClick].action?.invoke()==true)
        assertEquals("https://api.astrainy.com/sign-up?aff=ddWN",shadowOf(act).nextStartedActivity.dataString)
        vm.back()
        paint("home-after-settings")
        assertNull(findNode(act,"发现"))
        for(tab in LibraryTab.entries) {
            if(vm.tab!=tab)press(tab.label,false)
            val entry=checkNotNull(findNode(act,"新建角色")) { tab.label }
            assertNull(entry.config.getOrNull(SemanticsProperties.Text))
            press("新建角色",false)
            assertNotNull(findNode(act,"获取",popup=true))
            press("新建",false,popup=true)
            assertEquals(Screen.Profile,vm.screen)
            vm.back()
            Snapshot.sendApplyNotifications()
            main.idleFor(400,TimeUnit.MILLISECONDS)
            assertEquals(tab,vm.tab)
        }
        paint("chub-entry")
        press("新建角色",false)
        press("获取",false,popup=true)
        assertEquals(Screen.Chub,vm.screen)
        paint("chub-list")
        assertNotNull(findNode(act,"灯塔守望者"))
        assertNull(findNode(act,"打开官网"))
        fun waitTranslation(label:String,dialog:Boolean) {
            for(i in 0..150) {
                main.idleFor(40,TimeUnit.MILLISECONDS)
                if(findNode(act,label,dialog)!=null)return
                Thread.sleep(10)
            }
            fail("Missing translation: $label")
        }
        assertEquals(0,translations.get())
        press("翻译设置",false)
        assertNotNull(findNode(act,"浏览器翻译设置",true))
        press("翻译模式")
        press("百度大模型翻译")
        assertNotNull(findNode(act,"测试连接",true))
        assertNull(findNode(act,"获取模型",true))
        press("翻译模式")
        press("百度机器翻译")
        assertNotNull(findNode(act,"百度机器翻译",true))
        press("翻译模式")
        press("兼容接口")
        assertNull(findNode(act,"测试连接",true))
        press("自动翻译名称和简介")
        paint("chub-translation-settings",sheet=true)
        press("应用")
        val browserOptions=shared.copy(engine=TranslationEngine.MODEL,enabled=true)
        assertEquals(browserOptions,vm.chubTranslation)
        assertEquals(shared,vm.cardTranslation)
        waitTranslation("Keeper",false)
        assertNotNull(findNode(act,"A seaside journey。"))
        assertEquals(1,translations.get())
        press("Keeper",false)
        paint("chub-before-translate",sheet=true)
        assertNotNull(findNode(act,"Keeper",true))
        assertNotNull(findNode(act,"A seaside journey。",true))
        assertNotNull(findNode(act,"欢迎来到海边。",true))
        assertNotNull(findNode(act,"导入原文并编辑",true))
        assertEquals(1,translations.get())
        assertNotNull(findNode(act,"查看原页",true))
        assertNull(findNode(act,"翻译角色卡",true))
        press("导入原文并编辑")
        settle()
        assertEquals(Screen.Profile,vm.screen)
        assertEquals(0,vm.role.getJSONArray("chats").length())
        val originalChat=vm.role.getJSONArray("chats").toString()
        val originalRoleId=vm.role.str("id")
        paint("profile-before-translation")
        press("翻译角色卡",false)
        assertNotNull(findNode(act,"百度大模型翻译",true))
        assertNull(findNode(act,"Agent 自动填入（实验性）",true))
        press("翻译设置")
        assertNotNull(findNode(act,"整卡翻译设置",true))
        assertNull(findNode(act,"自动翻译名称和简介",true))
        assertNull(findNode(act,"列表翻译缓存",true))
        press("翻译模式")
        press("兼容接口")
        press("应用")
        assertEquals(browserOptions,vm.chubTranslation)
        assertEquals(browserOptions.copy(enabled=false),vm.cardTranslation)
        paint("profile-translate-confirm",sheet=true)
        assertFalse(vm.cardAgent)
        press("Agent 自动填入（实验性）")
        assertTrue(vm.cardAgent)
        paint("profile-translate-agent",sheet=true)
        press("Agent 自动填入（实验性）")
        assertFalse(vm.cardAgent)
        assertNotNull(findNode(act,"翻译范围",true))
        assertNotNull(findNode(act,"6/6",true))
        press("取消全选")
        assertNotNull(findNode(act,"请至少选择一项",true))
        assertTrue(SemanticsProperties.Disabled in findNode(act,"开始翻译",true)!!.config)
        press("全选")
        press("性格")
        press("场景")
        press("对话示例")
        assertNotNull(findNode(act,"3/6",true))
        press("开始翻译")
        waitTranslation("重试翻译",true)
        assertEquals(setOf(CardPart.NAME,CardPart.GREETING,CardPart.WORLD),vm.cardTranslations.tasks.single().selection)
        assertNotNull(findNode(act,"2/6",true))
        press("预览并应用已完成项")
        assertNotNull(findNode(act,"Keeper",true))
        press("应用到编辑页")
        assertEquals("灯塔守望者",vm.role.name())
        press("继续翻译（2 项待译）",false)
        assertNotNull(findNode(act,"2/6",true))
        assertNotNull(findNode(act,"HTTP 429 · 额度不足，请检查账户余额",true))
        assertEquals(2,translations.get())
        paint("chub-translation-retry",sheet=true)
        press("重试翻译")
        waitTranslation("后台翻译",true)
        press("后台翻译")
        assertTrue(vm.cardTranslations.tasks.single().running)
        press("返回",false)
        assertBrowserHome()
        press("返回",false)
        assertEquals(Screen.Library,vm.screen)
        assertEquals(LibraryTab.ROLES,vm.tab)
        assertTrue(libraryRows(vm.roles,vm.settings,LibraryTab.RECENT,LibraryFilter.ALL,"灯塔守望者").isEmpty())
        paint("home-translation-running")
        press("翻译任务",false)
        waitTranslation("暂停翻译",true)
        paint("chub-translation-queue",sheet=true)
        translateInBackground.countDown()
        waitTranslation("en · 翻译完成",true)
        press("角色设定")
        settle()
        waitTranslation("查看译文",false)
        assertEquals(Screen.Profile,vm.screen)
        assertEquals(3,translations.get())
        press("查看译文",false)
        paint("profile-translated",sheet=true)
        assertNotNull(findNode(act,"Keeper",true))
        assertNotNull(findNode(act,"Welcome.",true))
        press("查看原文")
        assertNotNull(findNode(act,"灯塔守望者",true))
        assertNotNull(findNode(act,"欢迎来到海边。",true))
        press("查看译文")
        press("应用到编辑页")
        assertEquals("灯塔守望者",vm.role.name())
        assertEquals(originalChat,vm.role.getJSONArray("chats").toString())
        paint("profile-translation-draft")
        press("保存",false)
        settle()
        assertEquals(Screen.Profile,vm.screen)
        assertEquals("保存成功",vm.notice)
        assertTrue(vm.role.list("chats").isEmpty())
        assertEquals("Keeper",vm.role.name())
        assertEquals("Welcome.",vm.role.profile().str("first_mes"))
        assertEquals("沉静",vm.role.profile().str("personality"))
        assertEquals("灯塔下",vm.role.profile().str("scenario"))
        assertEquals("示例文本",vm.role.profile().str("mes_example"))
        assertEquals("Fog Harbor",vm.role.list("world").single().str("content"))
        assertEquals("雾港",vm.role.list("world").single().getJSONArray("key").getString(0))
        assertTrue(vm.role.list("world").single().getBoolean("disable"))
        assertTrue(vm.cardTranslations.tasks.isEmpty())
        press("保存",false)
        settle()
        assertEquals("保存成功",vm.notice)
        assertTrue(vm.role.list("chats").isEmpty())
        press("新会话",false)
        settle()
        assertEquals(Screen.Chat,vm.screen)
        val afterTranslation=vm.role.list("chats")
        assertEquals(1,afterTranslation.size)
        val greeting=vm.role.current().list("messages").single()
        assertEquals("assistant",greeting.str("role"))
        assertEquals("Welcome.",greeting.str("content"))
        assertEquals(originalRoleId,vm.role.str("id"))
        assertTrue(vm.cardTranslations.tasks.isEmpty())
        val savedChats=vm.role.getJSONArray("chats").toString()
        vm.saveProfile(vm.role.profile().copyJson().put("first_mes","Updated."),null)
        settle()
        assertEquals("Updated.",vm.role.profile().str("first_mes"))
        assertEquals(savedChats,vm.role.getJSONArray("chats").toString())
        vm.removeRole()
        settle()
        vm.tab=LibraryTab.ROLES
        catalogRequests.clear()
        vm.openPage(Screen.Chub)
        waitTranslation("Keeper",false)
        press("Keeper",false)
        waitTranslation("欢迎来到海边。",true)
        assertNotNull(findNode(act,"Keeper",true))
        assertNotNull(findNode(act,"A seaside journey。",true))
        assertNull(findNode(act,"查看译文",true))
        assertEquals(3,translations.get())
        press("关闭")
        press("翻译设置",false)
        waitTranslation("已缓存 3 条",true)
        paint("chub-translation-cache",sheet=true)
        press("清空缓存")
        press("确认")
        waitTranslation("已缓存 0 条",true)
        press("关闭")
        waitTranslation("灯塔守望者",false)
        assertEquals(3,translations.get())
        press("翻译设置",false)
        press("自动翻译名称和简介")
        press("翻译模式")
        press("百度机器翻译")
        press("目标语言")
        press("简体中文")
        press("应用")
        val baiduBrowser=shared.copy(engine=TranslationEngine.BAIDU_NMT,target="zh-Hans")
        assertEquals(baiduBrowser,vm.chubTranslation)
        assertEquals(browserOptions.copy(enabled=false),vm.cardTranslation)
        assertEquals(3,translations.get())
        press("灯塔守望者",false)
        paint("chub-detail",sheet=true)
        assertNull(findNode(act,"查看译文",true))
        assertEquals(3,translations.get())
        assertNotNull(findNode(act,"欢迎来到海边。",true))
        press("关闭")
        press("下一页",false)
        assertNotNull(findNode(act,"第 2 页"))
        press("上一页",false)
        assertNotNull(findNode(act,"灯塔守望者"))
        assertEquals(listOf(1,2),catalogRequests.map { it.page })
        press("下一页",false)
        assertNotNull(findNode(act,"第 2 页"))
        press("登录",false)
        val decor=act.window.decorView as android.view.ViewGroup
        fun accountView()=decor.descendants.filterIsInstance<android.webkit.WebView>().single()
        val login=accountView()
        assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT,login.layoutParams.height)
        assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT,login.layoutParams.width)
        assertEquals(Chub.login,shadowOf(login).lastLoadedUrl)
        assertTrue(login.settings.domStorageEnabled)
        assertTrue(login.settings.javaScriptEnabled)
        assertTrue(login.settings.useWideViewPort)
        assertTrue(login.settings.loadWithOverviewMode)
        assertFalse(login.settings.allowFileAccess)
        assertFalse(login.settings.allowContentAccess)
        assertFalse(login.isSaveEnabled)
        assertEquals(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW,login.settings.mixedContentMode)
        val unavailable=android.webkit.WebResourceResponse("text/plain","UTF-8",503,"Unavailable",emptyMap(),null)
        val failedHint="Chub 的部分网页资源加载失败。如果页面空白，请点右上角刷新。"
        login.webViewClient.onReceivedHttpError(login,request("${Chub.origin}/icon.png",false),unavailable)
        settle()
        assertNull(findNode(act,failedHint))
        login.webViewClient.onReceivedHttpError(login,request("${Chub.origin}/login.js?v=1",false),unavailable)
        settle()
        assertNotNull(findNode(act,failedHint))
        press("重新加载登录页",false)
        val retry=accountView()
        assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT,retry.layoutParams.height)
        assertEquals(Chub.login,shadowOf(retry).lastLoadedUrl)
        assertEquals(android.webkit.WebSettings.LOAD_NO_CACHE,retry.settings.cacheMode)
        retry.webViewClient.onPageFinished(retry,Chub.login)
        assertEquals(android.webkit.WebSettings.LOAD_DEFAULT,retry.settings.cacheMode)
        settle()
        assertNull(findNode(act,failedHint))
        accountVisible=true
        press("完成",false)
        paint("chub-account")
        assertEquals(listOf(1,2,1),catalogRequests.map { it.page })
        assertNotNull(findNode(act,"Chub · 跟随账号设置"))
        assertNotNull(findNode(act,"账号榜单"))
        assertNull(findNode(act,"灯塔守望者"))
        press("下一页",false)
        awaitBrowserRows()
        assertEquals(listOf(1,2,1,2),catalogRequests.map { it.page })
        assertNotNull(findNode(act,"账号榜单"))
        press("账号",false)
        assertEquals(Chub.origin,shadowOf(accountView()).lastLoadedUrl)
        accountTitle="更新后的榜单"
        press("完成",false)
        awaitBrowserRows()
        assertEquals(1,catalogRequests.last().page)
        assertNotNull(findNode(act,"更新后的榜单"))
        assertNull(findNode(act,"账号榜单"))
        press("#海洋",false)
        awaitBrowserRows()
        press("账号",false)
        accountVisible=false
        press("完成",false)
        paint("chub-signed-out")
        assertNotNull(findNode(act,"登录"))
        assertNotNull(findNode(act,"灯塔守望者"))
        assertNull(findNode(act,"更新后的榜单"))
        assertEquals(listOf("Ocean"),catalogRequests.last().tags.include)
        press("清除条件",false)
        press("最新更新",false)
        paint("chub-error")
        assertNotNull(findNode(act,"站点暂不可用"))
        press("人气",false)
        assertNotNull(findNode(act,"第 1 页"))
        paint("chub-popular")
        assertNotNull(findNode(act,"灯塔守望者"))
        press("#海洋",false)
        assertEquals(listOf("Ocean"),catalogRequests.last().tags.include)
        press("标签",false)
        paint("chub-tags-open",sheet=true)
        assertTrue(catalogRequests.last().tagDirectory)
        press("奇幻")
        press("匹配任一包含标签")
        press("排除")
        press("恐怖")
        paint("chub-tags",sheet=true)
        press("应用")
        assertEquals(listOf("Ocean","Fantasy"),catalogRequests.last().tags.include)
        assertTrue(catalogRequests.last().tags.any)
        assertEquals(listOf("Horror"),catalogRequests.last().tags.exclude)
        press("筛选",false)
        press("带世界书")
        press("多个开场白")
        paint("chub-filters",sheet=true)
        press("应用")
        assertTrue(catalogRequests.last().filters.lore && catalogRequests.last().filters.greetings)
        press("下一页",false)
        assertEquals(2,catalogRequests.last().page)
        assertEquals(listOf("Horror"),catalogRequests.last().tags.exclude)
        systemBack()
        assertBrowserHome()
        val searchField=checkNotNull(findNode(act,"")).config[SemanticsActions.SetText]
        assertTrue(searchField.action?.invoke(androidx.compose.ui.text.AnnotatedString("灯塔"))==true)
        settle()
        press("搜索",false)
        assertEquals("灯塔",catalogRequests.last().search)
        systemBack()
        assertBrowserHome()
        press("#海洋",false)
        press("清除条件",false)
        assertEquals(ChubTags(),catalogRequests.last().tags)
        assertEquals(ChubFilters(),catalogRequests.last().filters)
        assertEquals(1,catalogRequests.last().page)
        systemBack()
        assertEquals(Screen.Library,vm.screen)
        assertEquals(LibraryTab.ROLES,vm.tab)
        vm.tab=LibraryTab.RECENT
        vm.openPage(Screen.Model)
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
        vm.draft="Tell me about this forest."
        vm.showPreview()
        paint("preview")
        assertTrue(vm.notice,vm.preview.getJSONArray("active").toString().contains("eldoria"))
        vm.back()
        vm.send()
        paint("reply")
        assertEquals(vm.notice,"回复2",vm.role.current().rows().getJSONObject(2).str("content"))
        vm.send(Generation.REGENERATE)
        settle()
        assertEquals(vm.notice,"回复3",vm.role.current().rows().getJSONObject(2).str("content"))
        assertTrue(sentBody.contains("Tell me about this forest."))
        assertFalse(sentBody.contains("回复2"))
        vm.send(Generation.REGENERATE)
        settle()
        assertEquals("回复3",vm.role.current().rows().getJSONObject(2).str("content"))
        assertTrue(sentBody.contains("Tell me about this forest."))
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
        val scriptFixture=Cards.parseRole(File("src/test/resources/nanzhi.json").readBytes())
        vm.editRole {
            it.put("scripts",scriptFixture.getJSONArray("scripts"))
            it.list("scripts").first().put("enabled",true)
        }
        settle()
        vm.runScript(0,"签到")
        settle()
        assertEquals(1,vm.role.current().getJSONObject("vars").getInt("visits"))
        vm.screen=Screen.Preset
        val file=File(act.cacheDir,"preset.json")
        val before=vm.settings.toString()
        file.writeText("""{"name":"未知文件"}""")
        vm.importFile(Uri.fromFile(file),"auto")
        settle()
        assertTrue(vm.notice,vm.notice.startsWith("导入失败"))
        assertEquals(before,vm.settings.toString())
        vm.notice=""
        val sample=System.getenv("SAMPLE")
        if(sample!=null)File(sample).copyTo(file,true) else file.writeText(Presets.starter("日常对话").toString())
        vm.importFile(android.net.Uri.fromFile(file),"auto")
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
        vm.importFile(Uri.fromFile(pic),"auto")
        settle()
        assertEquals(vm.notice,"望舒",vm.role.name())
        assertEquals(Screen.Profile,vm.screen)
        assertTrue(vm.role.list("chats").isEmpty())
        paint("local-import-editor")
        assertNotNull(findNode(act,"望舒"))
        assertNotNull(findNode(act,"灯塔有光"))
        press("保存",false)
        settle()
        assertEquals(Screen.Profile,vm.screen)
        assertTrue(vm.role.list("chats").isEmpty())
        press("新会话",false)
        settle()
        assertEquals(Screen.Chat,vm.screen)
        assertEquals(1,vm.role.list("chats").size)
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
        vm.importFile(Uri.fromFile(book),"auto")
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
        val demoAvatar=vm.avatar(demo.str("id"))
        val demoPicture=demoAvatar.readBytes()
        vm.backupSelection=Part.entries.toSet()
        appearance.enableNativeCards(true)
        appearance.enableReadFromStart(false)
        vm.exportBackup(backupUri,appearance)
        settle()
        assertTrue(vm.notice,backupFile.length()>0)
        vm.editRole { it.profile().put("name","临时修改") }
        settle()
        assertTrue(fileAvatar.delete())
        assertTrue(demoAvatar.delete())
        appearance.choose(NightMode.LIGHT,Palette.AMBER)
        appearance.enableNativeCards(false)
        appearance.enableReadFromStart(true)
        vm.importFile(backupUri,"auto")
        settle()
        val inspected=requireNotNull(vm.pendingBackup){vm.notice}
        assertEquals(Part.entries.toSet(),inspected.parts)
        assertEquals("2 张",inspected.summary(Part.AVATARS))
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
        assertArrayEquals(demoPicture,demoAvatar.readBytes())
        val rules=File(act.cacheDir,"rules.dat")
        rules.writeText("""[{"findRegex":"风铃","replaceString":"灯塔"}]""")
        vm.importFile(Uri.fromFile(rules),"auto")
        settle()
        assertEquals(vm.notice,"风铃",vm.role.list("rules").last().str("findRegex"))
        assertEquals(NightMode.DARK,appearance.mode)
        assertEquals(Palette.OCEAN,appearance.palette)
        assertTrue(appearance.nativeCards)
        assertFalse(appearance.readFromStart)
        appearance.enableNativeCards(false)
        assertFalse(inspected.file.exists())
        assertEquals(1,WorldBooks.inScope(vm.settings,true).size)
        assertTrue(vm.role.current().rows().length()>0)
        assertEquals(2,vm.roles.size)
        val reopenedBackup=Tavern(act.application,engine,http)
        repeat(400) { if(reopenedBackup.busy){main.idleFor(20,TimeUnit.MILLISECONDS);Thread.sleep(15)} }
        assertEquals("望舒",reopenedBackup.role.name())
        vm.openPage(Screen.Chub)
        paint("chub-import")
        paint("chub-import-ready")
        press("#海洋",false)
        assertEquals(listOf("Ocean"),catalogRequests.last().tags.include)
        awaitBrowserRows()
        press("灯塔守望者",false)
        paint("chub-before-import",sheet=true)
        press("导入并编辑")
        settle()
        assertEquals(vm.notice,Screen.Profile,vm.screen)
        assertEquals("灯塔守望者",vm.role.name())
        assertEquals("sample/role0",vm.role.str("chubPath"))
        assertTrue(vm.avatar(vm.role.str("id")).isFile)
        assertEquals(3,vm.roles.size)
        assertTrue(vm.role.list("chats").isEmpty())
        val savedRoleId=vm.role.str("id")
        systemBack()
        assertBrowserHome()
        assertNotNull(findNode(act,"#1  ·  @sample  ·  已导入"))
        systemBack()
        assertEquals(Screen.Library,vm.screen)
        val afterRestart=Tavern(act.application,engine,http)
        assertEquals(baiduBrowser,afterRestart.chubTranslation)
        assertEquals(browserOptions.copy(enabled=false),afterRestart.cardTranslation)
        assertTrue(afterRestart.baiduCredentials.configured)
        repeat(400) { if(afterRestart.busy){main.idleFor(20,TimeUnit.MILLISECONDS);Thread.sleep(15)} }
        assertEquals(savedRoleId,afterRestart.role.str("id"))
        assertNull(afterRestart.role.currentOrNull())
        assertEquals("",afterRestart.notice)
        press("灯塔守望者",false)
        settle()
        assertEquals(Screen.Profile,vm.screen)
        assertEquals(savedRoleId,vm.role.str("id"))
        press("保存",false)
        settle()
        assertEquals(Screen.Profile,vm.screen)
        assertTrue(vm.role.list("chats").isEmpty())
        press("新会话",false)
        settle()
        assertEquals(Screen.Chat,vm.screen)
        assertEquals("欢迎来到海边。",vm.role.list("chats").single().list("messages").single().str("content"))
        val firstChat=vm.role.current().toString()
        val source=translationSource(vm.role)
        val task=CardTranslationTask(savedRoleId,source,source.toString(),TranslationOptions())
        task.result=source.copyJson().also { it.profile().put("first_mes","Welcome.") }
        vm.openPage(Screen.Profile)
        settle()
        vm.saveProfile(task.result!!.profile(),task)
        settle()
        assertEquals(Screen.Profile,vm.screen)
        assertEquals(firstChat,vm.role.list("chats").single().toString())
        assertEquals("Welcome.",vm.role.profile().str("first_mes"))
        vm.saveProfile(vm.role.profile(),null,newGreeting=0)
        settle()
        assertEquals(2,vm.role.list("chats").size)
        assertEquals(firstChat,vm.role.list("chats")[1].toString())
        assertEquals("Welcome.",vm.role.current().list("messages").single().str("content"))
        val chatsBeforeReset=vm.role.getJSONArray("chats").toString()
        vm.openRoleProfile(savedRoleId)
        settle()
        press("清空翻译",false)
        press("确认")
        settle()
        assertEquals(source.toString(),translationSource(vm.role).toString())
        assertEquals(chatsBeforeReset,vm.role.getJSONArray("chats").toString())
        assertFalse(vm.role.has(TRANSLATION_STATE))
        appearance.choose(NightMode.SYSTEM,Palette.PINE)
        ctl.pause().stop().destroy()
    }
}
