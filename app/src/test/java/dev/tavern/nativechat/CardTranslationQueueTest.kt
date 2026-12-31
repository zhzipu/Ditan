package dev.tavern.nativechat

import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class CardTranslationQueueTest {
    @Test fun liveToolCheckpointsRecoverBothCompleteAndPartialFields()=runBlocking {
        val app=RuntimeEnvironment.getApplication()
        val opts=TranslationOptions(model="test",target="zh")
        val card=Cards.parseRole("""{"name":"Lina","first_mes":"Welcome","description":"First. Next."}""".encodeToByteArray())
        val id=card.getString("id")
        val queue=CardTranslationQueue(app,this)
        val waiting=CompletableDeferred<Unit>()
        fun input(messages:org.json.JSONArray)=JSONObject(messages.getJSONObject(1).str("content")).list("pending")
        fun call(field:JSONObject,vararg texts:String):JSONObject {
            val data=JSONObject().put("field",field.str("field")).put("texts",org.json.JSONArray(texts.toList()))
            return JSONObject().put("type","function").put("function",JSONObject()
                .put("name","submit_translation").put("arguments",data.toString()))
        }
        val agent=CardFillAgent(opts) { messages,_,emit->
            val fields=input(messages)
            emit(call(fields[0],"欢迎"))
            emit(call(fields[1],"第一。","{{broken}}"))
            waiting.complete(Unit)
            awaitCancellation()
        }
        val selected=setOf(CardPart.GREETING,CardPart.DESCRIPTION)
        queue.start(card,card.profile(),ChubTranslator(opts,agent=agent){_,_->error("unexpected fallback")},selection=selected)
        withTimeout(10000){waiting.await()}
        val snapshot=TranslationStore(app).use { it.load(setOf(id)).single() }
        assertEquals(setOf(CardPart.GREETING),snapshot.completed)
        assertEquals("欢迎",snapshot.ready!!.profile().str("first_mes"))
        assertEquals("First. Next.",snapshot.ready!!.profile().str("description"))
        assertEquals("第一。",snapshot.draft.fragments.values.single().values.single())
        assertEquals(SegmentCount(1,2),snapshot.draft.counts[CardPart.DESCRIPTION])
        queue.find(id)!!.cancel()
        queue.find(id)!!.job!!.join()
        queue.close()

        val edited=card.copyJson()
        snapshot.recordOn(edited)
        edited.put("profile",snapshot.applyProfile(edited.profile()))
        val applied=CardTranslationTask(id,translationSource(edited),"",opts)
        applied.resumeSaved(edited)
        assertEquals(snapshot.draft.fragments,applied.draft.fragments)
        val reopened=CardTranslationQueue(app,this)
        reopened.restore(setOf(id))
        assertEquals(snapshot.draft.fragments,reopened.find(id)!!.draft.fragments)
        val retry=CardFillAgent(opts) { messages,_,emit->
            val field=input(messages).single()
            assertEquals("""["Next."]""",field.getJSONArray("texts").toString())
            emit(call(field,"继续。"))
        }
        reopened.start(card,card.profile(),ChubTranslator(opts,agent=retry){_,_->error("unexpected fallback")},resume=true)
        val task=reopened.find(id)!!
        task.job!!.join()
        assertEquals("第一。 继续。",task.result!!.profile().str("description"))
        assertEquals("欢迎",task.result!!.profile().str("first_mes"))
        assertTrue(task.draft.fragments.isEmpty())
        reopened.close()
    }

    @Test fun partialSaveRestartAndRetryOnlyMissingBlocksThenRestoreFirstOriginal()=runBlocking {
        val app=RuntimeEnvironment.getApplication()
        val role=Cards.parse("""{"name":"Lina","first_mes":"Hi {{user}}","personality":"Calm"}""".encodeToByteArray(),"u")
        role.put("world",org.json.JSONArray().put(JSONObject().put("comment","Harbor").put("content","A town {{char}}")))
        val original=translationSource(role)
        val chats=role.getJSONArray("chats").toString()
        val id=role.str("id")
        val opts=TranslationOptions(model="test",target="zh")
        val queue=CardTranslationQueue(app,this)
        val first=ChubTranslator(opts){_,input->
            when {
                "角色名称" in input->"""{"texts":{"0":"莉娜"}}"""
                "Hi" in input->"""{"texts":{"0":"你好 {{user}}","1":"港口","2":"小镇"}}"""
                else->throw TranslationFailure("中断")
            }
        }
        queue.start(role,role.profile(),first,selection=setOf(CardPart.NAME,CardPart.GREETING,CardPart.WORLD))
        queue.find(id)!!.job?.join()
        queue.close()

        val restored=CardTranslationQueue(app,this)
        restored.restore(setOf(id))
        val partial=restored.find(id)!!
        assertEquals(setOf(CardPart.WORLD),partial.remaining)
        assertEquals(setOf(CardPart.NAME,CardPart.GREETING),partial.completed)
        assertEquals("Harbor",partial.ready!!.list("world").single().str("comment"))
        role.put("profile",partial.applyProfile(role.profile()))
        partial.recordOn(role)
        restored.remove(partial)
        assertEquals("莉娜",role.name())
        assertEquals("你好 {{user}}",role.profile().str("first_mes"))
        assertFalse(role.cardFile().toString().contains(TRANSLATION_STATE))
        val reopened=role.copyJson()
        assertEquals(setOf(CardPart.WORLD),reopened.pendingTranslation())
        var calls=0
        val second=ChubTranslator(opts){_,input->
            calls++
            assertTrue("A town {{char}}" in input)
            assertFalse("Harbor" in input || "你好" in input || "Calm" in input)
            """{"texts":{"0":"小镇 {{char}}"}}"""
        }
        restored.start(reopened,reopened.profile(),second,resume=true)
        val retry=restored.find(id)!!
        retry.job?.join()
        assertEquals(1,calls)
        assertEquals(setOf(CardPart.WORLD),retry.requested)
        reopened.put("profile",retry.applyProfile(reopened.profile()))
        retry.recordOn(reopened)
        assertTrue(reopened.pendingTranslation().isEmpty())
        assertEquals("莉娜",reopened.name())
        assertEquals("你好 {{user}}",reopened.profile().str("first_mes"))
        assertEquals("港口",reopened.list("world").single().str("comment"))
        assertEquals("小镇 {{char}}",reopened.list("world").single().str("content"))
        reopened.restoreTranslation()
        assertEquals(original.toString(),translationSource(reopened).toString())
        assertEquals(chats,reopened.getJSONArray("chats").toString())
        restored.close()
    }

    @Test fun changedSelectionRetainsSuccessAndKeepsUnselectedEdits()=runBlocking {
        val app=RuntimeEnvironment.getApplication()
        val queue=CardTranslationQueue(app,this)
        val role=Cards.parseRole("""{"name":"Lina","first_mes":"Hello","personality":"Quiet"}""".encodeToByteArray())
        val profile=role.profile()
        val options=TranslationOptions(model="test",target="zh")
        val first=ChubTranslator(options){_,input->
            if(input.contains("角色名称"))"""{"texts":{"0":"莉娜"}}""" else throw TranslationFailure("暂停")
        }
        queue.start(role,profile,first,selection=setOf(CardPart.NAME,CardPart.GREETING))
        val old=queue.tasks.single()
        old.job?.join()
        assertEquals("莉娜",old.draft.title)
        assertNull(old.result)
        val second=ChubTranslator(options){_,input->
            assertFalse(input.contains("莉娜"))
            assertFalse(input.contains("Lina"))
            assertFalse(input.contains("Hello"))
            assertTrue(input.contains("Quiet"))
            """{"texts":{"0":"安静"}}"""
        }
        queue.start(role,profile,second,resume=true,selection=setOf(CardPart.PERSONALITY))
        val job=queue.tasks.single()
        job.job?.join()
        assertNotSame(old,job)
        assertEquals("莉娜",job.ready!!.name())
        assertEquals(setOf(CardPart.GREETING),job.remaining)
        assertEquals(setOf(CardPart.NAME,CardPart.PERSONALITY),job.completed)
        val merged=job.applyProfile(profile.copyJson().put("first_mes","My edit"))
        assertEquals("My edit",merged.str("first_mes"))
        assertEquals("莉娜",merged.str("name"))
        assertEquals("安静",merged.str("personality"))
        queue.close()
    }

    @Test fun persistedJobResumesAtVerifiedLineAndKeepsCompletedResult()=runBlocking {
        val app=RuntimeEnvironment.getApplication()
        val options=TranslationOptions(model="example",source="en",target="zh")
        val text="First {{user}}\r\n"+"Second paragraph. ".repeat(60)
        val role=Cards.parse(JSONObject().put("name","Lina").put("description",text).put("scenario","Not selected")
            .toString().encodeToByteArray(),"u")
        val id=role.getString("id")
        val q=CardTranslationQueue(app,this)
        val entered=CompletableDeferred<Unit>()
        val translator=ChubTranslator(options,streaming={_,input,emit->
            if(input.startsWith("{"))"""{"texts":{"0":"莉娜"}}"""
            else {
                emit("第一 {{user}}\n半句话")
                entered.complete(Unit)
                awaitCancellation()
            }
        }){_,_->error("expected streaming")}
        val selected=setOf(CardPart.NAME,CardPart.DESCRIPTION)
        q.start(role,role.profile(),translator,selection=selected)
        withTimeout(5000){entered.await()}
        val job=q.find(id)!!
        assertEquals("第一 {{user}}\r\n",job.draft.prefixes.values.single().text)
        val snapshot=TranslationStore(app).use { it.load(setOf(id)).single() }
        assertEquals(job.draft.prefixes,snapshot.draft.prefixes)
        assertEquals(selected,snapshot.selection)
        job.cancel()
        job.job?.join()
        q.close()
        val restored=CardTranslationQueue(app,this)
        restored.restore(setOf(id))
        assertTrue(restored.find(id)!!.paused)
        var calls=0
        val next=ChubTranslator(options){_,input->
            calls++
            assertTrue(input.contains("Lina = 莉娜"))
            assertFalse(input.contains("半句话"))
            assertEquals(text.substringAfter("\n"),input.substringAfter("---SOURCE---\n"))
            "第二段。".repeat(60)
        }
        restored.start(role,role.profile(),next,resume=true)
        restored.find(id)!!.job?.join()
        assertEquals(1,calls)
        restored.close()
        val finalQueue=CardTranslationQueue(app,this)
        finalQueue.restore(setOf(id))
        val completed=finalQueue.find(id)!!
        assertEquals(selected,completed.selection)
        assertEquals("Not selected",completed.result!!.profile().str("scenario"))
        assertEquals("第一 {{user}}\r\n"+"第二段。".repeat(60)+" ",completed.result!!.profile().str("description"))
        finalQueue.remove(completed)
        finalQueue.close()
        assertTrue(TranslationStore(app).use { it.load(setOf(id)).isEmpty() })
    }

    @Test fun duplicateRequestsWaitAndCancellationReleasesSlot()=runBlocking {
        val app=RuntimeEnvironment.getApplication()
        val queue=CardTranslationQueue(app,this)
        val options=TranslationOptions(model="test",target="zh")
        val entered=CompletableDeferred<Unit>()
        val first=Cards.parse("""{"name":"Lina","first_mes":"Hello"}""".encodeToByteArray(),"u")
        val second=first.copyJson().put("id","second")
        var requests=0
        val translator=ChubTranslator(options){_,input->
            if(++requests==1) {
                entered.complete(Unit)
                awaitCancellation()
            }
            if(input.contains("角色名称"))"""{"texts":{"0":"莉娜"}}""" else """{"texts":{"0":"你好"}}"""
        }
        fun enqueue(item:JSONObject)=queue.start(item,item.profile(),translator)
        assertTrue(enqueue(first))
        assertTrue(enqueue(first))
        assertTrue(enqueue(second))
        assertEquals(2,queue.tasks.size)
        withTimeout(5000) { entered.await() }
        val a=queue.tasks.first()
        val b=queue.tasks.last()
        assertEquals(1,requests)
        assertSame(a,queue.find(first.str("id")))
        assertTrue(a.matches(translationSource(first)))
        assertFalse(a.matches(translationSource(first,first.profile().copyJson().put("name","Updated"))))
        assertFalse(a.original.has("chats"))
        a.cancel()
        withTimeout(5000) { a.job?.join();b.job?.join() }
        assertFalse(a.running)
        assertNull(a.result)
        assertEquals("你好",b.result!!.profile().str("first_mes"))
        assertEquals(3,requests)
        assertEquals(CardTranslationService::class.java.name,shadowOf(app).nextStoppedService.component!!.className)
        assertTrue(enqueue(second))
        assertEquals(3,requests)
        queue.remove(a)
        assertEquals(1,queue.tasks.size)
        queue.close()
    }
}
