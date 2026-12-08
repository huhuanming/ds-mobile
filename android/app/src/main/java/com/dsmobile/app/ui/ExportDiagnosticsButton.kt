package com.dsmobile.app.ui

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.dsmobile.app.store.DiagnosticLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ExportDiagnosticsButton() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth()) {
        OutlinedButton(
            modifier = Modifier.fillMaxWidth(),
            enabled = !exporting,
            onClick = {
                exporting = true
                failed = false
                scope.launch {
                    val diagnostics = DiagnosticLog.get(context)
                    try {
                        val file = diagnostics.export(context)
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.diagnostics", file)
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "application/zip"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData = ClipData.newRawUri(file.name, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(share, "导出诊断日志"))
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        diagnostics.record("diagnostics.export_failed", failure)
                        failed = true
                    } finally {
                        exporting = false
                    }
                }
            },
        ) {
            Text(if (exporting) "正在打包…" else "导出诊断日志")
        }
        if (failed) {
            Text(
                "导出诊断日志失败，请重试。",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
