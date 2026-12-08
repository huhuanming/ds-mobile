package com.dsmobile.app.store

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.dsmobile.app.BuildConfig
import com.dsmobile.app.network.ApkIntegrityException
import com.dsmobile.app.network.ApkSignerMismatchException
import com.dsmobile.app.network.ApkUpdatePackage
import com.dsmobile.app.network.ApkUpdateResult
import com.dsmobile.app.network.GitHubApkUpdates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

internal data class ApkUpdateState(
    val checking: Boolean = false,
    val available: ApkUpdateResult.Available? = null,
    val progress: Int? = null,
    val ready: Boolean = false,
    val verifyingForInstall: Boolean = false,
    val showPrompt: Boolean = false,
    val status: String? = null,
    val error: String? = null,
) {
    val busy get() = checking || progress != null || verifyingForInstall
}

internal class ApkUpdater(context: Context) {
    private val packages = ApkUpdatePackage(context)
    private val diagnostics = DiagnosticLog.get(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(ApkUpdateState())
    val state = mutableState.asStateFlow()

    private var nextAutomaticCheck = 0L
    private var promptedVersion: String? = null

    fun check(automatic: Boolean = false) {
        val before = state.value
        if (before.busy || (automatic && SystemClock.elapsedRealtime() < nextAutomaticCheck)) return
        nextAutomaticCheck = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(15)
        mutableState.update { it.copy(checking = true, status = null, error = null) }
        scope.launch {
            try {
                val result = GitHubApkUpdates.check(BuildConfig.VERSION_NAME)
                nextAutomaticCheck = SystemClock.elapsedRealtime() + TimeUnit.HOURS.toMillis(6)
                when (result) {
                    is ApkUpdateResult.Available -> {
                        val announce = automatic && promptedVersion != result.version
                        if (announce) promptedVersion = result.version
                        val ready = packages.findVerified(result) != null
                        mutableState.update {
                            it.copy(available = result, ready = ready, showPrompt = announce || it.showPrompt)
                        }
                    }
                    ApkUpdateResult.UpToDate -> {
                        packages.clearDownloaded()
                        mutableState.value = ApkUpdateState(status = if (automatic) null else "当前已是最新版本")
                    }
                    ApkUpdateResult.NoApk -> {
                        mutableState.value = ApkUpdateState(status = if (automatic) null else "最新版本暂时没有可验证的 APK")
                    }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                diagnostics.record("update.check_failed", failure)
                if (!automatic) mutableState.update { it.copy(error = "无法检查更新，请确认可以访问 GitHub 后重试。") }
            } finally {
                mutableState.update { it.copy(checking = false) }
            }
        }
    }

    fun dismissPrompt() {
        mutableState.update { it.copy(showPrompt = false) }
    }

    fun download() {
        val current = state.value
        val available = current.available ?: return
        if (current.busy || current.ready) return
        mutableState.update { it.copy(progress = 0, error = null) }
        scope.launch {
            try {
                packages.download(available) { percent ->
                    mutableState.update { it.copy(progress = percent) }
                }
                diagnostics.record("update.download_verified")
                mutableState.update { it.copy(ready = true) }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                diagnostics.record("update.download_failed", failure)
                val error = when (failure) {
                    is ApkSignerMismatchException -> "当前安装包的签名与正式版不同，无法覆盖安装。"
                    is ApkIntegrityException -> "更新包校验失败，请重新下载。"
                    else -> "下载失败，请检查网络或剩余空间后重试。"
                }
                mutableState.update { it.copy(error = error) }
            } finally {
                mutableState.update { it.copy(progress = null) }
            }
        }
    }

    fun installerAllowed(): Boolean = packages.installerAllowed()

    suspend fun prepareInstall(): Intent? {
        val current = state.value
        val update = current.available ?: return null
        if (current.busy || !current.ready) return null
        mutableState.update { it.copy(verifyingForInstall = true, error = null) }
        return try {
            packages.installerIntent(update)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            diagnostics.record("update.install_verification_failed", failure)
            mutableState.update { it.copy(ready = false, error = "更新包无法验证，请重新下载。") }
            null
        } finally {
            mutableState.update { it.copy(verifyingForInstall = false) }
        }
    }

    fun installFailed(failure: Exception) {
        diagnostics.record("update.install_launch_failed", failure)
        mutableState.update { it.copy(error = "无法打开 Android 安装界面，请检查是否允许 DS Mobile 安装应用。") }
    }
}
