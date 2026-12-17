package com.radarix.app

import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

fun Health.action() =
    if (requested && (retry.isNotEmpty() || status in listOf("Playing", "Waiting", "Buffering")))
        "Pause"
    else "Play"

@Composable
fun AddStream(close: () -> Unit, save: (Channel) -> Unit) {
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Add direct stream") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Use an authorised HTTPS audio link. Avoid passwords and private tokens. Provider pages play externally."
                )
                OutlinedTextField(
                    title,
                    { title = it.take(90) },
                    singleLine = true,
                    label = { Text("Name") },
                )
                OutlinedTextField(
                    url,
                    { url = it.trim() },
                    singleLine = true,
                    label = { Text("HTTPS audio URL") },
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
fun Manage(vm: RadioModel, c: Channel, lib: Library, o: Options, close: () -> Unit) {
    var label by remember { mutableStateOf("") }
    var delete by remember { mutableStateOf(false) }
    val names = lib.groups.map { it.label }.distinct()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(c.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Label("Collections")
                names.forEach { name ->
                    val member = Membership(c.id, name)
                    FilterChip(
                        member in lib.groups,
                        {
                            vm.task {
                                if (member in lib.groups) vm.repo.dao.remove(member)
                                else vm.repo.dao.add(member)
                            }
                        },
                        { Text(name) },
                    )
                }
                OutlinedTextField(
                    label,
                    { label = it.take(40) },
                    singleLine = true,
                    label = { Text("New collection") },
                )
                TextButton(
                    {
                        val name = label.trim()
                        vm.task { vm.repo.dao.add(Membership(c.id, name)) }
                        label = ""
                    },
                    enabled =
                        label.isNotBlank() &&
                            label.trim() !in names + listOf("All saved", "Favourites", "Streams"),
                ) {
                    Text("Create and add")
                }
                if (!c.hosted) {
                    TextButton({
                        vm.preferences { it.copy(startup = if (o.startup == c.id) "" else c.id) }
                        close()
                    }) {
                        Text(
                            if (o.startup == c.id) "Remove startup selection"
                            else "Select on startup"
                        )
                    }
                    TextButton({
                        if (delete) {
                            vm.delete(c)
                            close()
                        } else delete = true
                    }) {
                        Text(
                            if (delete) "Confirm delete" else "Delete stream",
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Done") } },
    )
}

@Composable
fun PlayerPanel(vm: RadioModel, lib: Library, o: Options, h: Health, network: String) {
    val c = lib.find(h.id ?: o.startup)
    val end by vm.engine.deadline.collectAsStateWithLifecycle()
    var remaining by remember { mutableLongStateOf(0) }
    LaunchedEffect(end) {
        while (end > 0) {
            remaining = (end - SystemClock.elapsedRealtime()).coerceAtLeast(0)
            delay(1000)
        }
    }
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Label("Direct audio · ${h.status}")
        Text(c?.name ?: "Choose a stream", style = MaterialTheme.typography.headlineMedium)
        Row {
            Button(vm::toggle, enabled = c != null) { Text(h.action()) }
            TextButton(vm::stop, enabled = h.id != null) { Text("Stop") }
        }
        val volume by vm.engine.volume.collectAsStateWithLifecycle()
        val title by vm.engine.title.collectAsStateWithLifecycle()
        val level by vm.engine.level.collectAsStateWithLifecycle()
        if (h.playing && title.isNotBlank() && title != c?.name) Text(title)
        if (h.playing && level != null) {
            Label("Decoded audio · peak")
            LinearProgressIndicator(progress = { level ?: 0f }, modifier = Modifier.fillMaxWidth())
        }
        Text("Player volume · ${(volume*100).toInt()}%")
        Slider(volume, { vm.engine.volume.value = it })
        if (h.id != null) {
            Label(
                if (end > 0) "Sleep in ${remaining/60000}m ${(remaining/1000)%60}s"
                else "Sleep timer"
            )
            Choices(listOf("Off", "15 min", "30 min", "60 min"), if (end == 0L) "Off" else "") {
                vm.engine.sleep(it.substringBefore(' ').toIntOrNull() ?: 0)
            }
        }
        Diagnostics(h, network)
        Label("Switch stream")
        lib.direct.forEach { stream -> OutlinedButton({ vm.play(stream) }) { Text(stream.name) } }
        if (lib.direct.isEmpty()) Text("Use + to add authorised direct audio.")
    }
}

@Composable
fun Diagnostics(h: Health, network: String) {
    Label("Diagnostics")
    Text(
        listOf(
                network,
                h.status,
                h.format,
                h.retry,
                h.error.takeIf { it.isNotBlank() }?.let { "Last error · $it" }.orEmpty(),
            )
            .filter { it.isNotBlank() }
            .joinToString("  ·  ")
    )
    if (h.id != null) Text("Buffer at last player event · ${h.buffered} ms", color = muted)
}

@Composable
fun Settings(vm: RadioModel, o: Options, lib: Library, h: Health, network: String) {
    val export =
        rememberLauncherForActivityResult(CreateDocument("application/json")) {
            it?.let { vm.transfer(it, true) }
        }
    val importFile =
        rememberLauncherForActivityResult(OpenDocument()) { it?.let { vm.transfer(it, false) } }
    var confirm by remember { mutableStateOf(false) }
    if (confirm)
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete local data?") },
            text = {
                Text(
                    "Remove saved channels, collections, preferences, history and encryption key. Exported files stay on your device."
                )
            },
            confirmButton = {
                TextButton({
                    confirm = false
                    vm.wipe()
                }) {
                    Text("Delete all")
                }
            },
            dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
        )
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        listOf(Page.Networks, Page.Updates, Page.About).forEach { p ->
            OutlinedButton({ vm.page.value = p }) { Text(p.title) }
        }
        Label("Startup screen")
        Select(o.startPage, listOf("Home", "Browse", "Map", "Saved")) { v ->
            vm.preferences { it.copy(startPage = v) }
        }
        Label("Appearance")
        Choices(themes, o.theme) { theme -> vm.preferences { it.copy(theme = theme) } }
        HorizontalDivider()
        Label("Direct playback")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Automatic reconnection", Modifier.weight(1f))
            Switch(o.reconnect, { on -> vm.preferences { it.copy(reconnect = on) } })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Wi-Fi only · direct streams", Modifier.weight(1f))
            Switch(o.wifi, { v -> vm.preferences { it.copy(wifi = v) } })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Prefer low bitrate when available", Modifier.weight(1f))
            Switch(o.economy, { v -> vm.preferences { it.copy(economy = v) } })
        }
        Text("Target forward buffer")
        Choices(buffers.map { "$it s" }, "${o.buffer} s") { v ->
            vm.preferences { it.copy(buffer = v.substringBefore(' ').toInt()) }
        }
        Text("Startup selection · ${lib.find(o.startup)?.name?:"None"}")
        Text("Set a stream from its ⋮ menu. Audio starts only on request.", color = muted)
        Diagnostics(h, network)
        HorizontalDivider()
        Label("Local data")
        Text(
            "Export includes preferences and saved regions. Stream URLs and listening history stay private."
        )
        OutlinedButton({ export.launch("radarix-settings.json") }) { Text("Export settings") }
        OutlinedButton({ importFile.launch(arrayOf("application/json", "text/plain")) }) {
            Text("Import settings")
        }
        TextButton({ confirm = true }) {
            Text("Delete local data", color = MaterialTheme.colorScheme.error)
        }
        Label("RADARIX ${BuildConfig.VERSION_NAME}")
        Text(
            "Approximate location stays on this device. Direct streaming contacts the host you select. Broadcastify opens externally under its own terms. No tracking or analytics."
        )
        Text(
            "Listen only where permitted. Public feeds can be delayed or unavailable. Use official channels for emergency information."
        )
        Text(
            "Maps and city centres © Natural Earth, public domain. AndroidX and Kotlin under Apache 2.0.",
            color = muted,
        )
    }
}
