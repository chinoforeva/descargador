package com.mams.descargador

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException

/** Copia el archivo descargado a la galería (Movies/Descargador) o a Music/Descargador. */
object Storage {
    private const val FOLDER = "Descargador"

    fun mimeOf(f: File): String {
        val ext = f.extension.lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: when (ext) {
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "opus" -> "audio/ogg"
            else -> "application/octet-stream"
        }
    }

    /** Devuelve la ruta visible y el Uri del archivo ya guardado. */
    fun publish(ctx: Context, f: File): Pair<String, Uri> {
        val mime = mimeOf(f)
        val video = mime.startsWith("video/")
        val audio = mime.startsWith("audio/")
        val dirType = when {
            video -> Environment.DIRECTORY_MOVIES
            audio -> Environment.DIRECTORY_MUSIC
            else -> Environment.DIRECTORY_DOWNLOADS
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
            val collection: Uri = when {
                video -> MediaStore.Video.Media.getContentUri(volume)
                audio -> MediaStore.Audio.Media.getContentUri(volume)
                else -> MediaStore.Downloads.getContentUri(volume)
            }
            return try {
                insert(ctx, collection, f, mime, "$dirType/$FOLDER")
            } catch (e: Exception) {
                // Si la galería no acepta el formato, va a Descargas
                insert(ctx, MediaStore.Downloads.getContentUri(volume), f, mime,
                    "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
            }
        }

        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(dirType), FOLDER).apply { mkdirs() }
        val dest = File(dir, f.name)
        f.copyTo(dest, overwrite = true)
        MediaScannerConnection.scanFile(ctx, arrayOf(dest.absolutePath), arrayOf(mime), null)
        return dest.absolutePath to Uri.fromFile(dest)
    }

    private fun insert(ctx: Context, collection: Uri, f: File, mime: String, relPath: String): Pair<String, Uri> {
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("No se pudo crear el archivo")
        try {
            resolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } }
                ?: throw IOException("No se pudo escribir el archivo")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return "$relPath/${f.name}" to uri
    }
}
