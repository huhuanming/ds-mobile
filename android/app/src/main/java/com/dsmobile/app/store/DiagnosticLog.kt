package com.dsmobile.app.store

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class DiagnosticLog(private val directory: File) {
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)
    private val writer = CoroutineScope(dispatcher)
    private val current = File(directory, "diagnostics.log")
    private val previous = File(directory, "diagnostics.previous.log")

    // Use app-defined operation names and numeric metrics. Exception messages and
    // raw protocol data can contain chat text, addresses, or pairing credentials.
    fun record(operation: String, failure: Throwable? = null, metric: Int? = null) {
        val entry = buildString {
            append("${Instant.now()} $operation")
            metric?.let { append(" value=$it") }
            generateSequence(failure) { it.cause }.take(3).forEach { cause ->
                append(" ${cause.javaClass.simpleName}")
                cause.stackTrace.asSequence().filter { it.className.startsWith("com.dsmobile.app.") }
                    .take(5).forEach { frame ->
                        append(" ${frame.className}.${frame.methodName}:${frame.lineNumber}")
                    }
            }
            appendLine()
        }
        writer.launch {
            try {
                directory.mkdirs()
                if (current.length() + entry.toByteArray().size > MAX_LOG_BYTES) {
                    Files.move(current.toPath(), previous.toPath(), REPLACE_EXISTING)
                }
                current.appendText(entry)
            } catch (_: IOException) {
                // A logging failure must not interrupt the app.
            }
        }
    }

    suspend fun export(context: Context): File = withContext(dispatcher) {
        val exports = File(context.cacheDir, "diagnostic-exports")
        exports.mkdirs()
        val expired = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
        exports.listFiles()?.filter { it.lastModified() < expired }?.forEach { it.delete() }

        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        val archive = File.createTempFile("DS-Mobile-diagnostics-", ".zip", exports)
        try {
            ZipOutputStream(archive.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("device.txt"))
                val metadata = buildString {
                    appendLine("DS Mobile $version")
                    appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    appendLine("Exported ${Instant.now()}")
                }
                zip.write(metadata.toByteArray())
                zip.closeEntry()
                for (log in listOf(previous, current).filter { it.isFile }) {
                    zip.putNextEntry(ZipEntry(log.name))
                    log.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            archive
        } catch (failure: Exception) {
            archive.delete()
            throw failure
        }
    }

    companion object {
        private const val MAX_LOG_BYTES = 256 * 1024
        private var instance: DiagnosticLog? = null

        @Synchronized
        fun get(context: Context): DiagnosticLog = instance
            ?: DiagnosticLog(File(context.filesDir, "diagnostics")).also { instance = it }
    }
}
