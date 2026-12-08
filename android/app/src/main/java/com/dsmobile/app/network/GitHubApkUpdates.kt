package com.dsmobile.app.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

internal sealed interface ApkUpdateResult {
    data object UpToDate : ApkUpdateResult
    data object NoApk : ApkUpdateResult
    data class Available(
        val version: String,
        val downloadUrl: String,
        val size: Long,
        val sha256: String,
    ) : ApkUpdateResult
}

internal object GitHubApkUpdates {
    private const val REPOSITORY = "huhuanming/ds-mobile"
    private const val DOWNLOAD_PATH = "https://github.com/$REPOSITORY/releases/download"
    private val versionPattern = Regex("""v?(\d+)\.(\d+)\.(\d+)""")
    private const val MAX_APK_BYTES = 256L * 1024 * 1024
    private val releaseDigestPattern = Regex("sha256:([0-9a-fA-F]{64})")
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    suspend fun check(installedVersion: String): ApkUpdateResult = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$REPOSITORY/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .build()
        http.newCall(request).execute().use { response ->
            if (response.code == 404) return@withContext ApkUpdateResult.NoApk
            if (!response.isSuccessful) throw IOException("GitHub returned HTTP ${response.code}")
            val body = response.body?.string() ?: throw IOException("Empty GitHub release response")
            parse(body, installedVersion)
        }
    }

    internal fun parse(response: String, installedVersion: String): ApkUpdateResult {
        val release = json.decodeFromString<Release>(response)
        val latest = parseVersion(release.tag)
        if (latest <= parseVersion(installedVersion)) return ApkUpdateResult.UpToDate

        val name = "ds-mobile-android-${release.tag}.apk"
        val apk = release.assets.singleOrNull { asset ->
            asset.name == name &&
                asset.state == "uploaded" &&
                asset.size in 1..MAX_APK_BYTES &&
                asset.url == "$DOWNLOAD_PATH/${release.tag}/$name"
        } ?: return ApkUpdateResult.NoApk
        val digest = apk.digest?.let { releaseDigestPattern.matchEntire(it)?.groupValues?.get(1) }
            ?: return ApkUpdateResult.NoApk
        return ApkUpdateResult.Available(release.tag.removePrefix("v"), apk.url, apk.size, digest.lowercase())
    }

    private fun parseVersion(version: String): Version {
        val parts = requireNotNull(versionPattern.matchEntire(version)) { "Invalid version: $version" }
        val (major, minor, patch) = parts.destructured
        return Version(major.toInt(), minor.toInt(), patch.toInt())
    }

    private data class Version(val major: Int, val minor: Int, val patch: Int) : Comparable<Version> {
        override fun compareTo(other: Version): Int =
            compareValuesBy(this, other, Version::major, Version::minor, Version::patch)
    }

    @Serializable
    private data class Release(
        @SerialName("tag_name") val tag: String,
        val assets: List<Asset> = emptyList(),
    )

    @Serializable
    private data class Asset(
        val name: String,
        val state: String,
        val size: Long,
        val digest: String? = null,
        @SerialName("browser_download_url") val url: String,
    )
}
