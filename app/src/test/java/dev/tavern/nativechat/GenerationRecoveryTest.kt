package dev.tavern.nativechat

import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GenerationRecoveryTest {
    @Test fun stopDuringBackoffPreventsAnyMoreCalls()=runBlocking {
        var stopped=false
        var calls=0
        val http=OkHttpClient.Builder().addInterceptor {
            calls++
            throw java.net.SocketTimeoutException()
        }.build()
        val config=JSONObject().put("model","test").put("url","https://example.invalid")
        val error=runCatching {
            generateReply(config,"",JSONArray(),http,"",{stopped},{},{},{},{stopped=true},{})
        }.exceptionOrNull()
        assertTrue(error is kotlinx.coroutines.CancellationException)
        assertEquals(1,calls)
    }

    @Test fun repeatedLengthStopsAfterTwoExtensionsAndSavesTheTail()=runBlocking {
        var calls=0
        var saved=""
        val http=OkHttpClient.Builder().addInterceptor { chain->
            val part=++calls
            val raw="""data: {"choices":[{"delta":{"content":"第${part}段"},"finish_reason":"length"}]}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("Test").code(200)
                .body(raw.toResponseBody("text/event-stream".toMediaType())).build()
        }.build()
        val config=JSONObject().put("model","test").put("url","https://example.invalid")
        val error=runCatching {
            generateReply(config,"",JSONArray(),http,"",{false},{},{},{saved=it},{fail()},{})
        }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("手动继续"))
        assertEquals(3,calls)
        assertEquals("第1段第2段第3段",saved)
    }

    @Test fun interruptedStreamReusesPartialAndHonorsRetryAfter()=runBlocking {
        val requests=mutableListOf<JSONObject>()
        val client=OkHttpClient.Builder().addInterceptor { chain->
            val buffer=okio.Buffer()
            chain.request().body!!.writeTo(buffer)
            requests.add(JSONObject(buffer.readUtf8()))
            val response=Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("Test")
            val data=when(requests.size) {
                1->"data: {\"choices\":[{\"delta\":{\"content\":\"The light \"}}]}\n\ndata: {\"choi"
                2->"{}"
                else->"data: {\"choices\":[{\"delta\":{\"content\":\"shone.\"}}]}\n\ndata: [DONE]\n"
            }
            response.code(if(requests.size==2)429 else 200).header("Retry-After","7")
                .body(data.toResponseBody("text/event-stream".toMediaType())).build()
        }.build()
        val config=JSONObject().put("model","test").put("url","https://example.invalid")
        val prompt=JSONArray().put(JSONObject().put("role","user").put("content","Begin"))
        val waits=mutableListOf<Long>()
        val saved=mutableListOf<String>()
        val answer=generateReply(config,"",prompt,client,"",{false},{},{},{saved.add(it)},{waits.add(it)},{})
        assertEquals("The light shone.",answer.single().content)
        assertEquals("The light ",saved.first())
        assertEquals(listOf(1000L,7000L),waits)
        assertEquals(1,prompt.length())
        assertEquals("The light ",requests.last().list("messages")[1].str("content"))
    }

    @Test fun retryBudgetAndNonRetryableErrors() {
        assertNull(reconnectDelay(Model.ResponseError(429,"",quota=true),1))
        assertNull(reconnectDelay(Model.ResponseError(429,"",61000),1))
        assertNull(reconnectDelay(Model.ResponseError(401,""),1))
        assertNull(reconnectDelay(java.io.EOFException(),4))
        assertNull(reconnectDelay(kotlinx.coroutines.CancellationException(),1))
        assertEquals(4000L,reconnectDelay(java.net.SocketTimeoutException(),3))
    }
}
