package com.mams.descargador

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

class MainActivity : AppCompatActivity() {

    private lateinit var urls: TextInputEditText
    private lateinit var modes: ChipGroup
    private lateinit var modeHint: TextView
    private lateinit var btnDownload: MaterialButton
    private lateinit var progressCard: MaterialCardView
    private lateinit var currentTitle: TextView
    private lateinit var bar: LinearProgressIndicator
    private lateinit var status: TextView
    private lateinit var idleStatus: TextView
    private lateinit var historyList: LinearLayout
    private lateinit var historyEmpty: TextView
    private lateinit var log: TextView

    private val prefs by lazy { getSharedPreferences("ajustes", MODE_PRIVATE) }
    private val urlRegex = Regex("""https?://[^\s<>"']+""")
    private var pendingShare = false
    private var pendingApk: File? = null
    private var updating = false
    private var analyzing = false

    private val askPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (pendingShare) { pendingShare = false; startDownload() }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        urls = findViewById(R.id.urls)
        modes = findViewById(R.id.modes)
        modeHint = findViewById(R.id.modeHint)
        btnDownload = findViewById(R.id.btnDownload)
        progressCard = findViewById(R.id.progressCard)
        currentTitle = findViewById(R.id.currentTitle)
        bar = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        idleStatus = findViewById(R.id.idleStatus)
        historyList = findViewById(R.id.historyList)
        historyEmpty = findViewById(R.id.historyEmpty)
        log = findViewById(R.id.log)

        modes.check(chipFor(prefs.getString("modo", Modes.MAX) ?: Modes.MAX))
        showModeHint()
        modes.setOnCheckedStateChangeListener { _, _ ->
            prefs.edit().putString("modo", currentMode()).apply()
            showModeHint()
        }

        findViewById<TextInputLayout>(R.id.urlsLayout).setEndIconOnClickListener { pasteFromClipboard() }
        btnDownload.setOnClickListener { startDownload() }
        findViewById<MaterialButton>(R.id.btnCancel).setOnClickListener { DownloadService.cancel(this) }
        findViewById<MaterialButton>(R.id.btnLog).setOnClickListener { b ->
            val show = log.visibility != View.VISIBLE
            log.visibility = if (show) View.VISIBLE else View.GONE
            (b as MaterialButton).setText(if (show) R.string.hide_log else R.string.show_log)
        }
        findViewById<MaterialButton>(R.id.btnUpdate).apply {
            text = "Versión ${Updater.currentName(this@MainActivity)} · Buscar actualizaciones"
            setOnClickListener { checkUpdates(manual = true) }
        }

        observe()
        handleShare(intent)
        if (!pendingShare) askPermissionsIfNeeded()
        if (savedInstanceState == null) checkUpdates(manual = false)
    }

    override fun onResume() {
        super.onResume()
        History.load(this)
        // Al volver de los ajustes de "instalar apps desconocidas", seguimos con la instalación
        pendingApk?.let { apk ->
            if (Updater.canInstall(this)) { pendingApk = null; Updater.install(this, apk) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    // ---------- formato ----------
    private fun chipFor(mode: String) = when (mode) {
        Modes.COMPAT -> R.id.modeCompat
        Modes.AUDIO -> R.id.modeAudio
        else -> R.id.modeMax
    }

    private fun currentMode() = when (modes.checkedChipId) {
        R.id.modeCompat -> Modes.COMPAT
        R.id.modeAudio -> Modes.AUDIO
        else -> Modes.MAX
    }

    private fun showModeHint() {
        modeHint.setText(
            when (currentMode()) {
                Modes.COMPAT -> R.string.hint_compat
                Modes.AUDIO -> R.string.hint_audio
                else -> R.string.hint_max
            }
        )
    }

    private fun formatName(mode: String) = when (mode) {
        Modes.AUDIO -> "MP3"
        Modes.COMPAT -> "MP4 H.264"
        else -> "vídeo"
    }

    // ---------- compartir y pegar ----------
    /** Recibe enlaces desde el menú Compartir y empieza solo. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val found = urlRegex.findAll(text).map { it.value }.toList()
        if (found.isEmpty()) return
        urls.setText(found.joinToString("\n"))
        intent.action = null
        if (missingPermissions().isNotEmpty()) {
            pendingShare = true
            askPermissionsIfNeeded()
        } else {
            startDownload()
        }
    }

    private fun pasteFromClipboard() {
        val cm = getSystemService(ClipboardManager::class.java)
        val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (clip.isNullOrBlank()) {
            idleStatus.text = "El portapapeles está vacío"
            return
        }
        val current = urls.text?.toString().orEmpty().trim()
        urls.setText(if (current.isEmpty()) clip.trim() else current + "\n" + clip.trim())
        urls.setSelection(urls.text?.length ?: 0)
    }

    // ---------- descargar ----------
    private fun startDownload() {
        if (analyzing) return
        val links = urlRegex.findAll(urls.text?.toString().orEmpty())
            .map { it.value.trimEnd(')', '.', ',', ';', ']') }
            .distinct().toList()
        if (links.isEmpty()) {
            idleStatus.text = "No veo ningún enlace. Pega uno que empiece por https://"
            return
        }
        val mode = currentMode()
        analyzing = true
        btnDownload.isEnabled = false
        lifecycleScope.launch {
            try {
                if (!Engine.ready.value) {
                    idleStatus.text = "Preparando el motor, un momento…"
                    Engine.ready.first { it }
                }
                val items = mutableListOf<Item>()
                for (link in links) items += itemsFor(link, mode) ?: continue
                if (items.isEmpty()) return@launch

                // ¿Hay algo que ya esté en el móvil?
                idleStatus.text = "Comprobando lo que ya tienes…"
                val existing = withContext(Dispatchers.IO) {
                    items.filter { History.exists(this@MainActivity, it.id, it.kind) }.map { it.id }.toSet()
                }
                var final: List<Item> = items
                if (existing.isNotEmpty()) {
                    final = if (items.size == 1) {
                        val first = items[0]
                        val again = ask(
                            "Ya lo tienes",
                            "«${first.title}» ya está en tu móvil en ${formatName(first.mode)}. ¿Quieres descargarlo otra vez?",
                            "Descargar otra vez", "Cancelar"
                        )
                        if (again == 0) items else emptyList()
                    } else {
                        when (ask(
                            "Algunos ya los tienes",
                            "${existing.size} de ${items.size} ya están en tu móvil.",
                            "Omitir los que ya tengo", "Cancelar", "Descargar todo"
                        )) {
                            0 -> items.filterNot { it.id in existing }
                            2 -> items
                            else -> emptyList()
                        }
                    }
                }
                if (final.isEmpty()) {
                    idleStatus.text = if (existing.isNotEmpty() && existing.size == items.size)
                        "No hay nada nuevo que descargar" else "Descarga cancelada"
                    return@launch
                }
                idleStatus.text = ""
                DownloadService.start(this@MainActivity, final)
                urls.setText("")
            } finally {
                analyzing = false
                btnDownload.isEnabled = true
            }
        }
    }

    /** Convierte un enlace en los elementos a descargar. null = cancelado o error. */
    private suspend fun itemsFor(link: String, mode: String): List<Item>? {
        var whole = false
        if (Analyzer.hasList(link)) {
            whole = if (Analyzer.hasVideo(link)) {
                when (ask("Este vídeo está en una lista", "¿Quieres solo este vídeo o la lista entera?",
                    "La lista entera", "Cancelar", "Solo este")) {
                    0 -> true
                    2 -> false
                    else -> return null
                }
            } else true
        }

        idleStatus.text = if (whole) "Leyendo la lista…" else "Analizando el enlace…"
        val r = try {
            withContext(Dispatchers.IO) { Analyzer.analyze(link, whole) }
        } catch (e: Exception) {
            val m = (e.message ?: "").lines().lastOrNull { it.contains("ERROR") }?.replace("ERROR: ", "")
            Engine.log("✖ No se pudo leer $link: ${m ?: e.message}")
            idleStatus.text = "No se pudo leer el enlace. Mira los detalles técnicos."
            return null
        }

        if (r.isPlaylist && r.isYoutube) {
            if (r.entries.isEmpty()) {
                idleStatus.text = "La lista está vacía o es privada"
                return null
            }
            // Para listas se propone MP3, que es lo habitual
            val choice = ask(
                "Lista: ${r.title}",
                "Tiene ${r.entries.size} elementos. Se descargarán con portada, artista, álbum y número de pista.",
                "Descargar en MP3", "Cancelar",
                if (mode == Modes.AUDIO) null else "En ${formatName(mode)}"
            )
            val listMode = when (choice) {
                0 -> Modes.AUDIO
                2 -> mode
                else -> return null
            }
            if (listMode == Modes.AUDIO && mode != Modes.AUDIO) modes.check(R.id.modeAudio)
            return r.entries.mapIndexed { i, e ->
                Item(e.url, e.id, e.title, listMode, album = r.title, track = i + 1)
            }
        }
        // Publicaciones con varios vídeos (Instagram, X…): se bajan todos de una vez
        return listOf(Item(r.entries.first().url, r.id, r.title, mode, allowPlaylist = r.isPlaylist))
    }

    /** Diálogo que espera la respuesta: 0 = positivo, 1 = negativo, 2 = neutro, -1 = cerrado. */
    private suspend fun ask(title: String, message: String, positive: String, negative: String, neutral: String? = null): Int =
        suspendCancellableCoroutine { cont ->
            val b = MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(positive) { _, _ -> if (cont.isActive) cont.resume(0) }
                .setNegativeButton(negative) { _, _ -> if (cont.isActive) cont.resume(1) }
                .setOnCancelListener { if (cont.isActive) cont.resume(-1) }
            if (neutral != null) b.setNeutralButton(neutral) { _, _ -> if (cont.isActive) cont.resume(2) }
            val d = b.show()
            cont.invokeOnCancellation { d.dismiss() }
        }

    // ---------- permisos ----------
    private fun missingPermissions(): List<String> {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) needed += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) needed += Manifest.permission.WRITE_EXTERNAL_STORAGE
        return needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
    }

    private fun askPermissionsIfNeeded() {
        val missing = missingPermissions()
        if (missing.isNotEmpty()) askPermissions.launch(missing.toTypedArray())
    }

    // ---------- pantalla ----------
    private fun observe() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { Engine.status.collect { s -> status.text = s; if (!Engine.busy.value && !analyzing) idleStatus.text = s } }
                launch { Engine.current.collect { currentTitle.text = it.ifBlank { "Preparando…" } } }
                launch {
                    Engine.progress.collect { p ->
                        if (p < 0f) {
                            if (!bar.isIndeterminate) { bar.visibility = View.INVISIBLE; bar.isIndeterminate = true; bar.visibility = View.VISIBLE }
                        } else {
                            if (bar.isIndeterminate) { bar.visibility = View.INVISIBLE; bar.isIndeterminate = false; bar.visibility = View.VISIBLE }
                            bar.setProgressCompat(p.toInt().coerceIn(0, 100), true)
                        }
                    }
                }
                launch { Engine.log.collect { log.text = it } }
                launch {
                    Engine.busy.collect { busy ->
                        progressCard.visibility = if (busy) View.VISIBLE else View.GONE
                        if (busy) idleStatus.text = ""
                        btnDownload.setText(if (busy) R.string.add_queue else R.string.download)
                    }
                }
                launch { History.items.collect { showHistory(it) } }
            }
        }
    }

    private fun showHistory(list: List<History.Entry>) {
        historyList.removeAllViews()
        historyEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        val inflater = layoutInflater
        list.take(40).forEach { e ->
            val row = inflater.inflate(R.layout.item_history, historyList, false)
            row.findViewById<ImageView>(R.id.icon).setImageResource(if (e.kind == "audio") R.drawable.ic_music else R.drawable.ic_video)
            row.findViewById<TextView>(R.id.title).text = e.title
            val type = if (e.kind == "audio") "MP3" else "MP4"
            val time = DateUtils.getRelativeTimeSpanString(e.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            row.findViewById<TextView>(R.id.subtitle).text = "$type · $time"
            row.setOnClickListener { open(e) }
            row.setOnLongClickListener {
                MaterialAlertDialogBuilder(this)
                    .setTitle(e.title)
                    .setItems(arrayOf("Abrir", "Compartir", "Quitar de Recientes")) { _, which ->
                        when (which) {
                            0 -> open(e)
                            1 -> share(e)
                            2 -> History.remove(this, e)
                        }
                    }
                    .show()
                true
            }
            historyList.addView(row)
        }
    }

    private fun contentUri(e: History.Entry): Uri? {
        val uri = Uri.parse(e.uri)
        if (uri.scheme != "file") return uri
        val f = File(uri.path ?: return null)
        return try { FileProvider.getUriForFile(this, "$packageName.fileprovider", f) } catch (_: Exception) { null }
    }

    private fun open(e: History.Entry) {
        val uri = contentUri(e)
        if (uri == null || !History.uriExists(this, Uri.parse(e.uri))) {
            idleStatus.text = "Ese archivo ya no está en el móvil"
            History.remove(this, e)
            return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, e.mime.ifBlank { "*/*" })
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: ActivityNotFoundException) {
            idleStatus.text = "No hay ninguna app para abrir este archivo"
        }
    }

    private fun share(e: History.Entry) {
        val uri = contentUri(e) ?: return
        startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType(e.mime.ifBlank { "*/*" })
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            "Compartir"
        ))
    }

    // ---------- actualizaciones de la app ----------
    private fun checkUpdates(manual: Boolean) {
        if (updating) return
        updating = true
        lifecycleScope.launch {
            val release = try {
                withContext(Dispatchers.IO) { Updater.check(this@MainActivity) }
            } catch (e: Exception) {
                if (manual) idleStatus.text = "No se pudo comprobar si hay actualizaciones"
                updating = false
                return@launch
            }
            updating = false
            if (release == null) {
                if (manual) idleStatus.text = "Tienes la última versión"
                return@launch
            }
            val notes = release.notes.takeIf { it.isNotBlank() }?.let { "\n\n$it" } ?: ""
            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle("Hay una versión nueva")
                .setMessage("${release.name} está disponible (tienes la ${Updater.currentName(this@MainActivity)}).$notes")
                .setPositiveButton("Actualizar") { _, _ -> downloadUpdate(release) }
                .setNegativeButton("Ahora no", null)
                .show()
        }
    }

    private fun downloadUpdate(release: Updater.Release) {
        val upBar = LinearProgressIndicator(this).apply { max = 100; isIndeterminate = false }
        val box = android.widget.FrameLayout(this).apply {
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(upBar)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Descargando actualización…")
            .setView(box)
            .setCancelable(false)
            .show()
        lifecycleScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    Updater.download(this@MainActivity, release) { p ->
                        runOnUiThread { upBar.setProgressCompat(p, true) }
                    }
                }
                dialog.dismiss()
                if (Updater.canInstall(this@MainActivity)) {
                    Updater.install(this@MainActivity, apk)
                } else {
                    pendingApk = apk
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle("Falta un permiso")
                        .setMessage("Para instalar la actualización, activa «Permitir de esta fuente» y vuelve a la app.")
                        .setPositiveButton("Abrir ajustes") { _, _ -> Updater.askInstallPermission(this@MainActivity) }
                        .setNegativeButton("Cancelar") { _, _ -> pendingApk = null }
                        .show()
                }
            } catch (e: Exception) {
                dialog.dismiss()
                idleStatus.text = "No se pudo descargar la actualización: ${e.message}"
            }
        }
    }
}
