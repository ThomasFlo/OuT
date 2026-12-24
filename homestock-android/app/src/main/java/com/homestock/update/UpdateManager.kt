package com.homestock.update

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.homestock.BuildConfig
import com.homestock.data.remote.ApiService
import com.homestock.data.remote.HostSelectionInterceptor
import com.homestock.data.remote.dto.AppVersionDto
import com.homestock.data.repository.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Drives the in-app self-update flow.
 *
 * Lifecycle of an update:
 * 1. [checkForUpdate] hits ``GET /app/version`` and decides whether the
 *    server's ``versionCode`` is strictly greater than ours.
 * 2. If so, the UI prompts the user. On consent, [downloadAndVerifyApk]
 *    streams the APK to ``cacheDir/updates/homestock-latest.apk`` and
 *    refuses it unless (a) the server published a SHA-256 and the file
 *    matches it, (b) the archive is HomeStock itself (same package name),
 *    (c) its versionCode is newer than the installed one and (d) it is
 *    signed with the same certificate as the installed app.
 * 3. [installApk] re-checks (b)–(d) and hands the file to the system
 *    PackageInstaller via a content:// URI exposed by our FileProvider.
 *
 * Why (d) matters even though Android checks signatures too: Android only
 * says "app not installed" at the very end, and the only way out is to
 * uninstall — which wipes objets created offline that never reached the NAS.
 * We refuse early with an explanation instead.
 */
@Singleton
class UpdateManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: ApiService,
    private val settingsRepository: SettingsRepository,
    private val hostInterceptor: HostSelectionInterceptor,
) {

    private val tag = "UpdateManager"

    val currentVersionCode: Int get() = BuildConfig.VERSION_CODE
    val currentVersionName: String get() = BuildConfig.VERSION_NAME

    /**
     * Returns the server's published version regardless of whether it is
     * newer than ours. ``null`` when the server is unreachable or no APK
     * has been published yet. Used for the "Version" panel in Settings.
     */
    suspend fun fetchServerVersion(): AppVersionDto? {
        applySavedNasAddress()
        val info = runCatching { api.appVersion() }.getOrElse { e ->
            Log.d(tag, "Update check failed: ${e.message}")
            return null
        }
        return info.takeIf { it.available }
    }

    /** Returns metadata for a newer release, or ``null`` if we're up to date. */
    suspend fun checkForUpdate(): AppVersionDto? =
        fetchServerVersion()?.takeIf { it.versionCode > currentVersionCode }

    /**
     * The update check can run at app start before MainViewModel has pushed
     * the saved NAS address into the HTTP client: apply it here too (only
     * once setup is done, so an address being tested in Setup is kept).
     */
    private suspend fun applySavedNasAddress() {
        runCatching {
            val s = settingsRepository.settings.first()
            if (s.setupCompleted) hostInterceptor.update(s.nasHost, s.nasPort)
        }
    }

    /**
     * Streams the APK into the app cache, verifies its SHA-256 against
     * [expectedSha256] (mandatory) and checks the archive itself (package,
     * version, signing certificate). Returns the local file or throws a
     * [SecurityException] with a user-facing French message.
     */
    suspend fun downloadAndVerifyApk(expectedSha256: String?): File = withContext(Dispatchers.IO) {
        val expected = expectedSha256?.trim()?.lowercase()
        if (expected.isNullOrEmpty() || !SHA256_HEX.matches(expected)) {
            throw SecurityException(
                "Le serveur n'a pas publié d'empreinte SHA-256 valide pour cette " +
                    "mise à jour : installation refusée par sécurité. Republiez l'APK " +
                    "sur le NAS (le script de publication calcule l'empreinte).",
            )
        }

        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Use a fresh filename each time to avoid serving a stale partial.
        val tmp = File(dir, "homestock-latest.apk.part")
        val target = File(dir, "homestock-latest.apk")
        tmp.delete()
        target.delete()

        val body: ResponseBody = api.downloadApk()
        body.use {
            it.byteStream().use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
        }

        val actual = sha256(tmp)
        if (!actual.equals(expected, ignoreCase = true)) {
            tmp.delete()
            throw SecurityException(
                "Empreinte SHA-256 inattendue (téléchargement corrompu ou altéré)",
            )
        }

        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        verifyArchive(target)
        target
    }

    /** True if the user has already granted "install from unknown sources" for us. */
    fun canInstallPackages(): Boolean =
        context.packageManager.canRequestPackageInstalls()

    /**
     * Opens the system settings page where the user grants the
     * "Install unknown apps" permission to HomeStock. The caller should
     * re-check [canInstallPackages] after the user returns.
     */
    fun openInstallSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /**
     * Re-verifies [apk] (package, version, signing certificate) then hands
     * it to the system PackageInstaller. Throws [SecurityException] (file
     * deleted) when the archive must not be installed.
     */
    suspend fun installApk(apk: File) {
        withContext(Dispatchers.IO) { verifyArchive(apk) }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apk,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK
                    or Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        context.startActivity(intent)
    }

    /**
     * Refuses (and deletes) [apk] unless it is HomeStock, newer than the
     * installed build and signed with the installed app's certificate.
     */
    private fun verifyArchive(apk: File) {
        try {
            if (!apk.isFile) {
                throw SecurityException("Fichier de mise à jour introuvable : relancez le téléchargement.")
            }
            val pm = context.packageManager
            val archive = archivePackageInfo(pm, apk)
                ?: throw SecurityException("Le fichier téléchargé n'est pas un APK Android valide.")
            if (archive.packageName != context.packageName) {
                throw SecurityException(
                    "L'APK téléchargé est une autre application (${archive.packageName}) : " +
                        "installation refusée.",
                )
            }
            val installed = installedPackageInfo(pm)
            if (archive.longVersionCode <= installed.longVersionCode) {
                throw SecurityException(
                    "L'APK téléchargé (build ${archive.longVersionCode}) n'est pas plus récent " +
                        "que la version installée (build ${installed.longVersionCode}).",
                )
            }
            val installedSigners = currentSigners(installed)
                ?: throw SecurityException("Impossible de lire la signature de l'application installée.")
            val archiveSigners = currentSigners(archive)
                ?: throw SecurityException(
                    "L'APK téléchargé n'est pas signé (ou sa signature est illisible) : " +
                        "installation refusée.",
                )
            val sameKey = archiveSigners == installedSigners ||
                // Key rotation (APK v3): the new certificate vouches for ours.
                (installedSigners.size == 1 && signingHistory(archive).containsAll(installedSigners))
            if (!sameKey) {
                throw SecurityException(
                    "L'APK téléchargé n'est pas signé avec la même clé que l'application " +
                        "installée. Android refuserait la mise à jour et il faudrait " +
                        "désinstaller (ce qui efface les objets non synchronisés). " +
                        "Recompile l'APK avec le keystore habituel (voir KEYSTORE.md).",
                )
            }
        } catch (e: SecurityException) {
            apk.delete()
            throw e
        }
    }

    @SuppressLint("PackageManagerGetSignatures")
    @Suppress("DEPRECATION")
    private fun archivePackageInfo(pm: PackageManager, apk: File): PackageInfo? {
        // GET_SIGNATURES as well: some platform versions only collect the
        // certificates of an archive when that (deprecated) flag is set.
        val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                apk.absolutePath,
                PackageManager.PackageInfoFlags.of(flags.toLong()),
            )
        } else {
            pm.getPackageArchiveInfo(apk.absolutePath, flags)
        }
    }

    @Suppress("DEPRECATION")
    private fun installedPackageInfo(pm: PackageManager): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            )
        } else {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        }

    /** SHA-256 of the certificates currently signing the package, or null if unknown. */
    private fun currentSigners(info: PackageInfo): Set<String>? {
        val signing = info.signingInfo ?: return null
        val certs = signing.apkContentsSigners
        if (certs.isNullOrEmpty()) return null
        return certs.map { sha256(it.toByteArray()) }.toSet()
    }

    /** Past + current certificates of a single-signer package (key rotation lineage). */
    private fun signingHistory(info: PackageInfo): Set<String> {
        val signing = info.signingInfo ?: return emptySet()
        if (signing.hasMultipleSigners()) return emptySet()
        val history = signing.signingCertificateHistory ?: return emptySet()
        return history.map { sha256(it.toByteArray()) }.toSet()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = stream.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private companion object {
        val SHA256_HEX = Regex("^[0-9a-f]{64}$")
    }
}
