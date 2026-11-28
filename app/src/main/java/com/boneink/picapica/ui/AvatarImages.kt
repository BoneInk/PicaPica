package com.boneink.picapica.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.webkit.MimeTypeMap
import com.boneink.picapica.network.AvatarReadException
import com.boneink.picapica.network.AvatarUpload
import okhttp3.MediaType.Companion.toMediaType
import java.io.FileNotFoundException

internal data class SelectedAvatar(val uri: Uri, val upload: AvatarUpload)

internal fun prepareAvatar(context: Context, uri: Uri): SelectedAvatar {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val byteCount = resolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
        val length = asset.length
        asset.createInputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        length
    } ?: throw FileNotFoundException()
    require(bounds.outWidth > 0 && bounds.outHeight > 0)
    val type = requireNotNull(bounds.outMimeType).toMediaType()
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(type.toString()) ?: type.subtype
    val upload = AvatarUpload("avatar.$extension", type, byteCount) {
        try {
            resolver.openInputStream(uri) ?: throw FileNotFoundException()
        } catch (e: FileNotFoundException) {
            throw AvatarReadException(e)
        } catch (e: SecurityException) {
            throw AvatarReadException(e)
        }
    }
    return SelectedAvatar(uri, upload)
}
