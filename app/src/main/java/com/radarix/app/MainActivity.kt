package com.radarix.app

import android.content.*
import android.net.*
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.*
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

private val teal = Color(0xFF53E6CB)
private val ink = Color(0xFF091117)
private val panel = Color(0xFF14232C)
private val muted = Color(0xFFA4BBC4)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = getSharedPreferences("radio", MODE_PRIVATE)
        prefs.getString("last_url", null)?.takeIf(::validStream)?.let {
            prefs
                .edit()
                .putString("custom", JSONObject().put(it, "Saved stream").toString())
                .remove("last_url")
                .apply()
        }
        setContent {
            MaterialTheme(
                colorScheme =
                    darkColorScheme(
                        primary = teal,
                        background = ink,
                        surface = panel,
                        secondaryContainer = Color(0xFF16524D),
                        onSecondaryContainer = teal,
                        onPrimary = ink,
                    )
            ) {
                Radio(prefs)
            }
        }
    }
}

private fun Context.network(): String {
    val manager = getSystemService(ConnectivityManager::class.java)
    val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return "Offline"
    val type =
        when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile"
            else -> "Network"
        }
    return "$type · " +
        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) "Internet validated"
        else "Internet unverified"
}

@Composable
private fun Radio(prefs: SharedPreferences) {
    val context = LocalContext.current
    var controller by remember { mutableStateOf<MediaController?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf("") }
    DisposableEffect(context) {
        val observer = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        prefs.registerOnSharedPreferenceChangeListener(observer)
        val future =
            MediaController.Builder(
                    context,
                    SessionToken(context, ComponentName(context, RadioService::class.java)),
                )
                .buildAsync()
        val listener =
            object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    revision++
                }
            }
        future.addListener(
            {
                if (!future.isCancelled)
                    runCatching { future.get() }
                        .onSuccess {
                            controller = it
                            it.addListener(listener)
                        }
                        .onFailure { failure = "Player connection failed" }
            },
            androidx.core.content.ContextCompat.getMainExecutor(context),
        )
        onDispose {
            controller?.removeListener(listener)
            MediaController.releaseFuture(future)
            prefs.unregisterOnSharedPreferenceChangeListener(observer)
        }
    }
    val player = controller
    val custom = remember(revision) { JSONObject(prefs.getString("custom", "{}")!!) }
    val channels =
        directory + custom.keys().asSequence().map { Channel(custom.getString(it), it) }.toList()
    val favourites = prefs.getStringSet("stars", emptySet()).orEmpty()
    val history = JSONArray(prefs.getString("history", "[]"))
    val recent =
        (0 until history.length()).mapNotNull { i ->
            channels.find { it.url == history.getString(i) }
        }
    val tabs = listOf("Browse", "Saved", "History", "Settings")
    val icons =
        listOf(
            Icons.Default.Search,
            Icons.Default.Favorite,
            Icons.AutoMirrored.Filled.List,
            Icons.Default.Settings,
        )
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var area by rememberSaveable { mutableStateOf(prefs.getString("area", "All regions")!!) }
    var tag by rememberSaveable { mutableStateOf("All") }
    var adding by rememberSaveable { mutableStateOf(false) }
    val current = player?.currentMediaItem
    val retry = prefs.getString("retry", null)
    val status =
        when {
            player == null -> "Connecting to player"
            retry != null -> retry
            player.playerError != null -> player.playerError!!.errorCodeName
            current == null -> "Idle"
            !player.playWhenReady -> "Paused"
            player.isPlaying -> "Playing"
            player.playbackState == Player.STATE_ENDED -> "Ended"
            player.playbackState == Player.STATE_BUFFERING -> "Buffering"
            else -> "Waiting"
        }
    fun play(channel: Channel) {
        if (channel.hosted) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(channel.url)))
                player?.pause()
                val visits = JSONArray(prefs.getString("history", "[]"))
                val urls = (0 until visits.length()).map { visits.getString(it) }
                prefs
                    .edit()
                    .putString(
                        "history",
                        JSONArray((listOf(channel.url) + urls).distinct().take(40)).toString(),
                    )
                    .apply()
            } catch (_: ActivityNotFoundException) {
                failure = "Install a browser to open Broadcastify"
            }
        } else if (player != null && validStream(channel.url)) {
            player.setMediaItem(
                MediaItem.Builder()
                    .setUri(channel.url)
                    .setMediaId(channel.url)
                    .setMediaMetadata(
                        MediaMetadata.Builder().setTitle(channel.name).setArtist("RADARIX").build()
                    )
                    .build()
            )
            player.prepare()
            player.play()
        }
    }
    if (adding)
        AddStream({ adding = false }) { channel ->
            prefs
                .edit()
                .putString("custom", custom.put(channel.url, channel.name).toString())
                .apply()
            adding = false
            tab = 1
            play(channel)
        }
    Scaffold(
        bottomBar = {
            Column {
                if (current != null) {
                    Row(
                        Modifier.fillMaxWidth().background(Color(0xFF103A39)).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(current.mediaMetadata.title.toString(), maxLines = 1)
                            Text(status, color = teal, fontSize = 12.sp)
                        }
                        val active =
                            player.playWhenReady &&
                                (retry != null ||
                                    player.playbackState in
                                        Player.STATE_BUFFERING..Player.STATE_READY)
                        TextButton(
                            onClick = {
                                if (active) player.pause()
                                else {
                                    player.seekToDefaultPosition()
                                    player.prepare()
                                    player.play()
                                }
                            }
                        ) {
                            Text(if (active) "Pause" else "Play")
                        }
                        IconButton(
                            onClick = {
                                player.pause()
                                player.stop()
                                player.clearMediaItems()
                            }
                        ) {
                            Icon(Icons.Default.Close, "Stop")
                        }
                    }
                }
                NavigationBar(containerColor = panel) {
                    tabs.forEachIndexed { i, title ->
                        NavigationBarItem(
                            tab == i,
                            { tab = i },
                            { Icon(icons[i], null) },
                            label = { Text(title) },
                        )
                    }
                }
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).padding(horizontal = 16.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "RADARIX",
                        color = teal,
                        letterSpacing = 4.sp,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(tabs[tab], style = MaterialTheme.typography.headlineMedium)
                }
                FilledTonalButton({ adding = true }, enabled = player != null) {
                    Icon(Icons.Default.Add, null)
                    Text("Stream")
                }
            }
            if (failure.isNotEmpty()) Text(failure, color = MaterialTheme.colorScheme.error)
            if (tab == 3) {
                Settings(prefs, status, revision)
                return@Column
            }
            val visible =
                when (tab) {
                    1 -> channels.filter { !it.hosted || it.url in favourites }
                    2 -> recent
                    else -> channels.filter { it.matches(query, area, tag) }
                }
            if (tab == 0) {
                OutlinedTextField(
                    query,
                    { query = it },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Search channels or regions") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = {
                        if (query.isNotEmpty())
                            IconButton({ query = "" }) { Icon(Icons.Default.Clear, "Clear") }
                    },
                )
            }
            key(tab, query) {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 10.dp),
                ) {
                    if (tab == 0)
                        item {
                            var menu by remember { mutableStateOf(false) }
                            Box {
                                TextButton({ menu = true }) {
                                    Text("$area ▾    ·    ${visible.size} channels")
                                }
                                DropdownMenu(menu, { menu = false }) {
                                    (listOf("All regions", "Australia", "USA") +
                                            channels.map { it.region })
                                        .distinct()
                                        .forEach {
                                            DropdownMenuItem(
                                                { Text(it) },
                                                {
                                                    area = it
                                                    prefs.edit().putString("area", it).apply()
                                                    menu = false
                                                },
                                            )
                                        }
                                }
                            }
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                (listOf("All") + channels.flatMap { it.categories })
                                    .distinct()
                                    .forEach { FilterChip(tag == it, { tag = it }, { Text(it) }) }
                            }
                        }
                    if (tab == 2)
                        item {
                            Text(
                                "Direct streams played and Broadcastify pages opened",
                                color = muted,
                            )
                            TextButton({ prefs.edit().remove("history").apply() }) {
                                Text("Clear history")
                            }
                        }
                    if (visible.isEmpty())
                        item {
                            Text(
                                listOf(
                                    "No matches. Try another region or category.",
                                    "Add a stream or tap a heart to save a channel.",
                                    "No recent channels.",
                                )[tab],
                                color = muted,
                            )
                        }
                    items(visible, key = { it.url }) { channel ->
                        val starred = channel.url in favourites
                        Card(
                            onClick = { play(channel) },
                            enabled = channel.hosted || player != null,
                            colors = CardDefaults.cardColors(containerColor = panel),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        channel.categories.joinToString(" / ").uppercase(),
                                        color = teal,
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                    Text(
                                        channel.name,
                                        Modifier.padding(vertical = 5.dp),
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Text(channel.region, color = muted, fontSize = 13.sp)
                                    Text(
                                        if (channel.hosted) "Open Broadcastify ↗"
                                        else "Play in RADARIX",
                                        color = teal,
                                        fontSize = 13.sp,
                                    )
                                }
                                IconButton({
                                    prefs
                                        .edit()
                                        .putStringSet(
                                            "stars",
                                            if (starred) favourites - channel.url
                                            else favourites + channel.url,
                                        )
                                        .apply()
                                }) {
                                    Icon(
                                        if (starred) Icons.Default.Favorite
                                        else Icons.Default.FavoriteBorder,
                                        if (starred) "Remove favourite" else "Favourite",
                                        tint = if (starred) teal else muted,
                                    )
                                }
                                if (!channel.hosted && tab == 1)
                                    IconButton({
                                        if (current?.mediaId == channel.url) {
                                            player?.stop()
                                            player?.clearMediaItems()
                                        }
                                        custom.remove(channel.url)
                                        prefs
                                            .edit()
                                            .putString("custom", custom.toString())
                                            .putStringSet("stars", favourites - channel.url)
                                            .putString(
                                                "history",
                                                JSONArray(recent.map { it.url } - channel.url)
                                                    .toString(),
                                            )
                                            .apply()
                                    }) {
                                        Icon(Icons.Default.Delete, "Delete stream")
                                    }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddStream(close: () -> Unit, save: (Channel) -> Unit) {
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Add HTTPS stream") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Only add authorised direct audio. URLs are saved locally. Avoid credentials and private tokens."
                )
                OutlinedTextField(
                    title,
                    { title = it },
                    label = { Text("Channel name") },
                    singleLine = true,
                )
                OutlinedTextField(
                    url,
                    { url = it.trim() },
                    label = { Text("https://…") },
                    singleLine = true,
                    isError = url.isNotEmpty() && !validStream(url),
                )
            }
        },
        confirmButton = {
            Button(
                { save(Channel(title.trim(), url)) },
                enabled = title.isNotBlank() && validStream(url),
            ) {
                Text("Save & play")
            }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

@Composable
private fun Settings(prefs: SharedPreferences, status: String, revision: Int) {
    val context = LocalContext.current
    var network by remember { mutableStateOf(context.network()) }
    LaunchedEffect(context) {
        while (true) {
            network = context.network()
            delay(3000)
        }
    }
    val reconnect = remember(revision) { prefs.getBoolean("reconnect", true) }
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Reconnect direct streams", Modifier.weight(1f))
            Switch(reconnect, { prefs.edit().putBoolean("reconnect", it).apply() })
        }
        HorizontalDivider()
        Text("DIAGNOSTICS", color = teal, letterSpacing = 2.sp)
        Text(network)
        Text("Player · $status")
        Text("Last playback error · ${prefs.getString("error", "None")}")
        HorizontalDivider()
        Text(
            "Broadcastify handles its own playback, sign-in and availability. Background controls here apply to direct streams only.",
            color = muted,
        )
        Text(
            "Respect local laws and provider terms. Never rely on public feeds for emergency alerts.",
            color = muted,
        )
        Text("RADARIX   /   0.2.0", color = teal)
    }
}
