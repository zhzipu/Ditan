package dev.tavern.nativechat

import android.content.Context
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.network.DeDupeConcurrentRequestStrategy
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ImageRequest
import okhttp3.OkHttpClient

@OptIn(ExperimentalCoilApi::class)
internal fun chatImageLoader(context:Context,client:()->OkHttpClient={OkHttpClient()}):ImageLoader =
    ImageLoader.Builder(context)
        .components {
            // Concurrent requests wait for the first download to populate Coil's disk cache.
            add(OkHttpNetworkFetcherFactory(callFactory=client,
                concurrentRequestStrategy={ DeDupeConcurrentRequestStrategy() }))
        }
        .build()

internal fun chatImageRequest(context:Context,url:String):ImageRequest {
    // A fragment isn't sent to the server. Keep query parameters, including image variants.
    val source=url.substringBefore('#')
    return ImageRequest.Builder(context).data(source)
        .memoryCacheKey(source).diskCacheKey(source).build()
}
