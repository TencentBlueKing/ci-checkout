package com.tencent.bk.devops.git.core.api

import com.fasterxml.jackson.databind.JsonNode
import com.tencent.bk.devops.git.core.util.HttpUtil
import com.tencent.bk.devops.plugin.utils.JsonUtil
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.slf4j.LoggerFactory

internal object GithubMirrorApi {
    private val logger = LoggerFactory.getLogger(GithubMirrorApi::class.java)

    fun isAvailable(checkUrl: String, projectId: String, pipelineId: String): Boolean {
        return try {
            val url = checkUrl.toHttpUrl().newBuilder()
                .setQueryParameter("projectId", projectId)
                .setQueryParameter("pipelineId", pipelineId)
                .build()
                .toString()
            val request = HttpUtil.buildGet(url)
            val responseContent = HttpUtil.retryRequest(
                request = request,
                errorMessage = "Failed to check GitHub mirror availability",
                maxAttempts = 1
            )
            val enabled = parseEnabled(responseContent)
            if (enabled == null) {
                logger.warn("Skipping GitHub mirror: availability check failed (invalid response)")
            } else if (!enabled) {
                logger.info("Skipping GitHub mirror: mirror is unavailable for this pipeline")
            }
            enabled == true
        } catch (e: Exception) {
            logger.warn("Skipping GitHub mirror: availability check failed (${e.javaClass.simpleName})")
            false
        }
    }

    private fun parseEnabled(responseContent: String): Boolean? {
        val result = JsonUtil.to(responseContent, JsonNode::class.java)
        if (result.hasNonNull("error")) return null
        return result.path("data").path("enabled").takeIf { it.isBoolean }?.booleanValue()
    }
}
