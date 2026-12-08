package com.dsmobile.app.network

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

internal class ApkUpdatePackage(private val context: Context) {
    private val directory = File(context.filesDir, "apk-updates")
    private val http = OkHttpClient.Builder()
        .followSslRedirects(false)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.MINUTES)
        .build()

    fun installerAllowed(): Boolean = context.packageManager.canRequestPackageInstalls()

    suspend fun clearDownloaded() = withContext(Dispatchers.IO) {
        directory.listFiles()?.forEach { it.delete() }
    }

    suspend fun findVerified(update: ApkUpdateResult.Available): File? = withContext(Dispatchers.IO) {
        val apk = fileFor(update)
        apk.takeIf { it.isFile && isVerified(it, update) }
    }

    suspend fun download(update: ApkUpdateResult.Available, onProgress: (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            val apk = fileFor(update)
            if (apk.isFile && isVerified(apk, update)) return@withContext apk

            directory.mkdirs()
            val partial = File(directory, "download.part.apk")
            try {
                try {
                    fetch(update, partial, onProgress)
                } catch (failure: IOException) {
                    coroutineContext.ensureActive()
                    if (failure is ApkResponseRejected) throw failure
                    onProgress(0)
                    fetch(update, partial, onProgress)
                }
                if (!isVerified(partial, update)) throw ApkIntegrityException()
                Files.move(partial.toPath(), apk.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                directory.listFiles()?.filter { it != apk }?.forEach { it.delete() }
                apk
            } finally {
                partial.delete()
            }
        }

    private suspend fun fetch(update: ApkUpdateResult.Available, partial: File, onProgress: (Int) -> Unit) {
        val request = Request.Builder().url(update.downloadUrl)
            .header("Accept-Encoding", "identity")
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                if (response.code in 500..599) throw IOException("APK HTTP ${response.code}")
                throw ApkResponseRejected()
            }
            val body = response.body ?: throw IOException("Empty APK response")
            val length = body.contentLength()
            if (length >= 0 && length != update.size) throw IOException("APK size mismatch")
            body.byteStream().use { input ->
                partial.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    var percent = 0
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        total += read
                        if (total > update.size) throw IOException("APK exceeds declared size")
                        output.write(buffer, 0, read)
                        val next = (total * 100 / update.size).toInt()
                        if (next != percent) {
                            percent = next
                            onProgress(percent)
                        }
                    }
                }
            }
        }
        if (partial.length() != update.size) throw IOException("Incomplete APK response")
    }

    suspend fun installerIntent(update: ApkUpdateResult.Available): Intent = withContext(Dispatchers.IO) {
        val apk = fileFor(update)
        if (!isVerified(apk, update)) throw ApkIntegrityException()
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            clipData = ClipData.newRawUri(apk.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun fileFor(update: ApkUpdateResult.Available) = File(directory, "ds-mobile-${update.version}.apk")

    private fun isVerified(apk: File, update: ApkUpdateResult.Available): Boolean {
        if (!apk.isFile || apk.length() != update.size || apk.sha256() != update.sha256) return false
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        @Suppress("DEPRECATION")
        val archive = pm.getPackageArchiveInfo(apk.absolutePath, flags) ?: return false
        @Suppress("DEPRECATION")
        val installed = pm.getPackageInfo(context.packageName, flags)
        if (archive.packageName != context.packageName || archive.versionName != update.version ||
            archive.buildNumber <= installed.buildNumber
        ) return false
        val signer = setOf(RELEASE_SIGNER)
        if (archive.signerDigests() != signer) return false
        if (installed.signerDigests() != signer) throw ApkSignerMismatchException()
        return true
    }

    private val PackageInfo.buildNumber: Long
        @Suppress("DEPRECATION")
        get() = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun PackageInfo.signerDigests(): Set<String> =
        (if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures)
            .orEmpty().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex() }.toSet()

    private fun File.sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().hex()
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private companion object {
        // Same certificate verified by android/verify-release-apk.sh.
        const val RELEASE_SIGNER = "362df2c192c256d0beca38686dff4ef2a282acae5b33b8e4812322198b06abf9"
    }
}

private class ApkResponseRejected : IOException()

internal class ApkIntegrityException : IOException()
internal class ApkSignerMismatchException : IOException()
