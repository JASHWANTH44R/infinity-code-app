package com.infinitycode.included

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class HttpResult(val status: Int, val body: String)

fun interface HttpJsonExecutor {
    fun execute(method: String, url: String, headers: Map<String, String>, body: String?): HttpResult
}

class OkHttpJsonExecutor(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build(),
) : HttpJsonExecutor {

    override fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
    ): HttpResult {
        val builder = Request.Builder().url(url)
        for ((key, value) in headers) builder.header(key, value)
        val mediaType = "application/json; charset=utf-8".toMediaType()
        when (method.uppercase()) {
            "GET" -> builder.get()
            "POST" -> builder.post((body ?: "{}").toRequestBody(mediaType))
            "PATCH" -> builder.patch((body ?: "{}").toRequestBody(mediaType))
            "DELETE" -> builder.delete()
            else -> builder.method(method.uppercase(), body?.toRequestBody(mediaType))
        }
        try {
            client.newCall(builder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                return HttpResult(response.code, text.take(MAX_BODY_CHARS))
            }
        } catch (io: IOException) {
            throw IOException("Network error: ${io.message ?: io.javaClass.simpleName}")
        }
    }

    private companion object {
        const val MAX_BODY_CHARS = 1_000_000
    }
}
