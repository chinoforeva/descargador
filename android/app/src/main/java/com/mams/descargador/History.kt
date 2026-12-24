package com.mams.descargador

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Lo que ya se ha descargado: alimenta la lista de Recientes y el aviso de duplicados. */
object History {

    data class Entry(
        val id: String,
        val kind: String,     // "audio" o "video"
        val title: String,
        val uri: String,
        val mime: String,
        val time: Long,
    )

    private const val PREFS = "historial"
    private const val KEY = "items"
    private const val MAX = 500

    val items = MutableStateFlow<List<Entry>>(emptyList())

    fun load(ctx: Context) {
        items.value = read(ctx)
    }

    @Synchronized
    fun add(ctx: Context, e: Entry) {
        val list = (listOf(e) + read(ctx).filterNot { it.id == e.id && it.kind == e.kind }).take(MAX)
        write(ctx, list)
        items.value = list
    }

    @Synchronized
    fun remove(ctx: Context, e: Entry) {
        val list = read(ctx).filterNot { it.id == e.id && it.kind == e.kind }
        write(ctx, list)
        items.value = list
    }

    /** ¿Está ya en el móvil en ese formato? Comprueba que el archivo siga existiendo. */
    fun exists(ctx: Context, id: String, kind: String): Boolean {
        read(ctx).firstOrNull { it.id == id && it.kind == kind }?.let {
            if (uriExists(ctx, Uri.parse(it.uri))) return true
        }
        return legacyExists(ctx, id, kind)
    }

    fun uriExists(ctx: Context, uri: Uri): Boolean = try {
        if (uri.scheme == "file") File(uri.path ?: "").exists()
        else ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)
            ?.use { it.count > 0 } ?: false
    } catch (e: Exception) {
        false
    }

    /** Archivos de versiones anteriores de la app: llevaban el id entre corchetes en el nombre. */
    private fun legacyExists(ctx: Context, id: String, kind: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || id.length < 6) return false
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val col = if (kind == "audio") MediaStore.Audio.Media.getContentUri(volume)
                  else MediaStore.Video.Media.getContentUri(volume)
        return try {
            ctx.contentResolver.query(
                col, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?", arrayOf("%[$id]%"), null
            )?.use { it.count > 0 } ?: false
        } catch (e: Exception) {
            false
        }
    }

    private fun read(ctx: Context): List<Entry> = try {
        val a = JSONArray(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]"))
        (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Entry(o.getString("id"), o.getString("kind"), o.optString("title"), o.getString("uri"),
                o.optString("mime"), o.optLong("time"))
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun write(ctx: Context, list: List<Entry>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().apply {
                put("id", it.id); put("kind", it.kind); put("title", it.title)
                put("uri", it.uri); put("mime", it.mime); put("time", it.time)
            })
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, a.toString()).apply()
    }
}
