package com.tencent.bk.devops.git.core.util

import org.junit.Assert
import org.junit.Test

class GithubMirrorStrategyTest {

    private fun enable(project: String?, white: String? = null, black: String? = null, weight: String? = null) =
        GitUtil.enableGithubMirrorByStrategy(project, white, black, weight)

    @Test
    fun blackFirst() {
        Assert.assertFalse(enable("a", white = "a", black = "a", weight = "100"))
    }

    @Test
    fun whiteHit() {
        Assert.assertTrue(enable("a", white = "b, a"))
        Assert.assertFalse(enable("c", white = "b,a"))
    }

    @Test
    fun weight() {
        val projects = (1..1000).map { "project$it" }
        Assert.assertTrue(projects.none { enable(it, weight = "0") })
        Assert.assertTrue(projects.all { enable(it, weight = "100") })
        val hit = projects.count { enable(it, weight = "50") }
        Assert.assertTrue(hit in 400..600)
    }

    @Test
    fun invalidInput() {
        Assert.assertFalse(enable("a", weight = "abc"))
        Assert.assertFalse(enable("a", weight = null))
        Assert.assertFalse(enable(null, weight = "100"))
        Assert.assertFalse(enable("", weight = "100"))
    }
}
