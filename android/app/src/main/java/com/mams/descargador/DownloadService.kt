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
        private const val EXTRA_URLS = "urls"
        private const val EXTRA_MODE = "mode"
        private const val ACTION_CANCEL = "cancel"
        private const val CHANNEL = "descargas"
        private const val NOTIF_ID = 1
        private const val DONE_ID = 2
        private const val PROCESS_ID = "descarga"

        fun start(ctx: Context, urls: List<String>, mode: String) {
            val i = Intent(ctx, DownloadService::class.java)
                .putStringArrayListExtra(EXTRA_URLS, ArrayList(urls))
                .putExtra(EXTRA_MODE, mode)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun cancel(ctx: Context) {
            ctx.startService(Intent(ctx, DownloadService::class.java).setAction(ACTION_CANCEL))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = ArrayDeque<Pair<String, String>>()
    private var job: Job? = null
    @Volatile private var cancelled = false
    private var total = 0
    private var doneCount = 0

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
        ServiceCompat.startForeground(this, NOTIF_ID, notification("Preparando…", -1f), type)

        val urls = intent?.getStringArrayListExtra(EXTRA_URLS).orEmpty()
        val mode = intent?.getStringExtra(EXTRA_MODE) ?: Modes.MAX
        synchronized(queue) {
            urls.forEach { queue.addLast(it to mode) }
            total += urls.size
        }
        if (job?.isActive != true) {
            cancelled = false
            job = scope.launch { runQueue() }
        } else if (urls.isNotEmpty()) {
            Engine.log("Añadido a la cola: ${urls.size} enlace(s)")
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
            doneCount++
            if (downloadOne(next.first, next.second)) ok++
        }
        val msg = if (cancelled) "Cancelado" else "Terminado: $ok de $total descargados"
        Engine.status.value = msg
        Engine.progress.value = if (ok > 0) 100f else 0f
        Engine.busy.value = false
        synchronized(queue) { total = 0; doneCount = 0 }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (!cancelled && ok > 0) notifyDone(msg)
        stopSelf()
    }

    private fun downloadOne(url: String, mode: String): Boolean {
        val prefix = if (total > 1) "[$doneCount/$total] " else ""
        val tmp = File(cacheDir, "dl/${System.currentTimeMillis()}").apply { mkdirs() }
        Engine.status.value = prefix + "Analizando enlace…"
        Engine.progress.value = -1f
        update(prefix + "Analizando enlace…", -1f)
        Engine.log("→ $url")

        val req = YoutubeDLRequest(url).apply {
            addOption("-o", tmp.absolutePath + "/%(title).120B [%(id)s].%(ext)s")
            addOption("--no-playlist")
            addOption("--no-mtime")
            addOption("--windows-filenames")
            addOption("--concurrent-fragments", "4")
            addOption("--retries", "10")
            when (mode) {
                Modes.AUDIO -> {
                    addOption("-f", "ba/b")
                    addOption("-x")
                    addOption("--audio-format", "mp3")
                    addOption("--audio-quality", "0")
                }
                Modes.COMPAT -> {
                    addOption("-f", "bv*+ba/b")
                    addOption("-S", "vcodec:h264,res,fps,acodec:aac")
                    addOption("--merge-output-format", "mp4")
                    addOption("--remux-video", "mp4")
                }
                else -> { // máxima calidad
                    addOption("-f", "bv*+ba/b")
                    // Todo lo que no sea MP4 (webm, mkv, mov…) se pasa a MP4 sin perder calidad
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
                    prefix + "%.1f %%".format(progress) + if (eta > 0) "  ·  quedan $eta s" else ""
                } else prefix + "Procesando…"
                Engine.progress.value = progress
                Engine.status.value = txt
                update(txt, progress)
            }
        }

        return try {
            YoutubeDL.getInstance().execute(req, PROCESS_ID, callback)
            val files = tmp.listFiles().orEmpty()
                .filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && it.length() > 0 }
            if (files.isEmpty()) throw IllegalStateException("No se generó ningún archivo")
            if (mode != Modes.AUDIO) files.filter { Storage.mimeOf(it).startsWith("video/") && it.extension.lowercase() != "mp4" }
                .forEach { Engine.log("Aviso: no se pudo pasar a MP4 ${it.name}") }
            Engine.status.value = prefix + "Guardando…"
            files.forEach { Engine.log("✔ Guardado en ${Storage.publish(this, it)}") }
            true
        } catch (e: Exception) {
            if (!cancelled) {
                val m = (e.message ?: e.toString()).lines().lastOrNull { it.contains("ERROR") } ?: (e.message ?: e.toString())
                Engine.log("✖ Error: ${m.replace("ERROR: ", "").take(400)}")
                if (m.contains("login", true) || m.contains("cookies", true)) {
                    Engine.log("   Ese contenido pide iniciar sesión (cuenta privada o restringida).")
                }
            }
            false
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun notification(text: String, progress: Float): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Descargando")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Cancelar", cancel)
            .setProgress(100, progress.coerceIn(0f, 100f).toInt(), progress < 0f)
            .build()
    }

    @SuppressLint("MissingPermission")
    private fun update(text: String, progress: Float) {
        try {
            NotificationManagerCompat.from(this).notify(NOTIF_ID, notification(text, progress))
        } catch (_: SecurityException) { /* sin permiso de notificaciones */ }
    }

    @SuppressLint("MissingPermission")
    private fun notifyDone(text: String) {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Descarga terminada")
            .setContentText("$text · en la galería, carpeta Descargador")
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
