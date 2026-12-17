package com.radarix.app

import android.app.Activity
import android.os.Bundle
import android.graphics.Color
import android.widget.*
import android.view.ViewGroup
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlayer

class MainActivity : Activity() {
 private lateinit var player: ExoPlayer
 private lateinit var status: TextView
 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState)
  player = ExoPlayer.Builder(this).build()
  val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32,80,32,32); setBackgroundColor(Color.rgb(11,16,24)) }
  fun label(s: String, size: Float) = TextView(this).apply { text=s; textSize=size; setTextColor(Color.WHITE); setPadding(0,12,0,12) }
  root.addView(label("RADARIX",32f).apply { setTextColor(Color.rgb(53,217,170)) })
  root.addView(label("PUBLIC RADIO PLAYER",16f))
  status=label("No channel selected",18f); root.addView(status)
  val url=EditText(this).apply { hint="Authorised HTTPS audio stream URL"; inputType=17; setSingleLine(true); setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY) }
  val prefs=getSharedPreferences("radio",MODE_PRIVATE)
  url.setText(prefs.getString("last_url","")); root.addView(url)
  fun button(title:String, action:()->Unit) { root.addView(Button(this).apply { text=title; setOnClickListener { action() } }) }
  button("Play live stream") {
   val address=url.text.toString().trim()
   val uri=android.net.Uri.parse(address)
   if(uri.scheme!="https" || uri.host.isNullOrBlank()) { status.text="Enter a valid HTTPS stream URL" }
   else { prefs.edit().putString("last_url",address).apply(); player.setMediaItem(MediaItem.fromUri(address)); player.prepare(); player.play() }
  }
  button("Pause") { player.pause() }
  button("Stop") { player.stop(); player.clearMediaItems(); status.text="Stopped" }
  root.addView(label("Only use publicly available, authorised audio streams. Encrypted radio is not supported.",14f))
  player.addListener(object:Player.Listener {
   override fun onPlaybackStateChanged(state:Int) { status.text=when(state) { Player.STATE_BUFFERING -> "Connecting…"; Player.STATE_READY -> if(player.isPlaying) "Playing live audio" else "Ready"; Player.STATE_ENDED -> "Stream ended"; else -> "Idle" } }
   override fun onIsPlayingChanged(isPlaying:Boolean) { if(isPlaying) status.text="Playing live audio" else if(player.playbackState==Player.STATE_READY) status.text="Paused" }
   override fun onPlayerError(error:PlaybackException) { status.text="Stream unavailable: "+error.errorCodeName }
  })
  setContentView(ScrollView(this).apply { addView(root) })
 }
 override fun onStop() { super.onStop(); player.pause() }
 override fun onDestroy() { player.release(); super.onDestroy() }
}