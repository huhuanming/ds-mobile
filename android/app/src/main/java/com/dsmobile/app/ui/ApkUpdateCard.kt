package com.dsmobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dsmobile.app.BuildConfig
import com.dsmobile.app.network.ApkUpdateResult
import com.dsmobile.app.network.GitHubApkUpdates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ApkUpdateCard() {
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    var isChecking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ApkUpdateResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Android 更新", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text("当前版本 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(
                onClick = {
                    isChecking = true
                    result = null
                    error = null
                    scope.launch {
                        try {
                            result = GitHubApkUpdates.check(BuildConfig.VERSION_NAME)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            error = "无法检查更新，请确认可以访问 GitHub 后重试"
                        } finally {
                            isChecking = false
                        }
                    }
                },
                enabled = !isChecking,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (isChecking) "正在检查…" else "检查更新") }

            when (val update = result) {
                ApkUpdateResult.UpToDate -> Text("没有可用更新")
                ApkUpdateResult.NoApk -> Text("最新 Release 没有可下载的 APK")
                is ApkUpdateResult.Available -> {
                    Text("可下载版本 ${update.version}")
                    Button(
                        onClick = {
                            error = null
                            runCatching { uriHandler.openUri(update.downloadUrl) }
                                .onFailure { error = "无法打开 APK 下载链接，请检查浏览器设置" }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("下载 APK") }
                }
                null -> Unit
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
