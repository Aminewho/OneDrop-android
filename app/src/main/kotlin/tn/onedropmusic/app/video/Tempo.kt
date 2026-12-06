@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tn.onedropmusic.app.video

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * The video player's tempo: Signalsmith Stretch (the stem player's engine) in ExoPlayer's audio, in
 * place of its own (Sonic, made for speech, which sounds worse on music slowed down). ExoPlayer
 * still keeps the video in step with the sound: it asks [TempoChain.getMediaDuration] how much of
 * the video the sound played so far covers.
 *
 * At the original tempo nothing is processed (as the stem player: Signalsmith isn't transparent).
 */
class TempoRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
        DefaultAudioSink.Builder(context).setAudioProcessorChain(TempoChain()).build()
}

/** ExoPlayer's speed goes to [TempoProcessor]; the pitch stays. */
class TempoChain : AudioProcessorChain {
    private val tempo = TempoProcessor()

    override fun getAudioProcessors(): Array<AudioProcessor> = arrayOf(tempo)

    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
        tempo.setSpeed(playbackParameters.speed)
        return PlaybackParameters(playbackParameters.speed, 1f)
    }

    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean) = false

    override fun getMediaDuration(playoutDuration: Long): Long = tempo.mediaDuration(playoutDuration)

    override fun getSkippedOutputFrameCount() = 0L
}

/**
 * 16-bit PCM through a native [TempoStream], one per stretch of steady playing: ExoPlayer flushes
 * it on a seek, and drains it then flushes it on a new speed, as it does Sonic.
 */
class TempoProcessor : AudioProcessor {
    @Volatile private var speed = 1f
    private var pendingFormat = AudioFormat.NOT_SET
    private var format = AudioFormat.NOT_SET
    @Volatile private var activeSpeed = 1f
    private var stream: TempoStream? = null
    private var inputEnded = false
    private var samples = ShortArray(0)
    private var buffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER

    fun setSpeed(value: Float) {
        speed = value
    }

    /** The media time [playoutUs] of output covers: output frame k is input frame k × speed. */
    fun mediaDuration(playoutUs: Long): Long = if (stream != null) (playoutUs * activeSpeed.toDouble()).toLong() else playoutUs

    override fun configure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount !in 1..2) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        pendingFormat = inputAudioFormat
        return inputAudioFormat
    }

    override fun isActive() = pendingFormat != AudioFormat.NOT_SET && abs(speed - 1f) >= 0.001f

    override fun queueInput(inputBuffer: ByteBuffer) {
        val s = stream ?: return
        val frames = inputBuffer.remaining() / format.bytesPerFrame
        if (frames == 0) return
        val count = frames * format.channelCount
        if (samples.size < count) samples = ShortArray(count)
        inputBuffer.order(ByteOrder.nativeOrder()).asShortBuffer().get(samples, 0, count)
        inputBuffer.position(inputBuffer.position() + frames * format.bytesPerFrame)
        s.queue(samples, frames)
    }

    override fun queueEndOfStream() {
        stream?.end()
        inputEnded = true
    }

    override fun getOutput(): ByteBuffer {
        val s = stream
        if (s != null && outputBuffer === AudioProcessor.EMPTY_BUFFER) {
            val frames = s.pending()
            if (frames > 0) {
                val count = frames * format.channelCount
                if (samples.size < count) samples = ShortArray(count)
                val read = s.read(samples, frames)
                val bytes = read * format.bytesPerFrame
                if (buffer.capacity() < bytes) {
                    buffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
                } else {
                    buffer.clear()
                }
                buffer.asShortBuffer().put(samples, 0, read * format.channelCount)
                buffer.limit(bytes)
                outputBuffer = buffer
            }
        }
        val out = outputBuffer
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        return out
    }

    override fun isEnded() = inputEnded && (stream?.pending() ?: 0) == 0 && outputBuffer === AudioProcessor.EMPTY_BUFFER

    override fun flush() {
        stream?.close()
        stream = null
        if (isActive()) {
            format = pendingFormat
            activeSpeed = speed
            stream = TempoStream(format.channelCount, format.sampleRate, speed.toDouble())
        }
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        inputEnded = false
    }

    override fun reset() {
        flushStream()
        speed = 1f
        activeSpeed = 1f
        pendingFormat = AudioFormat.NOT_SET
        format = AudioFormat.NOT_SET
        buffer = AudioProcessor.EMPTY_BUFFER
        samples = ShortArray(0)
    }

    private fun flushStream() {
        stream?.close()
        stream = null
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        inputEnded = false
    }
}

/** src/main/cpp/audio/tempo_stream.h. Not thread-safe: ExoPlayer's playback thread only. */
class TempoStream(channels: Int, sampleRate: Int, speed: Double) : AutoCloseable {
    private var handle = nativeCreate(channels, sampleRate, speed)

    fun queue(samples: ShortArray, frames: Int) = nativeQueue(handle, samples, frames)
    fun end() = nativeEnd(handle)
    fun pending(): Int = nativePending(handle)
    fun read(samples: ShortArray, maxFrames: Int): Int = nativeRead(handle, samples, maxFrames)

    override fun close() {
        if (handle != 0L) nativeDestroy(handle)
        handle = 0L
    }

    private companion object {
        init {
            System.loadLibrary("tempo")
        }

        @JvmStatic external fun nativeCreate(channels: Int, sampleRate: Int, speed: Double): Long
        @JvmStatic external fun nativeQueue(handle: Long, samples: ShortArray, frames: Int)
        @JvmStatic external fun nativeEnd(handle: Long)
        @JvmStatic external fun nativePending(handle: Long): Int
        @JvmStatic external fun nativeRead(handle: Long, samples: ShortArray, maxFrames: Int): Int
        @JvmStatic external fun nativeDestroy(handle: Long)
    }
}
