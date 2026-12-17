package com.radarix.app

import android.content.*
import android.net.*
import androidx.lifecycle.*
import androidx.media3.common.Player
import androidx.media3.session.*
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.guava.await

fun Context.controller() =
    MediaController.Builder(this, SessionToken(this, ComponentName(this, RadioService::class.java)))
        .buildAsync()

fun MediaController.toggle(default: Channel?) {
    when {
        currentMediaItem == null ->
            default?.let {
                setMediaItem(it.media())
                prepare()
                play()
            }
        playWhenReady && playbackState in Player.STATE_BUFFERING..Player.STATE_READY -> pause()
        else -> {
            seekToDefaultPosition()
            prepare()
            play()
        }
    }
}

fun Context.connections() = callbackFlow {
    val manager = getSystemService(ConnectivityManager::class.java)
    fun report() {
        val c = manager.getNetworkCapabilities(manager.activeNetwork)
        trySend(
            when {
                c == null -> "Offline"
                !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ->
                    "Internet unverified"
                c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
                else -> "Connected"
            }
        )
    }
    val observer =
        object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) = report()

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                report()
        }
    manager.registerDefaultNetworkCallback(observer)
    report()
    awaitClose { manager.unregisterNetworkCallback(observer) }
}

enum class Page(val title: String) {
    Home("Home"),
    Browse("Directory"),
    Map("Nearby"),
    Saved("Saved"),
    History("History"),
    Settings("Settings"),
    Player("Player"),
    Networks("Private networks"),
    Updates("Update centre"),
    About("About & legal"),
}

data class Filters(
    val query: String = "",
    val tag: String = "All",
    val city: String = "",
    val group: String = "",
)

class RadioModel(private val app: RadarApp, val repo: Repository, val engine: Engine) :
    ViewModel() {
    val page = MutableStateFlow(Page.Home)
    val filters = MutableStateFlow(Filters())
    val network =
        app.connections()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "Checking network")
    val notice = repo.error
    val updater = Updates(app, viewModelScope)
    val ready = MutableStateFlow(false)
    private val connection = app.controller()
    private var player: MediaController? = null

    init {
        task {
            player = connection.await()
            ready.value = true
        }
    }

    override fun onCleared() {
        MediaController.releaseFuture(connection)
    }

    fun task(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice.value =
                    "Action failed. Check the file, player or device settings and try again."
            }
        }
    }

    fun preferences(change: (Options) -> Options) = task { repo.update(change) }

    fun browse(area: String, city: String = "") {
        filters.value = Filters(city = city)
        preferences { it.copy(area = area) }
        page.value = Page.Browse
    }

    fun play(c: Channel) = task {
        if (c.hosted) {
            app.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(c.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            player?.pause()
            repo.record(c.id)
        } else {
            val p = connection.await()
            p.setMediaItem(c.media())
            p.prepare()
            p.play()
            page.value = Page.Player
        }
    }

    fun save(c: Channel) = task {
        require(validStream(c.url) && c.name.isNotBlank())
        repo.add(c)
        withTimeout(5000) { repo.library.first { it?.find(c.id) != null } }
        play(c)
    }

    fun toggle() {
        if (engine.health.value.retry.isNotBlank()) player?.pause()
        else player?.toggle(repo.library.value?.find(repo.options.value.startup))
    }

    fun stop() {
        player?.apply {
            pause()
            stop()
            clearMediaItems()
        }
        engine.sleep(0)
    }

    fun delete(c: Channel) = task {
        if (engine.health.value.id == c.id) stop()
        repo.remove(c.id)
    }

    fun wipe() = task {
        stop()
        updater.reset()
        repo.wipe()
        filters.value = Filters()
        page.value = Page.Home
        notice.value = "Local library and settings deleted"
    }

    fun transfer(uri: Uri, export: Boolean) = task {
        withContext(Dispatchers.IO) {
            if (export)
                requireNotNull(app.contentResolver.openOutputStream(uri, "wt"))
                    .bufferedWriter()
                    .use { it.write(repo.options.value.export()) }
            else {
                val data = ByteArrayOutputStream()
                requireNotNull(app.contentResolver.openInputStream(uri)).use { input ->
                    val buf = ByteArray(4096)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        require(data.size() + n <= 32768)
                        data.write(buf, 0, n)
                    }
                }
                val o = Options.parse(data.toString("UTF-8"))
                repo.update {
                    o.copy(
                        origin = it.origin,
                        startup =
                            o.startup.takeIf { repo.library.value?.find(it) != null }.orEmpty(),
                    )
                }
            }
        }
        notice.value = if (export) "Settings exported" else "Settings imported"
    }
}
