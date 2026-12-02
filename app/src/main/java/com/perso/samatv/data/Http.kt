package com.perso.samatv.data

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object Http {
    /** Desktop Chrome UA: embed players serve their standard HTML5 player to it. */
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("User-Agent", USER_AGENT)
                        .header("Accept-Language", "fr-FR,fr;q=0.9,en;q=0.6")
                        .build()
                )
            }
            .build()
    }
}
