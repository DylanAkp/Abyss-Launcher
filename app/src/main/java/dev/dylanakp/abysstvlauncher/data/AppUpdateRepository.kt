package dev.dylanakp.abysstvlauncher.data

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import dev.dylanakp.abysstvlauncher.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

data class AppUpdate(
    val versionName: String,
    val versionCode: Int,
    val releaseNotes: String,
    val apkUrl: String,
    val apkSize: Long
)

sealed interface InstallResult {
    object Success : InstallResult
    object NeedsPermission : InstallResult
    data class Failure(val error: Throwable) : InstallResult
}

@Serializable
private data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val body: String = "",
    val assets: List<GitHubAssetDto> = emptyList()
)

@Serializable
private data class GitHubAssetDto(
    val name: String = "",
    @SerialName("browser_download_url") val downloadUrl: String = "",
    val size: Long = 0L
)

private data class SemVer(val core: List<Int>, val prerelease: List<String>) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        for (i in 0 until maxOf(core.size, other.core.size)) {
            val diff = core.getOrElse(i) { 0 }.compareTo(other.core.getOrElse(i) { 0 })
            if (diff != 0) return diff
        }
        if (prerelease.isEmpty() && other.prerelease.isEmpty()) return 0
        if (prerelease.isEmpty()) return 1
        if (other.prerelease.isEmpty()) return -1
        for (i in 0 until minOf(prerelease.size, other.prerelease.size)) {
            val a = prerelease[i]
            val b = other.prerelease[i]
            val aNum = a.toLongOrNull()
            val bNum = b.toLongOrNull()
            val diff = when {
                aNum != null && bNum != null -> aNum.compareTo(bNum)
                aNum != null -> -1
                bNum != null -> 1
                else -> a.compareTo(b)
            }
            if (diff != 0) return diff
        }
        return prerelease.size.compareTo(other.prerelease.size)
    }
}

class AppUpdateRepository(
    private val json: Json,
    private val baseClient: OkHttpClient
) {

    companion object {
        private const val REPO_OWNER = "DylanAkp"
        private const val REPO_NAME = "Abyss-Launcher"
        private const val LATEST_RELEASE_URL = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
        private const val UPDATES_SUBDIR = "updates"
        private const val UPDATE_APK_NAME = "abyss_update.apk"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private val APK_ASSET_NAME = Regex("^Abyss-Launcher-.+\\.apk$", RegexOption.IGNORE_CASE)

        fun parseVersionCode(version: String): Int {
            val clean = version.trim()
                .removePrefix("v")
                .removePrefix("V")
                .substringBefore("+")
                .substringBefore("-")
            val parts = clean.split(".")
            return runCatching {
                when (parts.size) {
                    3 -> parts[0].toInt() * 10000 + parts[1].toInt() * 100 + parts[2].toInt()
                    2 -> parts[0].toInt() * 10000 + parts[1].toInt() * 100
                    1 -> parts[0].toInt()
                    else -> 0
                }
            }.getOrDefault(0)
        }

        internal fun isValidDownloadUrl(url: String): Boolean =
            url.trim().startsWith("https://", ignoreCase = true)

        private tailrec fun Context.findActivity(): Activity? = when (this) {
            is Activity -> this
            is ContextWrapper -> baseContext?.findActivity()
            else -> null
        }
    }

    private val client: OkHttpClient by lazy {
        baseClient.newBuilder()
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private fun parseSemVer(raw: String): SemVer? {
        val clean = raw.trim().removePrefix("v").removePrefix("V")
        val withoutBuild = clean.substringBefore("+")
        val core = withoutBuild.substringBefore("-")
        if (core.isBlank() || core.split(".").any { it.toIntOrNull() == null }) return null
        val pre = withoutBuild.substringAfter("-", "")
        return SemVer(
            core = core.split(".").map { it.toInt() },
            prerelease = if (pre.isBlank()) emptyList() else pre.split(".")
        )
    }

    private fun isNewerThanInstalled(tag: String): Boolean {
        val latest = parseSemVer(tag)
        val current = parseSemVer(BuildConfig.VERSION_NAME)
        if (latest != null && current != null) return latest > current

        val latestCode = parseVersionCode(tag)
        if (latestCode > 0 && BuildConfig.VERSION_CODE > 0) {
            return latestCode > BuildConfig.VERSION_CODE
        }
        return tag.trim().removePrefix("v").removePrefix("V") != BuildConfig.VERSION_NAME
    }

    suspend fun checkLatestRelease(): Result<AppUpdate?> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(LATEST_RELEASE_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Abyss-TV-Launcher")
                .build()

            val release = client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    if (response.code == 404) return@withContext Result.success(null)
                    throw IOException("GitHub API error: ${response.code}")
                }

                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return@withContext Result.success(null)

                json.decodeFromString<GitHubReleaseDto>(body)
            }
            val tagName = release.tagName.trim()
            if (tagName.isBlank()) return@withContext Result.success(null)

            val cleanTag = tagName.removePrefix("v").removePrefix("V")
            if (!isNewerThanInstalled(tagName)) return@withContext Result.success(null)

            val apkAsset = release.assets.firstOrNull {
                APK_ASSET_NAME.matches(it.name) && isValidDownloadUrl(it.downloadUrl)
            } ?: return@withContext Result.success(null)

            Result.success(
                AppUpdate(
                    versionName = cleanTag,
                    versionCode = parseVersionCode(cleanTag),
                    releaseNotes = release.body.trim(),
                    apkUrl = apkAsset.downloadUrl,
                    apkSize = apkAsset.size
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return context.applicationContext.packageManager.canRequestPackageInstalls()
    }

    fun openUnknownAppSourcesSettings(context: Context): Boolean {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val activity = context.findActivity()
        val intents = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                add(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri))
            }
            add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri))
        }
        for (intent in intents) {
            if (activity == null) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val launched = runCatching {
                if (activity != null) activity.startActivity(intent)
                else context.applicationContext.startActivity(intent)
                true
            }.getOrDefault(false)
            if (launched) return true
        }
        return false
    }

    fun cachedApkIfValid(context: Context, apkFile: File?): File? {
        val file = apkFile ?: return null
        if (!file.exists() || file.length() <= 0L) return null
        return file.takeIf { verifyApkSignature(context.applicationContext, it) }
    }

    suspend fun downloadApk(
        context: Context,
        apkUrl: String,
        expectedSizeBytes: Long = 0L,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val updatesDir = File(appCtx.cacheDir, UPDATES_SUBDIR).apply { mkdirs() }
        val partFile = File(updatesDir, "$UPDATE_APK_NAME.part")
        val apkFile = File(updatesDir, UPDATE_APK_NAME)
        try {
            if (!isValidDownloadUrl(apkUrl)) {
                throw SecurityException("Update download URL must use HTTPS")
            }
            val request = Request.Builder()
                .url(apkUrl)
                .header("User-Agent", "Abyss-TV-Launcher")
                .build()

            if (partFile.exists()) partFile.delete()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Failed to download APK: ${response.code}")

                val body = response.body ?: throw IOException("Empty response body")
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: expectedSizeBytes

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(8 * 1024)
                        var read: Int
                        var bytesRead = 0L
                        var lastPercent = -1
                        while (input.read(buffer).also { read = it } != -1) {
                            currentCoroutineContext().ensureActive()
                            output.write(buffer, 0, read)
                            bytesRead += read
                            if (totalBytes > 0L) {
                                val progress = (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                val pct = (progress * 100).toInt()
                                if (pct != lastPercent) {
                                    lastPercent = pct
                                    onProgress(progress)
                                }
                            }
                        }
                        output.flush()
                    }
                }
            }
            if (!verifyApkSignature(appCtx, partFile)) {
                partFile.delete()
                throw SecurityException("Downloaded APK signature does not match installed app")
            }
            if (apkFile.exists()) apkFile.delete()
            if (!partFile.renameTo(apkFile)) {
                partFile.copyTo(apkFile, overwrite = true)
                partFile.delete()
            }
            onProgress(1f)
            Result.success(apkFile)
        } catch (e: CancellationException) {
            partFile.delete()
            throw e
        } catch (e: Exception) {
            partFile.delete()
            Result.failure(e)
        }
    }

    private fun verifyApkSignature(context: Context, apkFile: File): Boolean {
        val pm = context.packageManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val installedInfo = pm.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNING_CERTIFICATES
            )
            val archiveInfo = pm.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.GET_SIGNING_CERTIFICATES
            ) ?: return false
            if (archiveInfo.packageName != context.packageName) return false
            val installedSigs = installedInfo.signingInfo
                ?.let { it.apkContentsSigners ?: it.signingCertificateHistory }
                ?.map { it.toCharsString() }?.toSet() ?: return false
            val archiveSigs = archiveInfo.signingInfo
                ?.let { it.apkContentsSigners ?: it.signingCertificateHistory }
                ?.map { it.toCharsString() }?.toSet() ?: return false
            installedSigs.isNotEmpty() && installedSigs == archiveSigs
        } else {
            @Suppress("DEPRECATION")
            val installedInfo = pm.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNATURES
            )
            @Suppress("DEPRECATION")
            val archiveInfo = pm.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.GET_SIGNATURES
            ) ?: return false
            if (archiveInfo.packageName != context.packageName) return false
            @Suppress("DEPRECATION")
            val installedSigs = installedInfo.signatures?.map { it.toCharsString() }?.toSet() ?: return false
            @Suppress("DEPRECATION")
            val archiveSigs = archiveInfo.signatures?.map { it.toCharsString() }?.toSet() ?: return false
            installedSigs.isNotEmpty() && installedSigs == archiveSigs
        }
    }

    fun triggerInstall(context: Context, apkFile: File): InstallResult {
        return try {
            val appCtx = context.applicationContext
            if (!apkFile.exists() || apkFile.length() <= 0L) {
                throw IOException("Downloaded APK file is missing")
            }
            if (!verifyApkSignature(appCtx, apkFile)) {
                apkFile.delete()
                throw SecurityException("APK signature verification failed")
            }
            if (!canRequestPackageInstalls(appCtx)) {
                openUnknownAppSourcesSettings(context)
                return InstallResult.NeedsPermission
            }

            val uri = FileProvider.getUriForFile(
                appCtx,
                "${appCtx.packageName}.fileprovider",
                apkFile
            )
            val activity = context.findActivity()

            @Suppress("DEPRECATION")
            val candidates = listOf(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, APK_MIME_TYPE)
                    clipData = ClipData.newRawUri("", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                },
                Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                    setDataAndType(uri, APK_MIME_TYPE)
                    clipData = ClipData.newRawUri("", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                }
            )

            var lastError: Throwable? = null
            for (intent in candidates) {
                val handlers = appCtx.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                if (handlers.isEmpty()) continue
                handlers.forEach { info ->
                    runCatching {
                        appCtx.grantUriPermission(
                            info.activityInfo.packageName,
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                }
                if (activity == null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val launched = runCatching {
                    if (activity != null) activity.startActivity(intent)
                    else appCtx.startActivity(intent)
                }.onFailure { lastError = it }.isSuccess
                if (launched) return InstallResult.Success
            }
            InstallResult.Failure(lastError ?: ActivityNotFoundException("No APK installer available on device"))
        } catch (e: Exception) {
            InstallResult.Failure(e)
        }
    }
}
