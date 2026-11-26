package tn.onedropmusic.app.separate

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A downloaded or imported song made ready for the native job (NativeSeparator):
 * - Opus (YouTube's audio, in WebM): its packets copied into an Ogg file, which opusfile reads (a
 *   few seconds, nothing re-encoded);
 * - anything else Android can decode (AAC, MP3, FLAC, WAV...): decoded to raw 16-bit PCM.
 */
sealed class AudioInput {
    abstract val file: File
    abstract val durationSeconds: Double

    class Opus(override val file: File, override val durationSeconds: Double) : AudioInput()
    class Pcm(override val file: File, val sampleRate: Int, val channels: Int, override val durationSeconds: Double) : AudioInput()

    companion object {
        /** Makes [source] ready, writing into [workDir]. Throws with a message if it can't be read. */
        fun prepare(source: File, workDir: File): AudioInput {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(source.absolutePath)
                val track = (0 until extractor.trackCount).firstOrNull {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                } ?: error("no audio in ${source.name}")
                extractor.selectTrack(track)
                val format = extractor.getTrackFormat(track)
                val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1e6 else 0.0
                return if (format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_OPUS) {
                    Opus(remuxToOgg(extractor, format, File(workDir, "input.opus")), duration)
                } else {
                    decodeToPcm(extractor, format, File(workDir, "input.pcm"), duration)
                }
            } finally {
                extractor.release()
            }
        }

        private fun remuxToOgg(extractor: MediaExtractor, format: MediaFormat, out: File): File {
            val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
            try {
                val track = muxer.addTrack(format)
                muxer.start()
                val buffer = ByteBuffer.allocateDirect(1 shl 16)
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    info.set(0, size, extractor.sampleTime, 0)
                    muxer.writeSampleData(track, buffer, info)
                    extractor.advance()
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
            return out
        }

        private fun decodeToPcm(extractor: MediaExtractor, format: MediaFormat, out: File, duration: Double): Pcm {
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                BufferedOutputStream(FileOutputStream(out), 1 shl 20).use { stream ->
                    val info = MediaCodec.BufferInfo()
                    val bytes = ByteArray(1 shl 16)
                    var inputDone = false
                    while (true) {
                        // Feed every free input buffer without waiting; wait (briefly) only for output.
                        while (!inputDone) {
                            val i = codec.dequeueInputBuffer(0)
                            if (i < 0) break
                            val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                        val o = codec.dequeueOutputBuffer(info, 2_000)
                        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            rate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            val encoding = codec.outputFormat.let {
                                if (it.containsKey(MediaFormat.KEY_PCM_ENCODING)) it.getInteger(MediaFormat.KEY_PCM_ENCODING) else 2
                            }
                            require(encoding == 2) { "unsupported decoder output (PCM encoding $encoding)" }  // 2: 16-bit
                        }
                        if (o >= 0) {
                            val buffer = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                            buffer.position(info.offset)
                            var left = info.size
                            while (left > 0) {
                                val n = minOf(left, bytes.size)
                                buffer.get(bytes, 0, n)
                                stream.write(bytes, 0, n)
                                left -= n
                            }
                            codec.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        }
                    }
                }
            } finally {
                codec.release()
            }
            require(channels in 1..2) { "$channels channels: only mono and stereo are supported" }
            val seconds = if (duration > 0) duration else out.length() / 2.0 / channels / rate
            return Pcm(out, rate, channels, seconds)
        }
    }
}
