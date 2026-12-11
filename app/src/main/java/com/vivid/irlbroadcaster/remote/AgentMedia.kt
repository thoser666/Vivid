package com.vivid.irlbroadcaster.remote

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import com.vivid.core.remote.AgentFailure
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class AgentMedia @Inject constructor(@ApplicationContext context: Context) {
    private val root = File(context.filesDir, "agent-media")
    private val pending = mutableMapOf<String, Upload>()

    private data class Upload(val expected: Long, val extension: String, val file: File)

    suspend fun begin(length: Long, format: String): String = uploadIo {
        val extension = when (format) {
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/webp" -> "webp"
            "video/mp4" -> "mp4"
            else -> throw AgentFailure("UNSUPPORTED_MEDIA_FORMAT", -32602)
        }
        require(length in 12L..(if (extension == "mp4") MAX_VIDEO else MAX_IMAGE))
        root.mkdirs()
        val cutoff = System.currentTimeMillis() - UPLOAD_LIFETIME
        root.listFiles().orEmpty().filter { it.extension == "part" && it.lastModified() < cutoff }.forEach {
            pending.remove(it.nameWithoutExtension)
            it.delete()
        }
        val stored = root.listFiles().orEmpty().filter { it.extension != "part" }.sumOf { it.length() }
        if (pending.size >= 4 || stored + pending.values.sumOf { it.expected } + length > MAX_STORE) {
            throw AgentFailure("MEDIA_QUOTA")
        }
        val id = UUID.randomUUID().toString()
        val file = File(root, id + ".part")
        check(file.createNewFile())
        pending[id] = Upload(length, extension, file)
        id
    }

    suspend fun append(id: String, offset: Long, encoded: String): Long = uploadIo {
        val upload = pending[id] ?: notFound()
        require(encoded.length in 1..(200 * 1024))
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        require(bytes.isNotEmpty() && offset >= 0 && offset <= upload.expected - bytes.size)
        if (upload.file.length() != offset) throw AgentFailure("UPLOAD_OFFSET_MISMATCH")
        upload.file.appendBytes(bytes)
        offset + bytes.size
    }

    suspend fun commit(id: String): Unit = uploadIo {
        val upload = pending[id] ?: notFound()
        require(upload.file.length() == upload.expected)
        val signature = DataInputStream(upload.file.inputStream()).use { input ->
            ByteArray(12).also(input::readFully)
        }
        val valid = when (upload.extension) {
            "png" -> signature.copyOfRange(0, 8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
            "jpg" -> signature[0] == (-1).toByte() && signature[1] == (-40).toByte() && signature[2] == (-1).toByte()
            "webp" -> String(signature, 0, 4, Charsets.US_ASCII) == "RIFF" && String(signature, 8, 4, Charsets.US_ASCII) == "WEBP"
            "mp4" -> String(signature, 4, 4, Charsets.US_ASCII) == "ftyp"
            else -> false
        }
        if (!valid || upload.extension != "mp4" && !safeImageDimensions(upload.file)) {
            pending.remove(id)
            upload.file.delete()
            throw AgentFailure("INVALID_MEDIA", -32602)
        }
        check(upload.file.renameTo(File(root, id + "." + upload.extension)))
        pending.remove(id)
    }

    private fun safeImageDimensions(file: File): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        return bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096
    }

    private suspend fun <T> uploadIo(action: () -> T): T =
        withContext(Dispatchers.IO) { synchronized(pending, action) }

    suspend fun resolve(id: String, video: Boolean = false): String = withContext(Dispatchers.IO) {
        require(UUID_PATTERN.matches(id))
        val extensions = if (video) setOf("mp4") else setOf("png", "jpg", "webp")
        val file = extensions.map { File(root, id + "." + it) }.firstOrNull { it.isFile } ?: notFound()
        Uri.fromFile(file).toString()
    }

    fun publicId(locator: String): String? {
        if (locator.isBlank()) return null
        val file = File(Uri.parse(locator).path.orEmpty())
        val id = file.nameWithoutExtension
        return id.takeIf { file.parentFile == root && UUID_PATTERN.matches(id) }
    }

    private companion object {
        val UUID_PATTERN = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
        const val MAX_IMAGE = 8L * 1024 * 1024
        const val MAX_VIDEO = 40L * 1024 * 1024
        const val MAX_STORE = 128L * 1024 * 1024
        const val UPLOAD_LIFETIME = 30L * 60 * 1000
    }
}
