package dev.tavern.nativechat

import android.graphics.Bitmap
import android.os.Looper
import coil3.decode.DataSource
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatImagesTest {
    @Test fun repeatedPicturesShareDownloadAcrossMessagesAndPreview() = runBlocking {
        val context=RuntimeEnvironment.getApplication()
        val png=ByteArrayOutputStream().apply {
            Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG,100,this)
        }.toByteArray()
        val downloads=AtomicInteger()
        val loader=chatImageLoader(context) {
            OkHttpClient.Builder().addInterceptor { chain ->
                downloads.incrementAndGet()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(png.toResponseBody("image/png".toMediaType())).build()
            }.build()
        }
        val picture="https://example.org/${java.util.UUID.randomUUID()}.png"
        val url="$picture?v=1"
        suspend fun load(source:String,size:Int):DataSource {
            val request=chatImageRequest(context,source).newBuilder().size(size,size).build()
            val result=loader.execute(request)
            if(result is ErrorResult)throw result.throwable
            return (result as SuccessResult).dataSource
        }
        try {
            val checks=async {
                val direct=markdownPictures("![]($url)").single().image.url
                val nested=markdownPictures("""![]\([$url]($url))""").single().image.url
                val sources=listOf(direct,nested,url,url).map { async { load(it,32) } }.awaitAll()
                assertEquals(1,sources.count { it==DataSource.NETWORK })
                assertEquals(DataSource.MEMORY_CACHE,load("$url#next",32))
                loader.memoryCache!!.clear()
                assertEquals(DataSource.DISK,load(url,128))
                assertEquals(1,downloads.get())
                load("$picture?v=2",32)
                assertEquals(2,downloads.get())
            }
            withTimeout(10000) {
                while(!checks.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(5)
                }
                checks.await()
            }
        } finally { loader.shutdown() }
    }
}
