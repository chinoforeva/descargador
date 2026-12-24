package com.mams.descargador

import android.app.Application
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Estado compartido entre la pantalla y el servicio de descarga. */
object Engine {
    val ready = MutableStateFlow(false)
    val busy = MutableStateFlow(false)
    val progress = MutableStateFlow(0f)          // 0..100, -1 = indeterminado
    val status = MutableStateFlow("Preparando el motor…")
    val current = MutableStateFlow("")                // título de lo que se está bajando
    val log = MutableStateFlow("")

    fun log(line: String) {
        Log.i("Descargador", line)
        log.value = (log.value + line + "\n").takeLast(8000)
    }
}

object Modes {
    const val MAX = "max"
    const val COMPAT = "compat"
    const val AUDIO = "audio"
}

class App : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        History.load(this)
        scope.launch {
            try {
                YoutubeDL.getInstance().init(this@App)
                FFmpeg.getInstance().init(this@App)
                Engine.ready.value = true
                Engine.status.value = "Listo. Pega un enlace o compártelo desde otra app."
            } catch (e: Exception) {
                Engine.status.value = "No se pudo iniciar el motor"
                Engine.log("Error al iniciar: ${e.message}")
                return@launch
            }
            // Las webs cambian a menudo: actualizamos yt-dlp en cada arranque
            try {
                val r = YoutubeDL.getInstance().updateYoutubeDL(this@App)
                Engine.log(if (r?.name == "DONE") "Motor actualizado" else "Motor al día")
            } catch (e: Exception) {
                Engine.log("No se pudo actualizar el motor (se usa el instalado)")
            }
            Engine.log("Versión de yt-dlp: ${YoutubeDL.getInstance().version(this@App) ?: "?"}")
        }
    }
}
