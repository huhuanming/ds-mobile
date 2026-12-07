package com.dsmobile.app

import com.dsmobile.app.network.ApkUpdateResult
import com.dsmobile.app.network.GitHubApkUpdates
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubApkUpdatesTest {
    @Test
    fun findsTheDebugApkAndComparesVersionPartsNumerically() {
        val name = "ds-mobile-android-v1.0.10-debug.apk"
        val url = "$downloadRoot/v1.0.10/$name"
        val response = release("v1.0.10", asset(name, url))
        assertEquals(ApkUpdateResult.Available("1.0.10", url), GitHubApkUpdates.parse(response, "1.0.9"))
    }

    @Test
    fun doesNotOfferCurrentOrOlderVersions() {
        val response = release("v1.0.2")
        assertEquals(ApkUpdateResult.UpToDate, GitHubApkUpdates.parse(response, "1.0.2"))
        assertEquals(ApkUpdateResult.UpToDate, GitHubApkUpdates.parse(response, "1.1.0"))
    }

    @Test
    fun ignoresOtherFilesAndUnusableApkLinks() {
        val response = release(
            "v1.0.2",
            asset("source.zip", "$downloadRoot/v1.0.2/source.zip"),
            asset("foreign.apk", "https://github.com/another/project/releases/download/v1.0.2/foreign.apk"),
            asset("pending.apk", "$downloadRoot/v1.0.2/pending.apk", state = "starter"),
            asset("empty.apk", "$downloadRoot/v1.0.2/empty.apk", size = 0),
        )
        assertEquals(ApkUpdateResult.NoApk, GitHubApkUpdates.parse(response, "1.0.1"))
    }

    @Test
    fun prefersTheCanonicalApkWhenBothBuildsArePublished() {
        val name = "ds-mobile-android-v1.0.2.apk"
        val url = "$downloadRoot/v1.0.2/$name"
        val response = release(
            "v1.0.2",
            asset("debug.apk", "$downloadRoot/v1.0.2/debug.apk"),
            asset(name, url),
        )
        assertEquals(ApkUpdateResult.Available("1.0.2", url), GitHubApkUpdates.parse(response, "1.0.1"))
    }

    private fun release(tag: String, vararg assets: String) =
        """{"tag_name":"$tag","assets":[${assets.joinToString()}]}"""

    private fun asset(name: String, url: String, state: String = "uploaded", size: Int = 123) =
        """{"name":"$name","state":"$state","size":$size,"browser_download_url":"$url"}"""

    private companion object {
        const val downloadRoot = "https://github.com/huhuanming/ds-mobile/releases/download"
    }
}
