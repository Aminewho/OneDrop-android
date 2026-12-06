package tn.onedropmusic.app.video

import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max

/**
 * A video's waveform for the player (the stem player's Waveform): min/max pairs in [-1, 1], one pair
 * per bucket of time, the loudest point at full height. Made once from the sound with Android's
 * decoder, then kept next to the video.
 *
 * Android's AAC decoder runs in another process: each block of sound (23 or 46 ms) handed to it
 * costs about 1.4 ms on the A56, so a whole 81 s took 5 to 7 s, a 17-minute tutorial would take a
 * minute and more. Only the first [UNITS_PER_BUCKET] blocks of each bucket are decoded, at most
 * 800 blocks whatever the length (a short reel's are all decoded); the others are only read. The
 * waveform draws a bar every 3 dp, about 120 across: 400 buckets are plenty.
 */
object Peaks {
    private const val TAG = "OneDropPeaks"
    private const val BUCKETS = 400
    private const val UNITS_PER_BUCKET = 2
    /** The sound files are about 1 MB a minute: read from memory up to an hour's worth. */
    private const val MAX_IN_MEMORY = 64L * 1024 * 1024

    /**
     * The waveform of [video], made now if it wasn't (blocks: call it off the main thread); empty if
     * it can't be. [unitsPerBucket]: other than the default only to measure (MainActivity's debug commands).
     */
    fun of(video: Video, unitsPerBucket: Int = UNITS_PER_BUCKET): FloatArray {
        load(video.peaksFile)?.let { return it }
        val peaks = runCatching { compute(video.audioFile ?: video.videoFile, unitsPerBucket) }.getOrNull() ?: return FloatArray(0)
        runCatching { save(peaks, video.peaksFile) }
        return peaks
    }

    private fun compute(file: File, unitsPerBucket: Int): FloatArray? {
        val extractor = MediaExtractor()
        try {
            // From memory (the extractor seeks for each bucket).
            if (file.length() in 1..MAX_IN_MEMORY) extractor.setDataSource(MemorySource(file.readBytes()))
            else extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else return null
            if (durationUs <= 0) return null
            val lo = FloatArray(BUCKETS)
            val hi = FloatArray(BUCKETS)
            val started = System.nanoTime()
            var units = 0
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val info = MediaCodec.BufferInfo()
                var samples = ShortArray(0)
                var inputDone = false
                var bucket = -1
                var fed = 0
                /** Onto the next block to decode: the bucket's next one, or the next bucket's first. False at the end. */
                fun nextUnit(): Boolean {
                    while (true) {
                        // The end: no block left (not a negative time: Instagram's first block, the
                        // encoder's priming, is before 0).
                        if (extractor.sampleTrackIndex < 0) return false
                        val b = (extractor.sampleTime.coerceAtLeast(0) * BUCKETS / durationUs).toInt()
                        if (b != bucket) {
                            bucket = b
                            fed = 0
                        }
                        if (fed < unitsPerBucket) {
                            fed++
                            return true
                        }
                        // Enough of this bucket: the rest is read past, not decoded. Not sought: in
                        // YouTube's fragmented MP4 a seek lands on a fragment's start, seconds away.
                        extractor.advance()
                    }
                }
                while (true) {
                    // Feed every free input buffer without waiting; wait (briefly) only for output.
                    while (!inputDone) {
                        val i = codec.dequeueInputBuffer(0)
                        if (i < 0) break
                        val n = if (nextUnit()) extractor.readSampleData(codec.getInputBuffer(i)!!, 0) else -1
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                            units++
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, 2_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        rate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (o >= 0) {
                        // In one copy, then summed from the array (a get() per sample took 1.8 s).
                        val count = info.size / 2
                        if (samples.size < count) samples = ShortArray(count)
                        codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN).also { it.position(info.offset) }
                            .asShortBuffer().get(samples, 0, count)
                        accumulate(samples, count / channels, channels, rate, info.presentationTimeUs, durationUs, lo, hi)
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            } finally {
                codec.release()
            }
            Log.i(TAG, "${file.name}: ${durationUs / 1000} ms of sound, $units blocks decoded in ${(System.nanoTime() - started) / 1_000_000} ms")
            if (units == 0) return null  // nothing decoded: no flat waveform kept for good
            val peak = max(lo.maxOf { abs(it) }, hi.maxOf { abs(it) }).takeIf { it > 0f } ?: 1f
            return FloatArray(BUCKETS * 2) { i -> (if (i % 2 == 0) lo[i / 2] else hi[i / 2]) / peak }
        } finally {
            extractor.release()
        }
    }

    private fun accumulate(
        samples: ShortArray, frames: Int, channels: Int, rate: Int, startUs: Long, durationUs: Long,
        lo: FloatArray, hi: FloatArray,
    ) {
        for (f in 0 until frames) {
            val us = startUs + f * 1_000_000L / rate
            val bucket = (us * BUCKETS / durationUs).toInt().coerceIn(0, BUCKETS - 1)
            var sum = 0
            for (c in 0 until channels) sum += samples[f * channels + c]
            val v = sum / (32768f * channels)
            if (v < lo[bucket]) lo[bucket] = v
            if (v > hi[bucket]) hi[bucket] = v
        }
    }

    /** A file's bytes, for [MediaExtractor]. */
    private class MemorySource(private val bytes: ByteArray) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= bytes.size) return -1
            val n = minOf(size.toLong(), bytes.size - position).toInt()
            System.arraycopy(bytes, position.toInt(), buffer, offset, n)
            return n
        }

        override fun getSize(): Long = bytes.size.toLong()

        override fun close() = Unit
    }

    private fun load(file: File): FloatArray? = runCatching {
        if (!file.isFile) return null
        val bytes = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        FloatArray(bytes.remaining()).also { bytes.get(it) }
    }.getOrNull()

    private fun save(peaks: FloatArray, file: File) {
        val bytes = ByteBuffer.allocate(peaks.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asFloatBuffer().put(peaks)
        val part = File(file.path + ".part")
        part.writeBytes(bytes.array())
        part.renameTo(file)
    }
}
