package com.mams.descargador

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Descarga en segundo plano con notificación, aunque salgas de la app. */
class DownloadService : Service() {

    companion object {
        private const val EXTRA_ITEMS = "items"
        private const val ACTION_CANCEL = "cancel"
        private const val CHANNEL = "descargas"
        private const val NOTIF_ID = 1
        private const val DONE_ID = 2
        private const val PROCESS_ID = "descarga"

        private val MEDIA_EXT = setOf("mp4", "mkv", "webm", "mov", "m4v", "mp3", "m4a", "opus", "ogg", "aac", "flac", "wav")

        fun start(ctx: Context, items: List<Item>) {
            val i = Intent(ctx, DownloadService::class.java).putExtra(EXTRA_ITEMS, Item.listToJson(items))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun cancel(ctx: Context) {
            ctx.startService(Intent(ctx, DownloadService::class.java).setAction(ACTION_CANCEL))
        }

        /** Quita de un texto lo que rompería las plantillas de yt-dlp. */
        private fun clean(s: String) = s.replace(Regex("[%()|:\\\\]"), " ").replace(Regex("\\s+"), " ").trim()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = ArrayDeque<Item>()
    private var job: Job? = null
    @Volatile private var cancelled = false
    private var total = 0
    private var position = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL, "Descargas", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancelled = true
            synchronized(queue) { queue.clear() }
            YoutubeDL.getInstance().destroyProcessById(PROCESS_ID)
            Engine.log("Descarga cancelada")
            return START_NOT_STICKY
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIF_ID, notification("Preparando…", "", -1f), type)

        val items = intent?.getStringExtra(EXTRA_ITEMS)?.let { runCatching { Item.listFromJson(it) }.getOrNull() }.orEmpty()
        synchronized(queue) {
            queue.addAll(items)
            total += items.size
        }
        if (job?.isActive != true) {
            cancelled = false
            job = scope.launch { runQueue() }
        } else if (items.isNotEmpty()) {
            Engine.log("Añadido a la cola: ${items.size}")
        }
        return START_NOT_STICKY
    }

    private suspend fun runQueue() {
        Engine.busy.value = true
        if (!Engine.ready.value) {
            Engine.status.value = "Esperando al motor…"
            withTimeoutOrNull(120_000) { Engine.ready.first { it } }
        }
        var ok = 0
        while (!cancelled) {
            val next = synchronized(queue) { queue.removeFirstOrNull() } ?: break
            position++
            if (downloadOne(next)) ok++
        }
        val failed = position - ok
        val msg = when {
            cancelled -> "Cancelado"
            failed == 0 -> if (ok == 1) "Descarga terminada" else "Terminado: $ok descargados"
            else -> "Terminado: $ok de $position descargados ($failed con error, mira los detalles)"
        }
        Engine.status.value = msg
        Engine.current.value = ""
        Engine.progress.value = if (ok > 0) 100f else 0f
        Engine.busy.value = false
        synchronized(queue) { total = 0; position = 0 }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (!cancelled && ok > 0) notifyDone(msg)
        stopSelf()
    }

    private fun downloadOne(item: Item): Boolean {
        val prefix = if (total > 1) "$position de $total · " else ""
        val tmp = File(cacheDir, "dl/${System.currentTimeMillis()}").apply { mkdirs() }
        val audio = item.mode == Modes.AUDIO
        Engine.current.value = item.title
        Engine.status.value = prefix + "Preparando…"
        Engine.progress.value = -1f
        update(item.title, prefix + "Preparando…", -1f)
        Engine.log("→ ${item.title}")

        val req = YoutubeDLRequest(item.url).apply {
            addOption("-o", tmp.absolutePath + "/%(title).150B.%(ext)s")
            addOption(if (item.allowPlaylist) "--yes-playlist" else "--no-playlist")
            addOption("--no-mtime")
            addOption("--windows-filenames")
            addOption("--concurrent-fragments", "4")
            addOption("--retries", "10")

            // Metadatos completos y portada en la máxima calidad, dentro del archivo
            addOption("--embed-metadata")
            addOption("--embed-thumbnail")
            addOption("--convert-thumbnails", "jpg")
            // yt-dlp aplica estas reglas en orden: primero quita " - Topic" y luego copia el artista
            addCommands(listOf(
                "--replace-in-metadata", "uploader", " - Topic$", "",
                "--parse-metadata", "%(artist,creator,uploader)s:%(meta_artist)s",
            ))
            item.album?.let { addOption("--parse-metadata", "%(album|${clean(it)})s:%(meta_album)s") }
            item.track?.let { addOption("--parse-metadata", "%(playlist_index|$it)s:%(meta_track)s") }

            // TikTok da a la vez el vídeo con marca de agua y el limpio: nos quedamos con el limpio
            val tiktok = item.url.contains("tiktok.com", ignoreCase = true)
            val videoFormat = if (tiktok)
                "bv*[format_note!*=watermark]+ba/b[format_note!*=watermark]/bv*+ba/b" else "bv*+ba/b"

            when (item.mode) {
                Modes.AUDIO -> {
                    addOption("-f", "ba/b")
                    addOption("-x")
                    addOption("--audio-format", "mp3")
                    addOption("--audio-quality", "0")
                    // portada cuadrada, como la de un disco, sin perder calidad
                    addOption(
                        "--ppa",
                        "ThumbnailsConvertor+FFmpeg_o:-c:v mjpeg -qmin 1 -qscale:v 1 " +
                            "-vf crop=\"'if(gt(ih,iw),iw,ih)':'if(gt(iw,ih),ih,iw)'\""
                    )
                }
                Modes.COMPAT -> {
                    addOption("-f", videoFormat)
                    addOption("-S", "vcodec:h264,res,fps,acodec:aac")
                    addOption("--merge-output-format", "mp4")
                    addOption("--remux-video", "mp4")
                }
                else -> { // máxima calidad, siempre en MP4
                    addOption("-f", videoFormat)
                    addOption("--merge-output-format", "mp4")
                    addOption("--remux-video", "mp4")
                }
            }
        }

        var lastUpdate = 0L
        val callback: (Float, Long, String) -> Unit = { progress, eta, _ ->
            val now = System.currentTimeMillis()
            if (now - lastUpdate > 400) {
                lastUpdate = now
                val txt = if (progress >= 0f) {
                    prefix + "%.0f %%".format(progress) + if (eta > 0) " · quedan ${formatEta(eta)}" else ""
                } else prefix + "Procesando…"
                Engine.progress.value = progress
                Engine.status.value = txt
                update(item.title, txt, progress)
            }
        }

        var error: Exception? = null
        try {
            YoutubeDL.getInstance().execute(req, PROCESS_ID, callback)
        } catch (e: Exception) {
            error = e
        }

        return try {
            if (cancelled) return false
            // Aunque falle algo menor al final (p. ej. la portada), si el archivo está completo lo guardamos
            val files = tmp.listFiles().orEmpty().filter {
                it.isFile && it.length() > 0 && it.extension.lowercase() in MEDIA_EXT
            }
            if (files.isEmpty()) throw error ?: IllegalStateException("No se generó ningún archivo")
            if (error != null) Engine.log("Aviso: ${shortError(error)}")
            Engine.status.value = prefix + "Guardando…"
            files.forEachIndexed { i, f ->
                if (!audio && f.extension.lowercase() != "mp4" && Storage.mimeOf(f).startsWith("video/")) {
                    Engine.log("Aviso: no se pudo pasar a MP4 ${f.name}")
                }
                val (path, uri) = Storage.publish(this, f)
                Engine.log("✔ $path")
                History.add(
                    this,
                    History.Entry(
                        id = if (i == 0) item.id else "${item.id}#$i",
                        kind = item.kind,
                        title = if (files.size == 1) item.title else f.nameWithoutExtension,
                        uri = uri.toString(),
                        mime = Storage.mimeOf(f),
                        time = System.currentTimeMillis(),
                    )
                )
            }
            true
        } catch (e: Exception) {
            if (!cancelled) {
                val m = shortError(e)
                Engine.log("✖ ${item.title}: $m")
                if (m.contains("login", true) || m.contains("cookies", true) || m.contains("audience", true)) {
                    Engine.log("   Ese contenido pide iniciar sesión (cuenta privada o restringida).")
                }
            }
            false
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun shortError(e: Exception): String {
        val all = e.message ?: e.toString()
        val line = all.lines().lastOrNull { it.contains("ERROR") } ?: all.lines().firstOrNull { it.isNotBlank() } ?: all
        return line.replace("ERROR: ", "").take(300)
    }

    private fun formatEta(s: Long) = if (s >= 60) "${s / 60} min ${s % 60} s" else "$s s"

    private fun notification(title: String, text: String, progress: Float): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title.ifBlank { "Descargando" })
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Cancelar", cancel)
            .setProgress(100, progress.coerceIn(0f, 100f).toInt(), progress < 0f)
            .build()
    }

    @SuppressLint("MissingPermission")
    private fun update(title: String, text: String, progress: Float) {
        try {
            NotificationManagerCompat.from(this).notify(NOTIF_ID, notification(title, text, progress))
        } catch (_: SecurityException) { /* sin permiso de notificaciones */ }
    }

    @SuppressLint("MissingPermission")
    private fun notifyDone(text: String) {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(text)
            .setContentText("Toca para verlo en Recientes")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(this).notify(DONE_ID, n)
        } catch (_: SecurityException) { }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
