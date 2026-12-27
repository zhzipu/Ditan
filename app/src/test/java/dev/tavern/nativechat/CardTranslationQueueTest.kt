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
    @Test fun persistedJobResumesAtVerifiedLineAndKeepsCompletedResult()=runBlocking {
        val app=RuntimeEnvironment.getApplication()
        val options=TranslationOptions(model="example",source="en",target="zh")
        val text="First {{user}}\r\n"+"Second paragraph. ".repeat(60)
        val role=Cards.parse(JSONObject().put("name","Lina").put("description",text)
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
        q.start(role,role.profile(),translator)
        withTimeout(5000){entered.await()}
        val job=q.find(id)!!
        assertEquals("第一 {{user}}\r\n",job.draft.prefixes.values.single().text)
        val snapshot=TranslationStore(app).use { it.load(setOf(id)).single() }
        assertEquals(job.draft.prefixes,snapshot.draft.prefixes)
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
    }
}
