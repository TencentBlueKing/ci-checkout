package com.tencent.bk.devops.git.core.api

import com.tencent.bk.devops.git.core.util.HttpUtil
import com.tencent.bk.devops.plugin.utils.JsonUtil
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.slf4j.LoggerFactory

internal object GithubMirrorCircuitClient {
    private val logger = LoggerFactory.getLogger(GithubMirrorCircuitClient::class.java)

    fun isEnabled(checkUrl: String, projectId: String, pipelineId: String): Boolean {
        return try {
            val url = checkUrl.toHttpUrl().newBuilder()
                .setQueryParameter("projectId", projectId)
                .setQueryParameter("pipelineId", pipelineId)
                .build()
                .toString()
            val request = HttpUtil.buildGet(url)
            val responseContent = HttpUtil.retryRequest(
                request = request,
                errorMessage = "Failed to check github mirror circuit",
                maxAttempts = 1
            )
            parseResponse(responseContent)
        } catch (e: Exception) {
            logger.warn("Skipping GitHub mirror: circuit check failed (${e.javaClass.simpleName})")
            false
        }
    }

    private fun parseResponse(responseContent: String): Boolean {
        val result: CircuitCheckResponse? = if (responseContent.isBlank()) {
            null
        } else {
            JsonUtil.to(responseContent, CircuitCheckResponse::class.java)
        }
        val data = if (result != null && result.isOk()) result.data else null
        return when {
            data == null -> {
                logger.warn("Skipping GitHub mirror: invalid circuit check response")
                false
            }
            data.enabled == true -> true
            else -> {
                logger.info("Skipping GitHub mirror: ${data.reason?.ifBlank { null } ?: "disabled by server"}")
                false
            }
        }
    }

    private data class CircuitCheckResponse(
        val data: CircuitCheckData? = null,
        val error: Any? = null
    ) {
        fun isOk(): Boolean = error == null && data?.enabled != null
    }

    private data class CircuitCheckData(
        val enabled: Boolean? = null,
        val reason: String? = null
    )
}
