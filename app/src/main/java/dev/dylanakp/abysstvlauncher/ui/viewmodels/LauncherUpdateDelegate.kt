package dev.dylanakp.abysstvlauncher.ui.viewmodels

import android.content.Context
import android.util.Log
import dev.dylanakp.abysstvlauncher.BuildConfig
import dev.dylanakp.abysstvlauncher.R
import dev.dylanakp.abysstvlauncher.data.AppUpdateRepository
import dev.dylanakp.abysstvlauncher.data.InstallResult
import dev.dylanakp.abysstvlauncher.ui.LauncherUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.lang.ref.WeakReference

internal class LauncherUpdateDelegate(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<LauncherUiState>,
    private val showStatusMessage: (Int, Array<out Any>) -> Unit,
    private val appUpdateRepository: AppUpdateRepository
) {
    private var downloadJob: Job? = null
    private var cachedApkUrl: String? = null
    private var cachedApkFile: File? = null

    fun checkForUpdates(silent: Boolean = false) {
        if (uiState.value.isCheckingUpdates) return
        uiState.update { it.copy(isCheckingUpdates = true) }
        scope.launch {
            appUpdateRepository.checkLatestRelease()
                .onSuccess { update ->
                    uiState.update { it.copy(isCheckingUpdates = false) }
                    if (update != null) {
                        uiState.update {
                            it.copy(
                                pendingUpdate = update,
                                updateError = null,
                                isDownloadingUpdate = false,
                                updateDownloadProgress = 0f
                            )
                        }
                    } else if (!silent) {
                        showStatusMessage(R.string.update_already_latest, arrayOf(BuildConfig.VERSION_NAME))
                    }
                }
                .onFailure {
                    uiState.update { it.copy(isCheckingUpdates = false) }
                    if (!silent) {
                        showStatusMessage(R.string.update_check_failed, emptyArray())
                    }
                }
        }
    }

    fun dismissUpdate() {
        downloadJob?.cancel()
        downloadJob = null
        uiState.update {
            it.copy(
                pendingUpdate = null,
                isDownloadingUpdate = false,
                updateDownloadProgress = 0f,
                updateError = null
            )
        }
    }

    fun downloadAndInstallUpdate(context: Context) {
        val update = uiState.value.pendingUpdate ?: return
        if (uiState.value.isDownloadingUpdate) return

        val appCtx = context.applicationContext
        val launchCtxRef = WeakReference(context)

        // Reuse an already-downloaded verified APK for the same release URL (e.g. after granting permission)
        val existingApk = if (cachedApkUrl == update.apkUrl) {
            appUpdateRepository.cachedApkIfValid(appCtx, cachedApkFile)
        } else null
        if (existingApk != null) {
            handleInstallResult(context, appCtx, appUpdateRepository.triggerInstall(context, existingApk))
            return
        }

        // Prompt for unknown-app-sources permission before downloading a large APK
        if (!appUpdateRepository.canRequestPackageInstalls(appCtx)) {
            appUpdateRepository.openUnknownAppSourcesSettings(context)
            uiState.update {
                it.copy(
                    isDownloadingUpdate = false,
                    updateError = context.getString(R.string.update_needs_permission)
                )
            }
            return
        }

        uiState.update {
            it.copy(
                isDownloadingUpdate = true,
                updateDownloadProgress = 0f,
                updateError = null
            )
        }
        downloadJob?.cancel()
        downloadJob = scope.launch {
            try {
                appUpdateRepository.downloadApk(
                    context = appCtx,
                    apkUrl = update.apkUrl,
                    expectedSizeBytes = update.apkSize
                ) { progress ->
                    uiState.update { it.copy(updateDownloadProgress = progress) }
                }.onSuccess { apkFile ->
                    cachedApkUrl = update.apkUrl
                    cachedApkFile = apkFile
                    uiState.update { it.copy(isDownloadingUpdate = false) }
                    val launchCtx = launchCtxRef.get() ?: appCtx
                    handleInstallResult(launchCtx, appCtx, appUpdateRepository.triggerInstall(launchCtx, apkFile))
                }.onFailure { error ->
                    Log.e("AbyssUpdate", "Download failed", error)
                    uiState.update {
                        it.copy(
                            isDownloadingUpdate = false,
                            updateError = error.localizedMessage ?: "Download failed"
                        )
                    }
                }
            } finally {
                downloadJob = null
            }
        }
    }

    private fun handleInstallResult(
        uiContext: Context,
        appCtx: Context,
        result: InstallResult
    ) {
        when (result) {
            InstallResult.Success -> {
                showStatusMessage(R.string.update_installing, emptyArray())
                dismissUpdate()
            }
            InstallResult.NeedsPermission -> {
                uiState.update {
                    it.copy(
                        isDownloadingUpdate = false,
                        updateError = uiContext.getString(R.string.update_needs_permission)
                    )
                }
            }
            is InstallResult.Failure -> {
                Log.e("AbyssUpdate", "Install trigger failed", result.error)
                uiState.update {
                    it.copy(
                        isDownloadingUpdate = false,
                        updateError = result.error.localizedMessage ?: appCtx.getString(R.string.update_check_failed)
                    )
                }
            }
        }
    }
}
