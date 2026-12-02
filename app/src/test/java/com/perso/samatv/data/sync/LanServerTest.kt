package com.perso.samatv.data.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Test

class LanServerTest {

    @Test
    fun answersPostWithHeadersAndBody() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = LanServer { method, path, headers, body ->
            if (method == "POST" && path == "/sync" && headers["x-sama-code"] == "ABCDEFGH") 200 to "{\"echo\":$body}" else 403 to "{}"
        }
        server.start(scope, preferredPort = 0)
        try {
            val client = OkHttpClient()
            val body = "{\"title\":\"Frieren – épisode 12\"}"
            val ok = client.newCall(
                Request.Builder().url("http://127.0.0.1:${server.port}/sync")
                    .header("X-Sama-Code", "ABCDEFGH")
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute().use { it.code to it.body!!.string() }
            assertEquals(200 to "{\"echo\":$body}", ok)

            val wrongCode = client.newCall(
                Request.Builder().url("http://127.0.0.1:${server.port}/sync")
                    .header("X-Sama-Code", "ZZZZZZZZ")
                    .post("{}".toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute().use { it.code }
            assertEquals(403, wrongCode)
        } finally {
            scope.cancel()
        }
    }
}
