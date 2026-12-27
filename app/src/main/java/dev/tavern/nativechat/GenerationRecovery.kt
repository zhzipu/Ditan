package dev.tavern.nativechat

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException
import javax.net.ssl.SSLException

internal const val MAX_RECONNECTS=3

// A Retry-After longer than the automatic waiting budget is a pause, never a reason to retry early.
internal fun reconnectDelay(error:Exception,attempt:Int):Long? {
    if(attempt !in 1..MAX_RECONNECTS)return null
    val backoff=1000L shl (attempt-1)
    return when(error) {
        is Model.ResponseError->if(error.quota || error.contextLimit || error.code !in setOf(408,425,429,500,502,503,504))null
            else maxOf(backoff,error.retryAfterMs ?: 0).takeIf { it<=60000 }
        is SSLException,is java.net.ProtocolException,is CancellationException->null
        is IOException->backoff
        else->null
    }
}

internal suspend fun waitForConnection(app:Context,ms:Long,stopped:()->Boolean,offline:()->Unit) {
    var left=ms
    while(left>0) {
        if(stopped())throw CancellationException()
        delay(minOf(left,250))
        left-=250
    }
    // The network may be a LAN-only model endpoint. Do not require Internet validation.
    val manager=app.getSystemService(ConnectivityManager::class.java) ?: return
    repeat(60) {
        if(stopped())throw CancellationException()
        if(manager.activeNetwork!=null)return
        if(it==0)offline()
        delay(1000)
    }
    throw java.net.SocketTimeoutException("等待网络超时")
}
