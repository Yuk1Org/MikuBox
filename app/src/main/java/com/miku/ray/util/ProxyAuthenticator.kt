package com.miku.ray.util

import okhttp3.Authenticator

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
}
