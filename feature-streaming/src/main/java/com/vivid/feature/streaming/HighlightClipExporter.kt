package com.vivid.feature.streaming

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.nio.ByteBuffer

/** Copies one clip window from a recorded MP4 into [destination]. */
internal interface ClipExporter {
    fun export(source: File, range: LongRange, destination: File): Boolean
}

/** Reads the recording length in milliseconds, or null when the file is unreadable. */
internal fun interface RecordingDurationReader {
    fun durationMs(recording: File): Long?
}

/** Stores a finished clip and returns a human-readable location, or null on failure. */
internal interface ClipPublisher {
    fun publish(clip: File, displayName: String): String?
}

/**
 * Remuxes a range without re-encoding: MediaExtractor reads the recorded
 * tracks and MediaMuxer writes a fresh MP4. The clip starts at the sync frame
 * at or before [LongRange.first] and ends at the last sample inside the range,
 * so timestamps stay consistent and no transcoding cost is paid on mobile.
 */
internal class MediaMuxerClipExporter : ClipExporter {
    override fun export(source: File, range: LongRange, destination: File): Boolean {
        if (!source.isFile || source.length() <= 0L || range.last <= range.first) return false
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var success = false
        try {
            extractor.setDataSource(source.absolutePath)
            val selected = mutableListOf<Pair<Int, MediaFormat>>()
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    extractor.selectTrack(index)
                    selected += index to format
                } else {
                    extractor.unselectTrack(index)
                }
            }
            if (selected.none { it.second.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") }) {
                return false
            }
            destination.parentFile?.mkdirs()
            muxer = MediaMuxer(destination.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val rotation = runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(source.absolutePath)
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
                } finally {
                    retriever.release()
                }
            }.getOrNull()
            if (rotation != null) muxer.setOrientationHint(rotation)
            val trackMap = selected.associate { (original, format) -> original to muxer.addTrack(format) }

            val startUs = range.first * 1_000L
            val endUs = range.last * 1_000L
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            muxer.start()
            val buffer = ByteBuffer.allocate(BUFFER_SIZE)
            val info = MediaCodec.BufferInfo()
            var baseUs = -1L
            var wrote = false
            while (true) {
                val trackIndex = extractor.sampleTrackIndex
                if (trackIndex < 0) break
                val sampleTimeUs = extractor.sampleTime
                if (sampleTimeUs >= endUs) break
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val muxerTrack = trackMap[trackIndex]
                if (muxerTrack != null) {
                    if (baseUs < 0L) baseUs = sampleTimeUs
                    val presentationUs = (sampleTimeUs - baseUs).coerceAtLeast(0L)
                    info.set(0, size, presentationUs, extractor.sampleFlags)
                    buffer.position(0)
                    buffer.limit(size)
                    muxer.writeSampleData(muxerTrack, buffer, info)
                    wrote = true
                }
                if (!extractor.advance()) break
            }
            if (wrote) {
                muxer.stop()
                success = true
            }
        } catch (_: Exception) {
            success = false
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
            if (!success) runCatching { destination.delete() }
        }
        return success
    }

    private companion object {
        const val BUFFER_SIZE = 256 * 1024
    }
}

internal class MediaMetadataDurationReader : RecordingDurationReader {
    override fun durationMs(recording: File): Long? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(recording.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } finally {
            retriever.release()
        }
    }.getOrNull()?.takeIf { it > 0L }
}

/**
 * Publishes finished clips into the device gallery on Android 10+ (no storage
 * permission needed) and into the app's external Movies folder on older
 * versions (also permission-free).
 */
internal class GalleryClipPublisher(private val context: Context) : ClipPublisher {
    override fun publish(clip: File, displayName: String): String? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishToGallery(clip, displayName)
        } else {
            publishToAppMovies(clip, displayName)
        }
    }.getOrNull()

    private fun publishToGallery(clip: File, displayName: String): String? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Vivid")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null
        try {
            val output = resolver.openOutputStream(uri) ?: error("Could not open clip output stream")
            output.use { out -> clip.inputStream().use { input -> input.copyTo(out) } }
            val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            return "${Environment.DIRECTORY_MOVIES}/Vivid/$displayName"
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }

    private fun publishToAppMovies(clip: File, displayName: String): String? {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
        val directory = File(base, "Vivid").apply { mkdirs() }
        val target = File(directory, displayName)
        clip.inputStream().use { input -> target.outputStream().use { output -> input.copyTo(output) } }
        return target.absolutePath
    }
}

/**
 * Exports one clip per merged highlight window. All failures stay local: a
 * corrupt recording yields a failed count instead of an exception.
 */
class HighlightClipService internal constructor(
    private val exporter: ClipExporter,
    private val publisher: ClipPublisher,
    private val durationReader: RecordingDurationReader,
    private val highlights: HighlightStore,
    private val tempDir: File,
) {
    data class Result(val exported: List<String> = emptyList(), val failed: Int = 0) {
        val total: Int get() = exported.size + failed
    }

    fun export(recording: File): Result {
        if (!recording.isFile) return Result(failed = 1)
        val marks = highlights.load(recording)
        if (marks.isEmpty()) return Result()
        val durationMs = durationReader.durationMs(recording) ?: return Result(failed = marks.size)
        val ranges = RecordingHighlights.clipRanges(marks, durationMs)
        if (ranges.isEmpty()) return Result(failed = marks.size)
        tempDir.mkdirs()
        val exported = mutableListOf<String>()
        var failed = 0
        ranges.forEachIndexed { index, range ->
            val temp = File(tempDir, "clip-$index-${System.nanoTime()}.mp4")
            try {
                if (!exporter.export(recording, range, temp)) {
                    failed++
                } else {
                    val displayName = "${recording.nameWithoutExtension}-clip-${index + 1}.mp4"
                    val location = publisher.publish(temp, displayName)
                    if (location != null) exported += location else failed++
                }
            } catch (_: Exception) {
                failed++
            } finally {
                if (temp.exists()) runCatching { temp.delete() }
            }
        }
        return Result(exported = exported, failed = failed)
    }
}
