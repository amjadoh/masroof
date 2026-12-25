package com.baraa.masroof.application.network

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** The app's only outside connection is the exchange rates; this is the client it uses. */
fun defaultHttpClient(): OkHttpClient =
    OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
