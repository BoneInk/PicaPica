package com.boneink.picapica.network

import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import okio.buffer
import okio.source
import java.io.IOException
import java.io.InputStream

internal class AvatarReadException(cause: Exception) : IOException("头像原图无法读取，请重新选择图片", cause)

class AvatarUpload internal constructor(
    val fileName: String,
    private val mediaType: MediaType,
    private val byteCount: Long,
    private val openStream: () -> InputStream,
) : RequestBody() {
    override fun contentType() = mediaType
    override fun contentLength() = byteCount

    override fun writeTo(sink: BufferedSink) {
        openStream().source().use { sink.writeAll(it) }
    }

    internal fun asPicaJson(): RequestBody = object : RequestBody() {
        private val prefix = """{"avatar":"data:$mediaType;base64,"""
        private val suffix = "\"}"

        override fun contentType() = "application/json; charset=UTF-8".toMediaType()
        override fun contentLength() = if (byteCount < 0) -1L
            else prefix.length + ((byteCount + 2) / 3) * 4 + suffix.length

        override fun writeTo(sink: BufferedSink) {
            sink.writeUtf8(prefix)
            openStream().source().buffer().use { source ->
                // Complete Base64 triples keep padding confined to the last chunk.
                val chunkSize = 24 * 1024L
                while (source.request(chunkSize)) sink.writeUtf8(source.readByteString(chunkSize).base64())
                sink.writeUtf8(source.readByteString().base64())
            }
            sink.writeUtf8(suffix)
        }
    }
}
