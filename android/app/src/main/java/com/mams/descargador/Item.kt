package com.mams.descargador

import org.json.JSONArray
import org.json.JSONObject

/** Un elemento a descargar (un vídeo o una canción de una lista). */
data class Item(
    val url: String,
    val id: String,
    val title: String,
    val mode: String,
    val album: String? = null,      // nombre de la lista, si viene de una
    val track: Int? = null,         // posición en la lista
    val allowPlaylist: Boolean = false,
) {
    val kind: String get() = if (mode == Modes.AUDIO) "audio" else "video"

    fun toJson(): JSONObject = JSONObject().apply {
        put("url", url); put("id", id); put("title", title); put("mode", mode)
        album?.let { put("album", it) }
        track?.let { put("track", it) }
        put("allowPlaylist", allowPlaylist)
    }

    companion object {
        fun fromJson(o: JSONObject) = Item(
            url = o.getString("url"),
            id = o.getString("id"),
            title = o.optString("title", o.getString("url")),
            mode = o.optString("mode", Modes.MAX),
            album = o.optString("album").ifBlank { null },
            track = if (o.has("track")) o.getInt("track") else null,
            allowPlaylist = o.optBoolean("allowPlaylist", false),
        )

        fun listToJson(items: List<Item>): String = JSONArray().apply { items.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(s: String): List<Item> {
            val a = JSONArray(s)
            return (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
        }
    }
}
