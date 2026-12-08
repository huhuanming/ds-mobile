package com.dsmobile.app

import com.dsmobile.app.network.ApkUpdateResult
import com.dsmobile.app.network.GitHubApkUpdates
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubApkUpdatesTest {
    @Test
    fun acceptsTheSignedReleaseAssetAndComparesVersionPartsNumerically() {
        val name = "ds-mobile-android-v1.0.10.apk"
        val url = "$downloadRoot/v1.0.10/$name"
        val response = release("v1.0.10", asset(name, url))
        assertEquals(ApkUpdateResult.Available("1.0.10", url, 123, sha), GitHubApkUpdates.parse(response, "1.0.9"))
    }

    @Test
    fun doesNotOfferCurrentOrOlderVersions() {
        val response = release("v1.0.2")
        assertEquals(ApkUpdateResult.UpToDate, GitHubApkUpdates.parse(response, "1.0.2"))
        assertEquals(ApkUpdateResult.UpToDate, GitHubApkUpdates.parse(response, "1.1.0"))
    }

    @Test
    fun rejectsUnofficialAssetNamesAndLinks() {
        val response = release(
            "v1.0.2",
            asset("debug.apk", "$downloadRoot/v1.0.2/debug.apk"),
            asset("ds-mobile-android-v1.0.2.apk", "https://github.com/another/project/releases/download/v1.0.2/foreign.apk"),
        )
        assertEquals(ApkUpdateResult.NoApk, GitHubApkUpdates.parse(response, "1.0.1"))
    }

    @Test
    fun requiresUsableSizeUploadStateAndSha256() {
        val name = "ds-mobile-android-v1.0.2.apk"
        val url = "$downloadRoot/v1.0.2/$name"
        for (unusable in listOf(
            asset(name, url, state = "starter"),
            asset(name, url, size = 0),
            asset(name, url, size = 257 * 1024 * 1024),
            asset(name, url, digest = null),
            asset(name, url, digest = "sha256:malformed"),
        )) {
            assertEquals(ApkUpdateResult.NoApk, GitHubApkUpdates.parse(release("v1.0.2", unusable), "1.0.1"))
        }
    }

    @Test
    fun selectsCanonicalApkWhenOtherAssetsArePublished() {
        val name = "ds-mobile-android-v1.0.2.apk"
        val url = "$downloadRoot/v1.0.2/$name"
        val response = release(
            "v1.0.2",
            asset("debug.apk", "$downloadRoot/v1.0.2/debug.apk"),
            asset(name, url, digest = "sha256:${sha.uppercase()}"),
        )
        assertEquals(ApkUpdateResult.Available("1.0.2", url, 123, sha), GitHubApkUpdates.parse(response, "1.0.1"))
    }

    private fun release(tag: String, vararg assets: String) =
        """{"tag_name":"$tag","assets":[${assets.joinToString()}]}"""

    private fun asset(
        name: String,
        url: String,
        state: String = "uploaded",
        size: Int = 123,
        digest: String? = "sha256:$sha",
    ): String {
        val digestField = digest?.let { ",\"digest\":\"$it\"" }.orEmpty()
        return """{"name":"$name","state":"$state","size":$size,"browser_download_url":"$url"$digestField}"""
    }

    private companion object {
        const val downloadRoot = "https://github.com/huhuanming/ds-mobile/releases/download"
        const val sha = "1212121212ababababababababababababababababababababababababababab"
    }
}
