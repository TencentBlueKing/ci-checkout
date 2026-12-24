package com.tencent.bk.devops.git.core.api

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.slf4j.LoggerFactory
import java.util.concurrent.TimeUnit

internal object GithubMirrorCircuitClient {
    private val logger = LoggerFactory.getLogger(GithubMirrorCircuitClient::class.java)
    private val mapper = ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
    private val client = OkHttpClient.Builder()
        .callTimeout(2, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .build()

    fun isEnabled(checkUrl: String, projectId: String, pipelineId: String): Boolean {
        return try {
            val url = checkUrl.toHttpUrl().newBuilder()
                .setQueryParameter("projectId", projectId)
                .setQueryParameter("pipelineId", pipelineId)
                .build()
            client.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
                if (response.code != 200) {
                    logger.warn("Skipping GitHub mirror: circuit check returned HTTP ${response.code}")
                    return false
                }
                val result = mapper.readTree(response.body!!.byteStream())
                val status = result.path("status")
                val enabled = result.path("data").path("enabled")
                val reason = result.path("data").path("reason")
                if (!status.isIntegralNumber || status.asText() != "0" || !enabled.isBoolean || !reason.isTextual) {
                    logger.warn("Skipping GitHub mirror: invalid circuit check response")
                    return false
                }
                if (!enabled.booleanValue()) {
                    val cause = if (reason.textValue() == "CIRCUIT_OPEN") "CIRCUIT_OPEN" else "disabled by server"
                    logger.info("Skipping GitHub mirror: $cause")
                }
                enabled.booleanValue()
            }
        } catch (e: Exception) {
            // 异常文本可能包含私有配置地址或响应正文。
            logger.warn("Skipping GitHub mirror: circuit check failed (${e.javaClass.simpleName})")
            false
        }
    }
}
