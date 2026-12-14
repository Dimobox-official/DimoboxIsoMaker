package com.dimobox.isomaker

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import android.widget.EditText
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator

/** Ссылки на элементы экрана (вместо viewBinding — без лишних зависимостей). */
private class Views(a: AppCompatActivity) {
    val btnAddFiles: MaterialButton = a.findViewById(R.id.btnAddFiles)
    val btnAddFolder: MaterialButton = a.findViewById(R.id.btnAddFolder)
    val btnClear: MaterialButton = a.findViewById(R.id.btnClear)
    val switchRoot: MaterialSwitch = a.findViewById(R.id.switchRoot)
    val btnCreate: MaterialButton = a.findViewById(R.id.btnCreate)
    val btnCancel: MaterialButton = a.findViewById(R.id.btnCancel)
    val btnShare: MaterialButton = a.findViewById(R.id.btnShare)
    val btnTelegram: MaterialButton = a.findViewById(R.id.btnTelegram)
    val btnYoutube: MaterialButton = a.findViewById(R.id.btnYoutube)
    val btnBoosty: MaterialButton = a.findViewById(R.id.btnBoosty)
    val txtVersion: TextView = a.findViewById(R.id.txtVersion)
    val txtScan: TextView = a.findViewById(R.id.txtScan)
    val scanRow: View = a.findViewById(R.id.scanRow)
    val editLabel: EditText = a.findViewById(R.id.editLabel)
    val listEntries: LinearLayout = a.findViewById(R.id.listEntries)
    val txtEmpty: TextView = a.findViewById(R.id.txtEmpty)
    val txtSummary: TextView = a.findViewById(R.id.txtSummary)
    val progressCard: View = a.findViewById(R.id.progressCard)
    val resultCard: View = a.findViewById(R.id.resultCard)
    val progress: LinearProgressIndicator = a.findViewById(R.id.progress)
    val txtProgress: TextView = a.findViewById(R.id.txtProgress)
    val txtCurrent: TextView = a.findViewById(R.id.txtCurrent)
    val txtResult: TextView = a.findViewById(R.id.txtResult)
}

class MainActivity : AppCompatActivity() {

    private lateinit var b: Views
    private var scanning = 0

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) addFiles(uris)
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) addFolder(uri)
    }

    private val createIso = registerForActivityResult(ActivityResultContracts.CreateDocument("application/x-iso9660-image")) { uri ->
        if (uri != null) startBuild(uri)
    }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val jobListener: (JobState) -> Unit = { render(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        b = Views(this)

        b.btnAddFiles.setOnClickListener { if (!busy()) pickFiles.launch(arrayOf("*/*")) }
        b.btnAddFolder.setOnClickListener { if (!busy()) pickFolder.launch(null) }
        b.btnClear.setOnClickListener {
            if (busy()) return@setOnClickListener
            AppState.entries.clear(); IsoJob.reset(); refreshList()
        }
        b.switchRoot.isChecked = AppState.contentsToRoot
        b.switchRoot.setOnCheckedChangeListener { _, c -> AppState.contentsToRoot = c; refreshList() }
        b.btnCreate.setOnClickListener { onCreateClicked() }
        b.btnCancel.setOnClickListener { IsoJob.cancel() }
        b.btnShare.setOnClickListener { shareResult() }

        b.btnTelegram.setOnClickListener { open(getString(R.string.url_telegram)) }
        b.btnYoutube.setOnClickListener { open(getString(R.string.url_youtube)) }
        b.btnBoosty.setOnClickListener { open(getString(R.string.url_boosty)) }
        b.txtVersion.text = getString(R.string.version_line, appVersion())

        refreshList()
        handleShareIntent(intent)

        // уведомление с прогрессом сборки (Android 13+) — спрашиваем один раз при первом запуске
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    override fun onStart() { super.onStart(); IsoJob.addListener(jobListener) }
    override fun onStop() { IsoJob.removeListener(jobListener); super.onStop() }

    private fun busy(): Boolean {
        if (IsoJob.isRunning) { toast(R.string.wait_building); return true }
        return false
    }

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
    } catch (_: Exception) { "1.0" }

    // ---------------- добавление ----------------

    private fun handleShareIntent(intent: Intent?) {
        intent ?: return
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
            else -> emptyList()
        }
        intent.action = null
        if (uris.isNotEmpty() && !IsoJob.isRunning) addFiles(uris, persist = false)
    }

    private fun persist(uri: Uri) {
        try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
    }

    private fun addFiles(uris: List<Uri>, persist: Boolean = true) {
        if (persist) uris.forEach { persist(it) }
        background({ uris.map { DocScanner.scanFile(this, it) } }) { nodes ->
            nodes.forEach { AppState.entries.add(Entry(it, false)) }
        }
    }

    private fun addFolder(uri: Uri) {
        persist(uri)
        background({ DocScanner.scanTree(this, uri) { n -> runOnUiThread { b.txtScan.text = getString(R.string.scanning_n, n) } } }) { node ->
            AppState.entries.add(Entry(node, true))
            if (b.editLabel.text.isNullOrBlank()) b.editLabel.setText(node.name.take(32))
        }
    }

    private fun <T> background(work: () -> T, done: (T) -> Unit) {
        scanning++
        b.scanRow.visibility = View.VISIBLE
        b.txtScan.text = getString(R.string.scanning)
        Thread {
            val res = runCatching(work)
            runOnUiThread {
                scanning--
                if (scanning == 0) b.scanRow.visibility = View.GONE
                res.onSuccess { done(it); IsoJob.reset(); refreshList() }
                    .onFailure { toast(getString(R.string.read_error, it.message ?: it.javaClass.simpleName)) }
            }
        }.start()
    }

    private fun refreshList() {
        val list = b.listEntries
        list.removeAllViews()
        val inflater = LayoutInflater.from(this)
        AppState.entries.forEachIndexed { i, e ->
            val row = inflater.inflate(R.layout.item_entry, list, false)
            row.findViewById<ImageView>(R.id.icon).setImageResource(if (e.isFolder) R.drawable.ic_folder else R.drawable.ic_file)
            row.findViewById<TextView>(R.id.name).text = e.node.name
            row.findViewById<TextView>(R.id.info).text = if (e.isFolder) {
                getString(R.string.folder_info, e.node.fileCount, Fmt.size(e.node.totalSize))
            } else Fmt.size(e.node.size)
            row.findViewById<ImageButton>(R.id.remove).setOnClickListener {
                if (busy()) return@setOnClickListener
                AppState.entries.removeAt(i); IsoJob.reset(); refreshList()
            }
            list.addView(row)
        }
        val empty = AppState.entries.isEmpty()
        b.txtEmpty.visibility = if (empty) View.VISIBLE else View.GONE
        b.btnClear.visibility = if (empty) View.GONE else View.VISIBLE
        b.switchRoot.visibility = if (AppState.entries.any { it.isFolder }) View.VISIBLE else View.GONE
        val root = buildRoot()
        b.txtSummary.text = if (empty) "" else getString(R.string.summary, root.fileCount, Fmt.size(root.totalSize))
        b.btnCreate.isEnabled = !empty && !IsoJob.isRunning
    }

    private fun buildRoot(): IsoNode {
        val root = IsoNode("", true)
        for (e in AppState.entries) {
            val n = e.node.deepCopy()
            if (e.isFolder && AppState.contentsToRoot) n.children.forEach { root.addMerged(it) }
            else root.addMerged(n)
        }
        return root
    }

    // ---------------- сборка ----------------

    private fun currentLabel(): String {
        val typed = b.editLabel.text?.toString()?.trim().orEmpty()
        if (typed.isNotEmpty()) return typed
        return AppState.entries.firstOrNull()?.node?.name?.substringBeforeLast('.')?.take(32) ?: "DIMOBOX"
    }

    private fun onCreateClicked() {
        if (busy() || AppState.entries.isEmpty()) return
        val safe = currentLabel().replace(Regex("[\\\\/:*?\"<>|]"), "_")
        createIso.launch("$safe.iso")
    }

    private fun startBuild(out: Uri) {
        var name = "image.iso"
        contentResolver.query(out, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0) ?: name
        }
        IsoService.start(this, buildRoot(), currentLabel(), out, name)
    }

    private fun render(s: JobState) {
        val running = s is JobState.Running
        b.progressCard.visibility = if (running) View.VISIBLE else View.GONE
        b.resultCard.visibility = if (s is JobState.Done || s is JobState.Failed || s is JobState.Cancelled) View.VISIBLE else View.GONE
        b.btnCreate.isEnabled = !running && AppState.entries.isNotEmpty()
        if (running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        when (s) {
            is JobState.Running -> {
                val p = if (s.total > 0) (s.done * 1000 / s.total).toInt() else 0
                b.progress.isIndeterminate = s.done == 0L
                b.progress.setProgressCompat(p, true)
                b.txtProgress.text = getString(R.string.progress_line, p / 10.0, Fmt.size(s.done), Fmt.size(s.total))
                b.txtCurrent.text = s.file
            }
            is JobState.Done -> {
                b.txtResult.text = getString(R.string.done_long, s.name, Fmt.size(s.bytes)) +
                    if (s.shortFiles > 0) "\n" + getString(R.string.short_files, s.shortFiles) else ""
                b.btnShare.visibility = View.VISIBLE
            }
            is JobState.Failed -> { b.txtResult.text = getString(R.string.error_long, s.message); b.btnShare.visibility = View.GONE }
            is JobState.Cancelled -> { b.txtResult.text = getString(R.string.cancelled); b.btnShare.visibility = View.GONE }
            JobState.Idle -> Unit
        }
    }

    private fun shareResult() {
        val s = IsoJob.state as? JobState.Done ?: return
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/x-iso9660-image")
            .putExtra(Intent.EXTRA_STREAM, s.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, getString(R.string.share)))
    }

    private fun open(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: ActivityNotFoundException) { toast(url) }
    }

    private fun toast(res: Int) = toast(getString(res))
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
