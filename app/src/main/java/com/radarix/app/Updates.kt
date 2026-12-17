package com.radarix.app

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.*
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.*

const val releaseRoot = "https://github.com/LANC3R-AU/RADARIX-ANDROID/releases"
private const val apiRoot = "https://api.github.com/repos/LANC3R-AU/RADARIX-ANDROID/releases"

data class Version(val core: List<Int>, val pre: List<String>) : Comparable<Version> {
    override fun compareTo(other: Version): Int {
        for (i in 0..2) if (core[i] != other.core[i]) return core[i].compareTo(other.core[i])
        if (pre.isEmpty() != other.pre.isEmpty()) return if (pre.isEmpty()) 1 else -1
        for (i in 0 until minOf(pre.size, other.pre.size)) {
            val l = pre[i]
            val r = other.pre[i]
            if (l == r) continue
            val a = l.toLongOrNull()
            val b = r.toLongOrNull()
            return when {
                a != null && b != null -> a.compareTo(b)
                a != null -> -1
                b != null -> 1
                else -> l.compareTo(r)
            }
        }
        return pre.size.compareTo(other.pre.size)
    }

    companion object {
        fun parse(value: String): Version {
            require(
                value.matches(
                    Regex(
                        """(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(-[a-zA-Z0-9-]+(\.[a-zA-Z0-9-]+)*)?"""
                    )
                )
            )
            val pre = value.substringAfter('-', "").split('.').filter { it.isNotEmpty() }
            require(
                pre.none {
                    it.all(Char::isDigit) &&
                        (it.length > 1 && it.startsWith("0") || it.toLongOrNull() == null)
                }
            )
            return Version(value.substringBefore('-').split('.').map { it.toInt() }, pre)
        }
    }
}

data class Release(val tag: String, val notes: String, val version: Version) {
    val filename
        get() = "RADARIX-$tag.apk"
}

fun releases(raw: String, preview: Boolean): Release? {
    val all = JSONArray(raw)
    return (0 until all.length())
        .mapNotNull { i ->
            val row = all.getJSONObject(i)
            val tag = row.getString("tag_name")
            if (row.optBoolean("draft") || !tag.startsWith("v")) return@mapNotNull null
            val ver =
                runCatching { Version.parse(tag.drop(1)) }.getOrNull() ?: return@mapNotNull null
            if (!preview && (ver.pre.isNotEmpty() || row.optBoolean("prerelease")))
                return@mapNotNull null
            val result = Release(tag, row.optString("body").take(12000), ver)
            val assets = row.getJSONArray("assets")
            val names = (0 until assets.length()).map { assets.getJSONObject(it).getString("name") }
            result.takeIf { "SHA256SUMS" in names && it.filename in names }
        }
        .maxByOrNull { it.version }
}

fun checksum(file: File, text: String, name: String): Boolean {
    val expected =
        text.lines().singleOrNull { it.endsWith("  $name") }?.substringBefore("  ") ?: return false
    val sha = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(65536)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            sha.update(buf, 0, n)
        }
    }
    return expected == sha.digest().joinToString("") { "%02x".format(it) }
}

@Suppress("DEPRECATION")
fun compatible(context: Context, file: File, version: String): Boolean {
    val pm = context.packageManager
    val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
    val archive = pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES) ?: return false
    val signatures = archive.signatures
    return archive.packageName == context.packageName &&
        archive.versionName == version &&
        archive.versionCode > installed.versionCode &&
        !signatures.isNullOrEmpty() &&
        signatures.toSet() == installed.signatures?.toSet()
}

private suspend fun fetchAsset(url: String, target: File, limit: Long, progress: (Float) -> Unit) {
    var next = URI(url)
    repeat(5) {
        require(
            next.scheme == "https" &&
                next.userInfo == null &&
                next.port in listOf(-1, 443) &&
                next.host in
                    listOf(
                        "github.com",
                        "release-assets.githubusercontent.com",
                        "objects.githubusercontent.com",
                    )
        )
        val conn = next.toURL().openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            if (conn.responseCode in listOf(301, 302, 303, 307, 308)) {
                next = next.resolve(requireNotNull(conn.getHeaderField("Location")))
            } else {
                require(conn.responseCode == 200 && conn.contentLengthLong <= limit)
                target.outputStream().use { out ->
                    conn.inputStream.use { input ->
                        var total = 0L
                        val bytes = ByteArray(65536)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(bytes)
                            if (n < 0) break
                            total += n
                            require(total <= limit)
                            out.write(bytes, 0, n)
                            progress(
                                if (conn.contentLengthLong > 0)
                                    total.toFloat() / conn.contentLengthLong
                                else -1f
                            )
                        }
                    }
                }
                return
            }
        } finally {
            conn.disconnect()
        }
    }
    error("Too many redirects")
}

class Updates(private val context: Context, private val scope: CoroutineScope) {
    private val folder = File(context.cacheDir, "updates")
    private val apk = File(folder, "update.apk")
    private val sums = File(folder, "checksums")
    private val prefs = context.getSharedPreferences("updates", 0)
    val latest = MutableStateFlow<Release?>(null)
    val message = MutableStateFlow("Ready to check GitHub Releases")
    val progress = MutableStateFlow<Float?>(null)
    val verified = MutableStateFlow(false)
    private var job: Job? = null

    fun cancel() {
        job?.cancel()
    }

    fun reset() {
        cancel()
        prefs.edit().clear().apply()
        apk.delete()
        sums.delete()
        latest.value = null
        verified.value = false
    }

    fun check(options: Options, auto: Boolean = false) {
        if (job?.isActive == true) return
        if (auto && System.currentTimeMillis() - prefs.getLong("last", 0) < 86400000) return
        job =
            scope.launch {
                verified.value = false
                latest.value = null
                message.value = "Checking GitHub…"
                progress.value = -1f
                try {
                    val result =
                        withContext(Dispatchers.IO) {
                            releases(web("$apiRoot?per_page=100", 4194304), options.preview)
                        }
                    prefs.edit().putLong("last", System.currentTimeMillis()).apply()
                    latest.value = result
                    message.value =
                        when {
                            result == null -> "No eligible signed-release assets found"
                            result.version <= Version.parse(BuildConfig.VERSION_NAME) ->
                                "No newer version"
                            else -> "Update available"
                        }
                    if (
                        auto &&
                            options.alerts &&
                            result != null &&
                            result.version > Version.parse(BuildConfig.VERSION_NAME)
                    ) {
                        context.let {
                            (it as RadarApp).repository.error.value =
                                "RADARIX ${result.tag} available in Update centre"
                        }
                    }
                } catch (_: CancellationException) {
                    message.value = "Cancelled"
                } catch (_: Exception) {
                    message.value = "Check failed. Check connectivity or GitHub API limits."
                } finally {
                    progress.value = null
                }
            }
    }

    fun download() {
        val r = latest.value ?: return
        if (job?.isActive == true || r.version <= Version.parse(BuildConfig.VERSION_NAME)) return
        job =
            scope.launch {
                progress.value = -1f
                verified.value = false
                try {
                    message.value = "Downloading and verifying…"
                    withContext(Dispatchers.IO) {
                        folder.mkdirs()
                        val base = "$releaseRoot/download/${r.tag}/"
                        fetchAsset(base + "SHA256SUMS", sums, 65536) {}
                        fetchAsset(base + r.filename, apk, 200000000) { progress.value = it }
                        require(
                            checksum(apk, sums.readText(), r.filename) &&
                                compatible(context, apk, r.tag.drop(1))
                        )
                    }
                    verified.value = true
                    message.value = "Checksum, package, version and signing identity match"
                } catch (_: CancellationException) {
                    message.value = "Cancelled"
                } catch (_: Exception) {
                    message.value =
                        "Download or integrity check failed. Retry from a trusted connection. Debug builds cannot update to a different signing key."
                } finally {
                    if (!verified.value) apk.delete()
                    progress.value = null
                }
            }
    }

    fun install() {
        if (!verified.value) return
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(
                Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + context.packageName),
                    )
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    }
}

@Composable
fun UpdateCentre(vm: RadioModel, o: Options) {
    val updater = vm.updater
    val latest by updater.latest.collectAsStateWithLifecycle()
    val progress by updater.progress.collectAsStateWithLifecycle()
    val ready by updater.verified.collectAsStateWithLifecycle()
    val status by updater.message.collectAsStateWithLifecycle()
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Label("Installed · " + BuildConfig.VERSION_NAME)
        Text("GitHub Releases · LANC3R-AU")
        Choices(
            listOf("Stable", "Include previews"),
            if (o.preview) "Include previews" else "Stable",
        ) {
            if (progress == null) {
                updater.reset()
                vm.preferences { v -> v.copy(preview = it != "Stable") }
            }
        }
        Row {
            Text("Check at startup · daily", Modifier.weight(1f))
            Switch(o.automatic, { v -> vm.preferences { it.copy(automatic = v) } })
        }
        Row {
            Text("Show in-app update alerts", Modifier.weight(1f))
            Switch(o.alerts, { v -> vm.preferences { it.copy(alerts = v) } })
        }
        Button({ updater.check(o) }, enabled = progress == null) { Text("Check for updates") }
        Text(status)
        if (progress != null) {
            if (progress!! < 0) LinearProgressIndicator()
            else LinearProgressIndicator(progress = { progress ?: 0f })
            TextButton({ updater.cancel() }) { Text("Cancel") }
        }
        latest?.let { r ->
            Label(r.tag)
            if (r.version > Version.parse(BuildConfig.VERSION_NAME) && progress == null) {
                if (ready)
                    Button({ vm.task { updater.install() } }) {
                        Text("Continue to Android installer")
                    }
                else Button({ updater.download() }) { Text("Download APK") }
            }
            Text(r.notes)
        }
    }
}
