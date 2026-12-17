package com.radarix.app

import android.os.SystemClock
import androidx.media3.common.*
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.*
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession.ControllerInfo
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.guava.future

data class Health(
    val id: String? = null,
    val playing: Boolean = false,
    val requested: Boolean = false,
    val status: String = "Idle",
    val format: String = "",
    val retry: String = "",
    val error: String = "",
    val buffered: Long = 0,
)

class Engine {
    val level = MutableStateFlow<Float?>(null)
    val title = MutableStateFlow("")
    val volume = MutableStateFlow(1f)
    val health = MutableStateFlow(Health())
    val deadline = MutableStateFlow(0L)

    fun sleep(minutes: Int) {
        deadline.value = if (minutes == 0) 0L else SystemClock.elapsedRealtime() + minutes * 60000L
    }
}

fun retrySeconds(attempt: Int): Int? =
    if (attempt in 0..5) (1 shl attempt).coerceAtMost(30) else null

fun recoverable(code: Int, httpStatus: Int? = null) =
    code in 2000..2002 ||
        code == 1002 ||
        code == 1003 ||
        (code == 2004 && (httpStatus == 408 || httpStatus in 500..599))

fun Channel.media(withUri: Boolean = false) =
    MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(name)
                .setArtist("RADARIX")
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                .build()
        )
        .apply { if (withUri) setUri(url) }
        .build()

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class Catalogue(private val repo: Repository, private val scope: CoroutineScope) :
    MediaLibrarySession.Callback {
    private val root =
        MediaItem.Builder()
            .setMediaId("streams")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("Saved streams")
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS)
                    .build()
            )
            .build()

    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        params: LibraryParams?,
    ) = Futures.immediateFuture(LibraryResult.ofItem(root, params))

    private suspend fun streams() =
        withTimeoutOrNull(5000) { repo.library.filterNotNull().first().direct }.orEmpty()

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        scope.future {
            val list = if (parentId == root.mediaId) streams() else emptyList()
            val offset = (page.toLong() * pageSize).coerceIn(0, list.size.toLong()).toInt()
            LibraryResult.ofItemList(
                list.drop(offset).take(pageSize.coerceAtLeast(0)).map { it.media() },
                params,
            )
        }

    private suspend fun search(query: String) =
        streams().filter { it.name.contains(query.trim(), ignoreCase = true) }

    override fun onSearch(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        query: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> =
        scope.future {
            session.notifySearchResultChanged(browser, query, search(query).size, params)
            LibraryResult.ofVoid(params)
        }

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        scope.future {
            val results = search(query)
            val offset = (page.toLong() * pageSize).coerceIn(0, results.size.toLong()).toInt()
            LibraryResult.ofItemList(
                results.drop(offset).take(pageSize.coerceAtLeast(0)).map { it.media() },
                params,
            )
        }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onGetItem(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> =
        scope.future {
            val item =
                if (mediaId == root.mediaId) root else streams().find { it.id == mediaId }?.media()
            if (item == null) LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            else LibraryResult.ofItem(item, null)
        }

    override fun onAddMediaItems(
        session: MediaSession,
        controller: ControllerInfo,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<List<MediaItem>> =
        scope.future {
            // Always resolve local IDs. Never follow a URI supplied by an external controller.
            val allowed = streams().associateBy { it.id }
            mediaItems.take(100).mapNotNull { request ->
                val query = request.requestMetadata.searchQuery
                val match =
                    if (query == null) allowed[request.mediaId]
                    else
                        allowed.values.firstOrNull {
                            it.name.contains(query.trim(), ignoreCase = true)
                        }
                match?.media(true)
            }
        }
}

class RadioService : MediaLibraryService(), Player.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val repo
        get() = (application as RadarApp).repository

    private val engine
        get() = (application as RadarApp).engine

    private lateinit var player: ExoPlayer
    private lateinit var session: MediaLibrarySession
    private var attempts = 0
    private var retry: Job? = null
    private var stable: Job? = null

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val options = repo.options
        val network = getSystemService(android.net.ConnectivityManager::class.java)
        val control =
            object : DefaultLoadControl() {
                override fun shouldContinueLoading(parameters: LoadControl.Parameters) =
                    parameters.bufferedDurationUs < options.value.buffer * 1000000L &&
                        super.shouldContinueLoading(parameters)
            }
        // Restrict nested HLS playlists, segments and keys as well as the initial URL.
        val https =
            ResolvingDataSource.Factory(
                DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(false)
            ) { spec ->
                if (
                    options.value.wifi &&
                        network
                            .getNetworkCapabilities(network.activeNetwork)
                            ?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) != true
                )
                    throw java.io.IOException("Wi-Fi required")
                if (
                    spec.uri.scheme != "https" ||
                        spec.uri.host.isNullOrBlank() ||
                        spec.uri.userInfo != null
                )
                    throw java.io.IOException("HTTPS media required")
                spec
            }
        player =
            ExoPlayer.Builder(this, Signal(this, engine.level))
                .setMediaSourceFactory(DefaultMediaSourceFactory(https))
                .setLoadControl(control)
                .setAudioAttributes(AudioAttributes.DEFAULT, true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build()
        player.addListener(this)
        scope.launch { engine.volume.collect { player.volume = it } }
        scope.launch {
            options
                .map { it.economy }
                .distinctUntilChanged()
                .collect {
                    player.trackSelectionParameters =
                        player.trackSelectionParameters
                            .buildUpon()
                            .setMaxAudioBitrate(if (it) 64000 else Int.MAX_VALUE)
                            .setForceLowestBitrate(it)
                            .build()
                }
        }
        scope.launch {
            combine(options, connections()) { o, n -> o.wifi && n != "Wi-Fi" }
                .collect { blocked ->
                    if (blocked && player.currentMediaItem != null) {
                        player.pause()
                        player.stop()
                        cancelRetry()
                        engine.health.update { it.copy(error = "Wi-Fi required") }
                    }
                }
        }
        session = MediaLibrarySession.Builder(this, player, Catalogue(repo, scope)).build()
        scope.launch {
            engine.deadline.collectLatest { end ->
                if (end > 0) {
                    delay((end - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    player.pause()
                    engine.sleep(0)
                }
            }
        }
        scope.launch { repo.options.collect { if (!it.reconnect) cancelRetry() } }
        scope.launch {
            repo.library
                .filterNotNull()
                .map { it.direct }
                .distinctUntilChanged()
                .collect { session.notifyChildrenChanged("streams", it.size, null) }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onGetSession(controllerInfo: ControllerInfo) =
        session.takeIf {
            controllerInfo.packageName == packageName ||
                controllerInfo.isTrusted ||
                session.isAutomotiveController(controllerInfo) ||
                session.isAutoCompanionController(controllerInfo)
        }

    private fun cancelRetry() {
        retry?.cancel()
        engine.health.update { it.copy(retry = "") }
    }

    override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
        cancelRetry()
        attempts = 0
        if (item == null) engine.sleep(0)
        engine.health.value = Health(id = item?.mediaId)
    }

    override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) {
        if (!ready) cancelRetry()
    }

    override fun onPlaybackStateChanged(state: Int) {
        when (state) {
            Player.STATE_ENDED -> scheduleRetry()
            Player.STATE_BUFFERING -> cancelRetry()
            Player.STATE_IDLE,
            Player.STATE_READY -> Unit
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        engine.health.update { it.copy(error = error.errorCodeName) }
        val status = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        if (recoverable(error.errorCode, status)) scheduleRetry()
    }

    private fun scheduleRetry() {
        if (!player.playWhenReady || !repo.options.value.reconnect) return
        val seconds = retrySeconds(attempts) ?: return
        attempts++
        retry?.cancel()
        engine.health.update { it.copy(retry = "Retry $attempts of 6 in ${seconds}s") }
        retry =
            scope.launch {
                delay(seconds * 1000L)
                engine.health.update { it.copy(retry = "") }
                if (player.playWhenReady && repo.options.value.reconnect) {
                    player.seekToDefaultPosition()
                    player.prepare()
                }
            }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        stable?.cancel()
        if (!isPlaying) return
        val id = player.currentMediaItem?.mediaId ?: return
        scope.launch {
            runCatching { repo.record(id) }
                .onFailure { repo.error.value = "Could not save history" }
        }
        stable =
            scope.launch {
                delay(30000)
                attempts = 0
            }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onEvents(player: Player, events: Player.Events) {
        val status =
            when {
                player.currentMediaItem == null -> "Idle"
                player.playerError != null -> "Unavailable"
                !player.playWhenReady -> "Paused"
                player.isPlaying -> "Playing"
                player.playbackState == Player.STATE_ENDED -> "Ended"
                player.playbackState == Player.STATE_BUFFERING -> "Buffering"
                else -> "Waiting"
            }
        engine.title.value = player.mediaMetadata.title?.toString().orEmpty()
        val format = this.player.audioFormat
        engine.health.update {
            it.copy(
                id = player.currentMediaItem?.mediaId,
                playing = player.isPlaying,
                requested = player.playWhenReady,
                status = status,
                format =
                    format
                        ?.let { f ->
                            listOfNotNull(
                                    f.sampleMimeType,
                                    f.sampleRate.takeIf { r -> r > 0 }?.let { r -> "$r Hz" },
                                )
                                .joinToString(" · ")
                        }
                        .orEmpty(),
                buffered = player.totalBufferedDuration,
            )
        }
    }

    override fun onDestroy() {
        scope.cancel()
        player.removeListener(this)
        session.release()
        player.release()
        engine.health.value = Health()
        engine.sleep(0)
        super.onDestroy()
    }
}
