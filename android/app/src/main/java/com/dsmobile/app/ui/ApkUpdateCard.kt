package com.dsmobile.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dsmobile.app.BuildConfig
import com.dsmobile.app.DSMobileApplication
import com.dsmobile.app.store.ApkUpdateState
import com.dsmobile.app.store.ApkUpdater
import kotlinx.coroutines.launch

@Composable
internal fun ApkUpdateCard() {
    val updater = (LocalContext.current.applicationContext as DSMobileApplication).apkUpdater
    val state by updater.state.collectAsStateWithLifecycle()

    Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Android 更新", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text("当前版本 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(
                onClick = { updater.check() },
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (state.checking) "正在检查…" else "检查更新") }

            UpdateStatus(state)
            if (state.available != null) UpdateAction(updater, state, Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun ApkUpdatePrompt(updater: ApkUpdater) {
    val state by updater.state.collectAsStateWithLifecycle()
    val available = state.available ?: return
    if (!state.showPrompt) return

    AlertDialog(
        onDismissRequest = updater::dismissPrompt,
        title = { Text("DS Mobile ${available.version} 可更新") },
        text = { UpdateStatus(state, showVersion = false) },
        confirmButton = { UpdateAction(updater, state) },
        dismissButton = { TextButton(onClick = updater::dismissPrompt) { Text("稍后") } },
    )
}

@Composable
private fun UpdateStatus(state: ApkUpdateState, showVersion: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val available = state.available
        if (showVersion && available != null) Text("可更新至 ${available.version}")
        if (!showVersion && !state.ready && state.progress == null && state.error == null) {
            Text("下载完成后，在 Android 安装界面确认更新。")
        }
        state.progress?.let { percent ->
            LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
            Text(if (percent < 100) "正在下载 $percent%" else "正在校验更新包…")
        }
        if (state.ready && !state.verifyingForInstall) Text("已下载，安装时由 Android 确认。")
        state.status?.let { Text(it) }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun UpdateAction(updater: ApkUpdater, state: ApkUpdateState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun install() {
        scope.launch {
            val intent = updater.prepareInstall() ?: return@launch
            try {
                context.startActivity(intent)
                updater.dismissPrompt()
            } catch (failure: Exception) {
                updater.installFailed(failure)
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (updater.installerAllowed()) install()
    }
    Button(
        onClick = {
            if (!state.ready) {
                updater.download()
            } else if (updater.installerAllowed()) {
                install()
            } else {
                try {
                    permission.launch(Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package", context.packageName, null),
                    ))
                } catch (failure: Exception) {
                    updater.installFailed(failure)
                }
            }
        },
        enabled = !state.busy,
        modifier = modifier,
    ) {
        Text(when {
            state.verifyingForInstall -> "正在校验…"
            state.progress != null -> "正在更新…"
            state.ready -> "安装更新"
            else -> "下载更新"
        })
    }
}
