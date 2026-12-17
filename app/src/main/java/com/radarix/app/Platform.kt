package com.radarix.app

import android.content.*
import android.net.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.*
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray

data class Coverage(val center: Place, val radius: Double, val source: String)

fun trustedOrigin(value: String) =
    runCatching {
            val uri = URI(value)
            uri.scheme == "https" &&
                !uri.host.isNullOrEmpty() &&
                uri.userInfo == null &&
                uri.path.isEmpty() &&
                uri.query == null &&
                uri.fragment == null &&
                (uri.port == -1 || uri.port in 1..65535)
        }
        .getOrDefault(false)

fun web(address: String, limit: Int = 1024 * 1024): String {
    val conn = URI(address).toURL().openConnection() as HttpsURLConnection
    try {
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 10000
        conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", "RADARIX-Android/" + BuildConfig.VERSION_NAME)
        require(conn.responseCode == 200)
        return conn.inputStream.use { input ->
            val output = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val count = input.read(buf)
                if (count < 0) break
                require(count + output.size() <= limit)
                output.write(buf, 0, count)
            }
            output.toString("UTF-8")
        }
    } finally {
        conn.disconnect()
    }
}

fun parseFeeds(text: String, origin: String): List<Channel> {
    val list = JSONArray(text)
    require(list.length() <= 500)
    return (0 until list.length())
        .map { i ->
            val row = list.getJSONObject(i)
            val url = row.getString("url")
            val uri = URI(url)
            require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null)
            val coverage =
                if (row.isNull("lat")) null
                else {
                    val lat = row.getDouble("lat")
                    val lon = row.getDouble("lon")
                    val radius = row.getDouble("radius")
                    val source = row.getString("source")
                    require(
                        lat in -90.0..90.0 &&
                            lon in -180.0..180.0 &&
                            radius > 0 &&
                            radius <= 1000 &&
                            URI(source).scheme == "https"
                    )
                    Coverage(Place(row.getString("name"), lat, lon), radius, source)
                }
            val id = row.getString("id")
            require(id.matches(Regex("[a-f0-9]{32}")))
            Channel(
                row.getString("name"),
                url,
                row.getString("region"),
                listOf(row.getString("category")),
                row.getString("provider"),
                "$origin/$id",
                coverage,
            )
        }
        .distinctBy { it.id }
}

class ExternalDirectory(
    context: Context,
    options: StateFlow<Options>,
    private val scope: CoroutineScope,
) {
    private val file = File(context.noBackupFilesDir, "operator-directory")
    val channels = MutableStateFlow<List<Channel>>(emptyList())
    val status = MutableStateFlow("Bundled directory")
    private val refresh = MutableStateFlow(0)

    fun reload() {
        refresh.value++
    }

    fun clear() {
        file.delete()
        channels.value = emptyList()
    }

    init {
        scope.launch {
            combine(options.map { it.origin }.distinctUntilChanged(), refresh) { url, _ -> url }
                .collectLatest { url ->
                    channels.value = emptyList()
                    if (!trustedOrigin(url)) {
                        status.value = "Bundled directory"
                        return@collectLatest
                    }
                    runCatching {
                        val cache = file.readText()
                        if (cache.substringBefore('\n') == url)
                            channels.value = parseFeeds(cache.substringAfter('\n'), url)
                    }
                    while (isActive) {
                        status.value = "Refreshing directory…"
                        try {
                            val text = web("$url/api/directory")
                            val result = parseFeeds(text, url)
                            currentCoroutineContext().ensureActive()
                            if (options.value.origin == url) {
                                channels.value = result
                                file.writeText(url + "\n" + text)
                                status.value =
                                    "${result.size} operator listings · refreshed " +
                                        java.text.DateFormat.getTimeInstance()
                                            .format(java.util.Date())
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            status.value =
                                "Refresh failed · ${channels.value.size} cached operator listings"
                        }
                        delay(3600000)
                    }
                }
        }
    }
}

@Composable
fun Platform(vm: RadioModel, o: Options) {
    val context = LocalContext.current
    var endpoint by remember(o.origin) { mutableStateOf(o.origin) }
    val status by vm.repo.remote.status.collectAsStateWithLifecycle()
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Label("Operator connection")
        Text(
            "Use the HTTPS origin provided by your administrator. Sign-in and encrypted calls open in your system browser. Never enter a password here."
        )
        OutlinedTextField(
            endpoint,
            { endpoint = it.trim().trimEnd('/') },
            label = { Text("Server origin") },
            singleLine = true,
        )
        Button(
            { vm.preferences { it.copy(origin = endpoint) } },
            enabled = trustedOrigin(endpoint) && endpoint != o.origin,
        ) {
            Text("Connect directory")
        }
        if (o.origin.isNotBlank()) {
            Text(status)
            TextButton({ vm.repo.remote.reload() }) { Text("Refresh now") }
            Label("Private voice · WebRTC")
            Text(
                "Verify the server address before signing in. Share each channel key separately. Use headphones for push-to-talk."
            )
            listOf("Networks & gateway manager" to "/", "Account & devices" to "/#account")
                .forEach { (label, path) ->
                    OutlinedButton({
                        vm.task {
                            vm.stop()
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(o.origin + path))
                            )
                        }
                    }) {
                        Text(label)
                    }
                }
            TextButton({
                vm.preferences { it.copy(origin = "") }
                vm.repo.remote.clear()
            }) {
                Text("Forget server and cache")
            }
        }
    }
}

@Composable
fun Legal() {
    val context = LocalContext.current
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Label("RADARIX " + BuildConfig.VERSION_NAME)
        Text(
            "Independent internet radio player. Only listen where authorised. RADARIX cannot receive radio or radar signals directly. Feed listings are not emergency alerts."
        )
        Text(
            "Public provider pages open externally. Optional location stays local. Private voice uses a separate server and browser session."
        )
        listOf(
                "Privacy policy" to "PRIVACY",
                "Terms of use" to "TERMS",
                "Licences" to "NOTICES",
                "Feed providers" to "PROVIDERS",
            )
            .forEach { (name, path) ->
                OutlinedButton({
                    runCatching {
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse(
                                    "https://github.com/LANC3R-AU/RADARIX-ANDROID/blob/main/docs/$path.md"
                                ),
                            )
                        )
                    }
                }) {
                    Text(name)
                }
            }
    }
}
