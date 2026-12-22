package com.perso.samatv.player

import android.webkit.CookieManager
import com.perso.samatv.data.Http
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

/** Shares the WebView's cookies with OkHttp, so the native player gets the same session as the host page. */
class WebViewCookieJar : CookieJar {
    // getInstance() can fail while the WebView isn't set up (e.g. downloads resumed in the background).
    private val manager get() = runCatching { CookieManager.getInstance() }.getOrNull()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val manager = manager ?: return
        cookies.forEach { manager.setCookie(url.toString(), it.toString()) }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        manager?.getCookie(url.toString())
            ?.split(';')
            ?.mapNotNull { Cookie.parse(url, it.trim()) }
            .orEmpty()
}

/** HTTP for video streams (player and downloads): same User-Agent and cookies as the WebView that found them. */
object MediaHttp {
    val client: OkHttpClient by lazy { Http.client.newBuilder().cookieJar(WebViewCookieJar()).build() }
}
