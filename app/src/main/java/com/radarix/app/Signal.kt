package com.radarix.app

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.MutableStateFlow

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class Signal(context: Context, val level: MutableStateFlow<Float?>) :
    DefaultRenderersFactory(context), TeeAudioProcessor.AudioBufferSink {
    private var pcm = false
    private var last = 0L

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink =
        DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(TeeAudioProcessor(this)))
            .build()

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        pcm = encoding == C.ENCODING_PCM_16BIT
        level.value = null
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (!pcm || level.subscriptionCount.value == 0 || SystemClock.elapsedRealtime() - last < 85)
            return
        last = SystemClock.elapsedRealtime()
        val data = buffer.duplicate().order(ByteOrder.nativeOrder())
        var peak = 0
        while (data.remaining() >= 2) peak = maxOf(peak, kotlin.math.abs(data.short.toInt()))
        level.value = peak / 32768f
    }
}
