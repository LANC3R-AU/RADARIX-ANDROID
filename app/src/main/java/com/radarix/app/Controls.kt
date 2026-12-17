package com.radarix.app

import android.app.PendingIntent
import android.appwidget.*
import android.content.*
import android.service.quicksettings.*
import android.widget.*
import androidx.media3.session.MediaController
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.guava.await

private const val TOGGLE = "com.radarix.app.TOGGLE"

private fun Context.control(done: () -> Unit) {
    val app = applicationContext as RadarApp
    CoroutineScope(Dispatchers.Main).launch {
        val future = app.controller()
        try {
            withTimeout(6500) {
                val p = future.await()
                val lib = app.repository.library.filterNotNull().first()
                val selected =
                    lib.find(app.repository.options.value.startup) ?: lib.direct.firstOrNull()
                if (p.currentMediaItem == null && selected == null)
                    Toast.makeText(app, "Add a direct stream in RADARIX first", Toast.LENGTH_LONG)
                        .show()
                else if (app.engine.health.value.retry.isNotEmpty()) p.pause()
                else p.toggle(selected)
            }
        } catch (_: Exception) {
            Toast.makeText(app, "Unable to connect to player", Toast.LENGTH_SHORT).show()
        } finally {
            MediaController.releaseFuture(future)
            done()
        }
    }
}

class RadioWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == TOGGLE) {
            val result = goAsync()
            context.control { result.finish() }
        } else super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = RemoteViews(context.packageName, R.layout.widget)
        views.setOnClickPendingIntent(
            R.id.title,
            PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        views.setOnClickPendingIntent(
            R.id.control,
            PendingIntent.getBroadcast(
                context,
                1,
                Intent(context, RadioWidget::class.java).setAction(TOGGLE),
                PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        manager.updateAppWidget(ids, views)
    }
}

class RadioTile : TileService() {
    private var watch: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        watch?.cancel()
        watch =
            CoroutineScope(Dispatchers.Main).launch {
                (application as RadarApp).engine.health.collect { h ->
                    qsTile?.apply {
                        state = if (h.playing) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                        label = "RADARIX · ${h.action()}"
                        updateTile()
                    }
                }
            }
    }

    override fun onStopListening() {
        watch?.cancel()
        super.onStopListening()
    }

    override fun onDestroy() {
        watch?.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        control {}
    }
}
