package com.mams.descargador

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject

/** Mira qué hay detrás de un enlace antes de descargar: un vídeo suelto o una lista. */
object Analyzer {

    data class Entry(val url: String, val id: String, val title: String)

    data class Result(
        val isPlaylist: Boolean,
        val isYoutube: Boolean,
        val id: String,
        val title: String,
        val entries: List<Entry>,
    )

    private val listParam = Regex("[?&]list=")
    private val videoParam = Regex("[?&]v=|youtu\\.be/|/shorts/")

    fun isYoutube(url: String) = url.contains("youtube.com") || url.contains("youtu.be")

    /** Enlace con lista de YouTube (…&list=…). */
    fun hasList(url: String) = isYoutube(url) && listParam.containsMatchIn(url)

    /** Además de la lista, apunta a un vídeo concreto. */
    fun hasVideo(url: String) = videoParam.containsMatchIn(url)

    /** Bloquea: llamar fuera del hilo principal. */
    fun analyze(url: String, wholePlaylist: Boolean): Result {
        val req = YoutubeDLRequest(url).apply {
            addOption("--flat-playlist")
            addOption("-J")
            addOption("--no-warnings")
            if (!wholePlaylist) addOption("--no-playlist")
        }
        val out = YoutubeDL.getInstance().execute(req).out
        val start = out.indexOf('{')
        if (start < 0) throw IllegalStateException("No se pudo leer el enlace")
        val json = JSONObject(out.substring(start))
        val youtube = json.optString("extractor_key").startsWith("Youtube") || isYoutube(url)

        if (json.optString("_type") == "playlist") {
            val arr = json.optJSONArray("entries") ?: JSONArray()
            val entries = (0 until arr.length()).mapNotNull { i ->
                val e = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = e.optString("id")
                val title = e.optString("title", id)
                if (id.isBlank() || title == "[Private video]" || title == "[Deleted video]") return@mapNotNull null
                val u = e.optString("url").takeIf { it.startsWith("http") }
                    ?: if (youtube) "https://www.youtube.com/watch?v=$id" else url
                Entry(u, id, title)
            }
            return Result(true, youtube, json.optString("id", url), json.optString("title", "Lista"), entries)
        }

        val id = json.optString("id", url)
        val title = json.optString("title", url)
        val page = json.optString("webpage_url").takeIf { it.startsWith("http") } ?: url
        return Result(false, youtube, id, title, listOf(Entry(page, id, title)))
    }
}
