package com.tencent.bk.devops.git.core.service.handler

import com.tencent.bk.devops.git.core.api.GithubMirrorCircuitClient
import com.tencent.bk.devops.git.core.constant.GitConstants
import com.tencent.bk.devops.git.core.constant.GitConstants.BK_CI_BUILD_ID
import com.tencent.bk.devops.git.core.constant.GitConstants.BK_CI_PIPELINE_ID
import com.tencent.bk.devops.git.core.constant.GitConstants.BK_CI_PROJECT_NAME
import com.tencent.bk.devops.git.core.constant.GitConstants.GITHUB_HOST
import com.tencent.bk.devops.git.core.constant.GitConstants.GITHUB_MIRROR_BLACK_PROJECT
import com.tencent.bk.devops.git.core.constant.GitConstants.GITHUB_MIRROR_CIRCUIT_CHECK_URL
import com.tencent.bk.devops.git.core.constant.GitConstants.GITHUB_MIRROR_GRAY_WEIGHT
import com.tencent.bk.devops.git.core.constant.GitConstants.GITHUB_MIRROR_SITE
import com.tencent.bk.devops.git.core.constant.GitConstants.GITHUB_MIRROR_WHITE_PROJECT
import com.tencent.bk.devops.git.core.constant.GitConstants.GITHUB_PUSH_INSTEADOF_KEY
import com.tencent.bk.devops.git.core.constant.GitConstants.GITHUB_URL
import com.tencent.bk.devops.git.core.constant.GitConstants.GIT_GITHUB_MIRROR_URL
import com.tencent.bk.devops.git.core.constant.GitConstants.SUPPORT_GITHUB_MIRROR_GIT_VERSION
import com.tencent.bk.devops.git.core.enums.GitConfigScope
import com.tencent.bk.devops.git.core.pojo.GitSourceSettings
import com.tencent.bk.devops.git.core.service.GitCommandManager
import com.tencent.bk.devops.git.core.service.helper.GitCleanUpHelper
import com.tencent.bk.devops.git.core.util.AgentEnv
import com.tencent.bk.devops.git.core.util.GitUtil
import org.slf4j.LoggerFactory

/**
 * github拉取走镜像站点,通过全局insteadOf改写https://github.com/,同时用pushInsteadOf保证push仍然推送到github
 *
 * 配置在整个job内生效,进入时先清理再添加,post-action阶段由GitCleanUpHelper卸载
 *
 * 以下场景不代理:
 * 1. 第三方构建机
 * 2. 构建机上已经配置了github的insteadOf
 * 3. 未命中灰度策略的蓝盾项目(黑名单 > 白名单 > 按项目名hash的百分比权重)
 * 4. 主仓库是ssh协议的github仓库
 * 5. Git 客户端版本低于 1.8.4.3
 */
class GithubMirrorHandler(
    private val settings: GitSourceSettings,
    private val git: GitCommandManager
) : IGitHandler {

    companion object {
        private val logger = LoggerFactory.getLogger(GithubMirrorHandler::class.java)
    }

    override fun doHandle() {
        try {
            val mirrorSite = settings.sensitiveConfInfo[GITHUB_MIRROR_SITE]?.trim()
            if (!mirrorSite.isNullOrBlank() && isSupport()) {
                logger.groupStart("Setting up github mirror")
                try {
                    configGithubMirror(mirrorUrl = if (mirrorSite.endsWith("/")) mirrorSite else "$mirrorSite/")
                } finally {
                    logger.groupEnd("")
                }
            }
        } catch (ignore: Throwable) {
            logger.warn("Failed to config github mirror: ${ignore.message}")
        }
    }

    private fun isSupport(): Boolean {
        val serverInfo = GitUtil.getServerInfo(settings.repositoryUrl)
        val projectId = System.getenv(BK_CI_PROJECT_NAME)
        return when {
            AgentEnv.isThirdParty() || AgentEnv.isThirdDocker() -> false
            // ssh的github主仓库,授权时会把https://github.com/改写成ssh,与镜像的insteadOf冲突
            !serverInfo.httpProtocol && serverInfo.hostName == GITHUB_HOST -> false
            else -> GitUtil.enableGithubMirrorByStrategy(
                projectName = projectId,
                whiteProjects = settings.sensitiveConfInfo[GITHUB_MIRROR_WHITE_PROJECT],
                blackProjects = settings.sensitiveConfInfo[GITHUB_MIRROR_BLACK_PROJECT],
                grayWeight = settings.sensitiveConfInfo[GITHUB_MIRROR_GRAY_WEIGHT]
            )
        }
    }

    internal fun configGithubMirror(mirrorUrl: String, env: Map<String, String> = System.getenv()) {
        val insteadOfKey = GitUtil.getGithubMirrorInsteadOfKey(mirrorUrl)
        // 先清理同一个job中其他拉代码插件或前序构建配置的镜像,避免被误判为用户自己配置的insteadOf
        if (git.configExists(configKey = insteadOfKey, configScope = GitConfigScope.GLOBAL)) {
            GitCleanUpHelper(settings, git).unsetGithubMirrorConfig(mirrorUrl)
        }
        if (!git.isAtLeastVersion(SUPPORT_GITHUB_MIRROR_GIT_VERSION)) {
            logger.info("Skipping GitHub mirror: Git 1.8.4.3 or later is required to follow mirror redirects")
            return
        }
        if (existGithubInsteadOf()) {
            logger.info("github insteadOf already configured on build machine, skip github mirror")
        } else {
            val projectId = env[BK_CI_PROJECT_NAME].orEmpty()
            val pipelineId = env[BK_CI_PIPELINE_ID].orEmpty()
            val checkUrl = settings.sensitiveConfInfo[GITHUB_MIRROR_CIRCUIT_CHECK_URL]?.trim()
            if (!checkUrl.isNullOrBlank() && !GithubMirrorCircuitClient.isEnabled(checkUrl, projectId, pipelineId)) {
                return
            }
            logger.info("Using github mirror $mirrorUrl")
            git.configAdd(
                configKey = insteadOfKey,
                configValue = GITHUB_URL,
                configScope = GitConfigScope.GLOBAL
            )
            git.configAdd(
                configKey = GITHUB_PUSH_INSTEADOF_KEY,
                configValue = GITHUB_URL,
                configScope = GitConfigScope.GLOBAL
            )
            configMirrorClientAgent(mirrorUrl, projectId, pipelineId, env[BK_CI_BUILD_ID].orEmpty())
            git.config(configKey = GIT_GITHUB_MIRROR_URL, configValue = mirrorUrl)
        }
    }

    /**
     * 在镜像请求下设置流水线信息全局头(http.<mirrorUrl>.extraheader),仅对镜像站点的请求生效
     */
    private fun configMirrorClientAgent(mirrorUrl: String, projectId: String, pipelineId: String, buildId: String) {
        if (projectId.isBlank() || pipelineId.isBlank() || buildId.isBlank()) {
            return
        }
        git.configAdd(
            configKey = GitUtil.getGithubMirrorExtraHeaderKey(mirrorUrl),
            configValue = "${GitConstants.MIRROR_PIPELINE_HEADER_PREFIX}$projectId-$pipelineId-$buildId",
            configScope = GitConfigScope.GLOBAL
        )
    }

    /**
     * 是否存在改写github的insteadOf
     *
     * 不指定scope,读取system、global、xdg、local所有生效的配置
     */
    private fun existGithubInsteadOf(): Boolean {
        return git.tryConfigGetRegexp(
            configKeyRegex = "^url\\..*\\.insteadof$",
            configValueRegex = "^https?://github\\.com"
        ).isNotEmpty()
    }
}
