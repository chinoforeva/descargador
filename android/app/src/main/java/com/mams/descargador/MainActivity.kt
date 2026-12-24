package com.mams.descargador

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var urls: TextInputEditText
    private lateinit var modes: MaterialButtonToggleGroup
    private lateinit var btnDownload: MaterialButton
    private lateinit var btnCancel: MaterialButton
    private lateinit var bar: LinearProgressIndicator
    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var logScroll: ScrollView

    private val prefs by lazy { getSharedPreferences("ajustes", MODE_PRIVATE) }
    private val urlRegex = Regex("""https?://[^\s<>"']+""")
    private var pendingShare = false
    private var pendingApk: File? = null
    private var updating = false

    private val askPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (pendingShare) { pendingShare = false; startDownload() }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        urls = findViewById(R.id.urls)
        modes = findViewById(R.id.modes)
        btnDownload = findViewById(R.id.btnDownload)
        btnCancel = findViewById(R.id.btnCancel)
        bar = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        log = findViewById(R.id.log)
        logScroll = findViewById(R.id.logScroll)

        modes.check(
            when (prefs.getString("modo", Modes.MAX)) {
                Modes.COMPAT -> R.id.modeCompat
                Modes.AUDIO -> R.id.modeAudio
                else -> R.id.modeMax
            }
        )
        modes.addOnButtonCheckedListener { _, _, isChecked ->
            if (isChecked) prefs.edit().putString("modo", currentMode()).apply()
        }

        findViewById<MaterialButton>(R.id.btnPaste).setOnClickListener { pasteFromClipboard() }
        findViewById<MaterialButton>(R.id.btnClear).setOnClickListener { urls.setText("") }
        btnDownload.setOnClickListener { startDownload() }
        btnCancel.setOnClickListener { DownloadService.cancel(this) }
        findViewById<MaterialButton>(R.id.btnUpdate).apply {
            text = "Versión ${Updater.currentName(this@MainActivity)} · Buscar actualizaciones"
            setOnClickListener { checkUpdates(manual = true) }
        }
        if (savedInstanceState == null) checkUpdates(manual = false)

        observe()
        handleShare(intent)
        if (!pendingShare) askPermissionsIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        // Al volver de los ajustes de "instalar apps desconocidas", seguimos con la instalación
        pendingApk?.let { apk ->
            if (Updater.canInstall(this)) { pendingApk = null; Updater.install(this, apk) }
        }
    }

    // ---------- actualizaciones de la app ----------
    private fun checkUpdates(manual: Boolean) {
        if (updating) return
        updating = true
        lifecycleScope.launch {
            val release = try {
                withContext(Dispatchers.IO) { Updater.check(this@MainActivity) }
            } catch (e: Exception) {
                if (manual) status.text = "No se pudo comprobar si hay actualizaciones"
                updating = false
                return@launch
            }
            updating = false
            if (release == null) {
                if (manual) status.text = "Tienes la última versión"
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
        val bar = LinearProgressIndicator(this).apply { max = 100; isIndeterminate = false }
        val box = android.widget.FrameLayout(this).apply {
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(bar)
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
                        runOnUiThread { bar.setProgressCompat(p, true) }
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
                status.text = "No se pudo descargar la actualización: ${e.message}"
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    /** Recibe enlaces desde el menú Compartir y empieza a descargar solo. */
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

    private fun currentMode() = when (modes.checkedButtonId) {
        R.id.modeCompat -> Modes.COMPAT
        R.id.modeAudio -> Modes.AUDIO
        else -> Modes.MAX
    }

    private fun startDownload() {
        val list = urlRegex.findAll(urls.text?.toString().orEmpty())
            .map { it.value.trimEnd(')', '.', ',', ';', ']') }
            .distinct().toList()
        if (list.isEmpty()) {
            status.text = "No veo ningún enlace. Pega uno que empiece por https://"
            return
        }
        DownloadService.start(this, list, currentMode())
        urls.setText("")
    }

    private fun pasteFromClipboard() {
        val cm = getSystemService(ClipboardManager::class.java)
        val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (clip.isNullOrBlank()) {
            status.text = "El portapapeles está vacío"
            return
        }
        val current = urls.text?.toString().orEmpty().trim()
        urls.setText(if (current.isEmpty()) clip.trim() else current + "\n" + clip.trim())
        urls.setSelection(urls.text?.length ?: 0)
    }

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

    private fun observe() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { Engine.status.collect { status.text = it } }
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
                launch {
                    Engine.log.collect {
                        log.text = it
                        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
                    }
                }
                launch {
                    Engine.busy.collect { busy ->
                        btnCancel.visibility = if (busy) View.VISIBLE else View.GONE
                        btnDownload.text = if (busy) "Añadir a la cola" else "Descargar"
                    }
                }
                launch {
                    Engine.ready.collect { ready -> btnDownload.isEnabled = true; if (!ready) btnDownload.alpha = 0.7f else btnDownload.alpha = 1f }
                }
            }
        }
    }
}
