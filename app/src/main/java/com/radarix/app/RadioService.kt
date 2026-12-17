package com.radarix.app

import android.os.Handler
import android.os.Looper
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import org.json.JSONArray

class RadioService : MediaSessionService(), Player.Listener {
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaSession
    private val prefs by lazy { getSharedPreferences("radio", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private var attempts = 0
    private val reset = Runnable { attempts = 0 }
    private val retry = Runnable {
        prefs.edit().remove("retry").apply()
        if (player.playWhenReady && prefs.getBoolean("reconnect", true)) {
            player.seekToDefaultPosition()
            player.prepare()
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        prefs.edit().remove("retry").apply()
        player =
            ExoPlayer.Builder(this)
                .setAudioAttributes(AudioAttributes.DEFAULT, true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build()
        player.addListener(this)
        session = MediaSession.Builder(this, player).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) =
        session.takeIf { controllerInfo.packageName == packageName || controllerInfo.isTrusted }

    private fun cancelRetry() {
        handler.removeCallbacks(retry)
        prefs.edit().remove("retry").apply()
    }

    override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
        cancelRetry()
        attempts = 0
    }

    override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) {
        if (!ready) cancelRetry()
    }

    override fun onPlaybackStateChanged(state: Int) {
        when (state) {
            Player.STATE_ENDED -> scheduleRetry("Stream ended")
            Player.STATE_BUFFERING -> cancelRetry()
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        prefs.edit().putString("error", error.errorCodeName).apply()
        if (
            error.errorCode in 2000..2002 ||
                error.errorCode == 2004 ||
                error.errorCode == 1002 ||
                error.errorCode == 1003
        )
            scheduleRetry(error.errorCodeName)
    }

    private fun scheduleRetry(reason: String) {
        if (!player.playWhenReady || !prefs.getBoolean("reconnect", true) || attempts >= 6) return
        val seconds = (1 shl attempts++).coerceAtMost(30)
        prefs.edit().putString("retry", "$reason · retry $attempts/6 in ${seconds}s").apply()
        handler.postDelayed(retry, seconds * 1000L)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        handler.removeCallbacks(reset)
        if (!isPlaying) return
        handler.postDelayed(reset, 30000)
        val id = player.currentMediaItem?.mediaId ?: return
        val history = JSONArray(prefs.getString("history", "[]"))
        val ids = (0 until history.length()).map { history.getString(it) }
        prefs
            .edit()
            .putString("history", JSONArray((listOf(id) + ids).distinct().take(40)).toString())
            .apply()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        player.removeListener(this)
        session.release()
        player.release()
        super.onDestroy()
    }
}
