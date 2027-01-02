package com.via.link

import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue

/** Sends the HTTPS requests of the app to a local server without TLS. The name in the address stays the same. */
internal fun OkHttpClient.Builder.plainHttp(port: () -> Int) {
    connectionSpecs(listOf(ConnectionSpec.CLEARTEXT))
    addInterceptor { chain ->
        val request = chain.request()
        assertTrue(request.url.isHttps)
        chain.proceed(request.newBuilder().url(request.url.newBuilder().scheme("http").port(port()).build()).build())
    }
}
