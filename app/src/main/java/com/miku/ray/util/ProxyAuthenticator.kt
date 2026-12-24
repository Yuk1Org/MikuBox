package com.miku.ray.util

import okhttp3.Authenticator
import okhttp3.Interceptor

object ProxyAuthenticator {
    fun basic(credentials: String): Authenticator = Authenticator { _, response ->
        when {
            response.request.method != "CONNECT" -> null
            response.request.header("Proxy-Authorization") != null -> null
            else -> response.request.newBuilder()
                .header("Proxy-Authorization", credentials)
                .build()
        }
    }

    /**
     * Attaches preemptive proxy credentials only on plain HTTP hops and strips
     * them on HTTPS hops (including after HTTP -> HTTPS redirects), because
     * OkHttp forwards request headers inside the TLS tunnel to the origin.
     */
    fun httpOnlyPreemptiveInterceptor(credentials: String?): Interceptor = Interceptor { chain ->
        val request = chain.request()
        val updated = when {
            request.url.isHttps -> if (request.header("Proxy-Authorization") != null) {
                request.newBuilder().removeHeader("Proxy-Authorization").build()
            } else {
                request
            }
            credentials != null -> request.newBuilder()
                .header("Proxy-Authorization", credentials)
                .build()
            else -> request
        }
        chain.proceed(updated)
    }
}
