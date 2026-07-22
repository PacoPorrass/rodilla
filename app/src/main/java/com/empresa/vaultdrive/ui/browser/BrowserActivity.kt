package com.empresa.vaultdrive.ui.browser

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.snackbar.Snackbar
import com.empresa.vaultdrive.R
import com.empresa.vaultdrive.core.security.Prefs
import com.empresa.vaultdrive.core.security.PinnedFolder
import com.empresa.vaultdrive.core.session.TokenManager
import com.empresa.vaultdrive.data.cache.FolderCache
import com.empresa.vaultdrive.data.model.FileItem
import com.empresa.vaultdrive.data.model.Result
import com.empresa.vaultdrive.data.repository.Repository
import com.empresa.vaultdrive.databinding.ActivityBrowserBinding
import com.empresa.vaultdrive.databinding.HeaderPinnedBinding
import com.empresa.vaultdrive.ui.auth.AuthActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "VaultDrive"

class BrowserActivity : AppCompatActivity() {

    private lateinit var b: ActivityBrowserBinding
    private lateinit var repo: Repository
    private lateinit var adapter: FileAdapter
    private lateinit var headerAdapter: HeaderAdapter
    private var hb: HeaderPinnedBinding? = null

    data class Crumb(val item: FileItem, val driveId: String?)
    private val breadcrumb = ArrayDeque<Crumb>()
    private var currentFolder: FileItem? = null
    private var currentDriveId: String? = null
    private var pendingCameraUri: Uri? = null
    private var loadJob: Job? = null

    // ── Launchers ──────────────────────────────────────────────────

    private val pickLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val uris = data.clipData
            ?.let { c -> (0 until c.itemCount).map { c.getItemAt(it).uri } }
            ?: listOfNotNull(data.data)
        if (uris.size == 1) askRenameAndUpload(uris[0])
        else uris.forEach { uploadFile(it, null) }
    }

    private val cameraLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        if (success) {
            val uri = pendingCameraUri ?: return@registerForActivityResult
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            askRenameBeforeUpload(uri, "$stamp.jpg")
        }
    }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.all { it }) openPicker()
        else snack("Necesito permiso para acceder a los archivos")
    }

    private val cameraPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchCamera()
        else snack("Necesito permiso para usar la cámara")
    }

    // ── Lifecycle ──────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityBrowserBinding.inflate(layoutInflater)
        setContentView(b.root)
        repo = Repository(this)
        repo.cleanCameraCache()       // limpiar fotos temporales de sesiones anteriores
        setupBackHandler()
        setupRecycler()
        setupButtons()
        loadRootWithShared()
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (breadcrumb.isNotEmpty()) navigateUp()
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
            }
        })
    }

    // ── RecyclerView ───────────────────────────────────────────────

    private fun setupRecycler() {
        adapter = FileAdapter(
            onClick = { item ->
                if (item.isFolder) {
                    val navId   = if (item.id.startsWith("site_")) "root" else item.id
                    val driveId = item.driveId?.takeIf { it.isNotBlank() } ?: currentDriveId
                    openFolder(item.copy(id = navId), driveId)
                }
            },
            onLongClick = { item -> showItemMenu(item) }
        )

        headerAdapter = HeaderAdapter { binding ->
            hb = binding
            binding.sectionPinned.visibility = View.GONE
        }

        b.rvFiles.layoutManager = LinearLayoutManager(this)
        b.rvFiles.setHasFixedSize(false)
        b.rvFiles.adapter = ConcatAdapter(
            ConcatAdapter.Config.Builder().setIsolateViewTypes(true).build(),
            headerAdapter, adapter
        )
        b.swipeRefresh.setOnRefreshListener {
            FolderCache.invalidateAll()   // pull-to-refresh fuerza recarga real
            refresh()
        }
    }

    private fun setupButtons() {
        b.btnBack.setOnClickListener { navigateUp() }
        b.fabCamera.setOnClickListener { checkCameraAndLaunch() }
        b.fabUpload.setOnClickListener { checkPermAndPick() }
        b.fabNewFolder.setOnClickListener { showCreateFolderDialog() }
        b.tvUserName.text = Prefs.userName.substringBefore("@")
        b.tvUserName.setOnLongClickListener {
            startActivity(Intent(this, DebugActivity::class.java)); true
        }
        b.btnSignOut.setOnClickListener { confirmSignOut() }
    }

    // ── Favoritos ──────────────────────────────────────────────────

    private fun refreshPinnedCards() {
        val header = hb ?: run { headerAdapter.notifyItemChanged(0); return }
        header.llPinnedCards.removeAllViews()
        val pinned = Prefs.getPinnedFolders()

        header.tvFilesLabel.text = if (currentFolder == null)
            "📂  MIS CARPETAS Y ARCHIVOS"
        else
            "📂  ${currentFolder!!.name.uppercase(Locale.getDefault())}"

        if (pinned.isEmpty() || currentFolder != null) {
            header.sectionPinned.visibility = View.GONE
            return
        }
        header.sectionPinned.visibility = View.VISIBLE

        pinned.forEach { folder ->
            val card = LayoutInflater.from(this)
                .inflate(R.layout.card_pinned_folder, header.llPinnedCards, false)
            card.findViewById<android.widget.ImageView>(R.id.iv_pinned_icon)
                .setImageResource(if (folder.isShared) R.drawable.ic_folder_shared else R.drawable.ic_folder)
            card.findViewById<android.widget.TextView>(R.id.tv_pinned_name).text = folder.name
            card.findViewById<android.widget.TextView>(R.id.tv_pinned_subtitle).text =
                if (folder.isShared) "⭐  Compartida · Favorito" else "⭐  Favorito"
            card.setOnClickListener {
                val navId = if (folder.id.startsWith("site_")) "root" else folder.id
                openFolder(FileItem(navId, folder.name, true, isShared = folder.isShared),
                    folder.driveId.ifBlank { null })
            }
            card.setOnLongClickListener {
                AlertDialog.Builder(this, R.style.VaultDialog)
                    .setTitle("Quitar de Favoritos")
                    .setMessage("¿Quitar \"${folder.name}\" de sus favoritos?")
                    .setPositiveButton("Quitar") { _, _ ->
                        Prefs.unpinFolder(folder.id); refreshPinnedCards()
                        snack("\"${folder.name}\" quitada de Favoritos")
                    }
                    .setNegativeButton("Cancelar", null).show()
                true
            }
            header.llPinnedCards.addView(card)
        }
    }

    // ── Carga raíz ─────────────────────────────────────────────────

    private fun loadRootWithShared() {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            b.swipeRefresh.isRefreshing = true
            val token = getToken() ?: return@launch

            // Solo mostrar 04_Obras de SharePoint UCIG — sin OneDrive personal
            val sitesResult = repo.getSharedFoldersFromSites(token)
            val siteItems   = if (sitesResult is Result.Success) sitesResult.data else emptyList()

            if (currentFolder != null) return@launch

            adapter.submitList(siteItems)
            b.tvEmpty.visibility = if (siteItems.isEmpty()) View.VISIBLE else View.GONE
            b.swipeRefresh.isRefreshing = false
            refreshPinnedCards()
        }
    }

    // ── Navegación ─────────────────────────────────────────────────

    private fun openFolder(folder: FileItem, driveId: String?) {
        loadJob?.cancel()
        breadcrumb.addLast(Crumb(
            currentFolder ?: FileItem("root", "Mis archivos", true), currentDriveId
        ))
        currentFolder  = folder
        currentDriveId = driveId
        b.tvCurrentFolder.text = folder.name
        b.btnBack.visibility   = View.VISIBLE
        refreshPinnedCards()
        loadFolder(folder.id, driveId)
    }

    private fun navigateUp() {
        loadJob?.cancel()
        if (breadcrumb.isEmpty()) return
        val parent    = breadcrumb.removeLast()
        val isAppRoot = parent.item.id == "root" && parent.driveId == null
        currentFolder  = if (isAppRoot) null else parent.item
        currentDriveId = parent.driveId
        val isRoot = currentFolder == null
        b.tvCurrentFolder.text = if (isRoot) "Mis archivos" else currentFolder!!.name
        b.btnBack.visibility   = if (breadcrumb.isEmpty() && isRoot) View.GONE else View.VISIBLE
        refreshPinnedCards()
        if (isRoot) loadRootWithShared() else loadFolder(currentFolder!!.id, currentDriveId)
    }

    private fun refresh() {
        if (currentFolder == null) loadRootWithShared()
        else loadFolder(currentFolder!!.id, currentDriveId, forceRefresh = true)
    }

    private fun loadFolder(folderId: String, driveId: String?, forceRefresh: Boolean = false) {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            // Mostrar caché inmediatamente si existe (sensación de velocidad)
            val cached = FolderCache.get(folderId, driveId)
            if (cached != null && !forceRefresh) {
                adapter.submitList(cached)
                b.tvEmpty.visibility = if (cached.isEmpty()) View.VISIBLE else View.GONE
            } else {
                b.swipeRefresh.isRefreshing = true
            }

            val token = getToken() ?: return@launch
            when (val r = repo.getChildren(token, folderId, driveId, forceRefresh)) {
                is Result.Success -> {
                    // Guard: no actualizar si el usuario ya navegó a otro sitio
                    val expectedId = currentFolder?.id ?: "root"
                    if (folderId != expectedId && currentFolder != null) {
                        b.swipeRefresh.isRefreshing = false
                        return@launch
                    }
                    adapter.submitList(r.data)
                    b.tvEmpty.visibility = if (r.data.isEmpty()) View.VISIBLE else View.GONE
                }
                is Result.Error -> snackRetry("Error al cargar: ${r.message}") {
                    loadFolder(folderId, driveId, forceRefresh = true)
                }
            }
            b.swipeRefresh.isRefreshing = false
        }
    }

    // ── Menú (pulsación larga) ─────────────────────────────────────

    private fun showItemMenu(item: FileItem) {
        val isPinned   = item.isFolder && Prefs.isFolderPinned(item.id)
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_item_menu, null)
        val dialog     = AlertDialog.Builder(this, R.style.VaultDialog).setView(dialogView).create()

        dialogView.findViewById<android.widget.TextView>(R.id.tv_dialog_title).text = item.name
        val btnPin     = dialogView.findViewById<View>(R.id.btn_pin)
        val tvPinLabel = dialogView.findViewById<android.widget.TextView>(R.id.tv_pin_label)

        if (item.isFolder) {
            btnPin.visibility = View.VISIBLE
            if (isPinned) {
                tvPinLabel.text = "❌  Quitar de Favoritos"
                tvPinLabel.setTextColor(getColor(R.color.error_red))
            } else {
                tvPinLabel.text = "⭐  Guardar en Favoritos"
                tvPinLabel.setTextColor(getColor(R.color.pinned_tint))
            }
            btnPin.setOnClickListener {
                dialog.dismiss()
                if (isPinned) {
                    Prefs.unpinFolder(item.id)
                    snack("\"${item.name}\" quitada de Favoritos")
                } else {
                    Prefs.pinFolder(PinnedFolder(
                        id       = item.id,
                        name     = item.name,
                        driveId  = item.driveId?.takeIf { it.isNotBlank() } ?: currentDriveId ?: "",
                        isShared = item.isShared
                    ))
                    snack("✅  \"${item.name}\" guardada en Favoritos")
                }
                refreshPinnedCards()
            }
        } else {
            btnPin.visibility = View.GONE
        }
        dialogView.findViewById<View>(R.id.btn_rename).setOnClickListener {
            dialog.dismiss(); showRenameDialog(item)
        }
        dialogView.findViewById<View>(R.id.btn_cancel).setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    // ── Renombrar ──────────────────────────────────────────────────

    private fun showRenameDialog(item: FileItem) {
        val ext  = if (!item.isFolder && item.name.contains('.')) ".${item.name.substringAfterLast('.')}" else ""
        val base = item.name.removeSuffix(ext)
        val et   = EditText(this).apply {
            setText(base); setTextColor(getColor(R.color.text_primary))
            textSize = 20f; background = null; selectAll()
        }
        AlertDialog.Builder(this, R.style.VaultDialog)
            .setTitle("Cambiar nombre")
            .setView(LinearLayout(this).apply { setPadding(64, 24, 64, 0); addView(et) })
            .setPositiveButton("Guardar") { _, _ ->
                val newName = et.text.toString().trim() + ext
                if (newName.isNotBlank() && newName != item.name) doRename(item, newName)
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun doRename(item: FileItem, newName: String) {
        lifecycleScope.launch {
            val token   = getToken() ?: return@launch
            val driveId = item.driveId?.takeIf { it.isNotBlank() } ?: currentDriveId
            when (val r = repo.renameItem(token, item.id, newName, driveId)) {
                is Result.Success -> {
                    snack("✅  Renombrado a \"$newName\"")
                    if (item.isFolder && Prefs.isFolderPinned(item.id)) {
                        Prefs.unpinFolder(item.id)
                        Prefs.pinFolder(PinnedFolder(item.id, newName, driveId ?: "", item.isShared))
                        refreshPinnedCards()
                    }
                    refresh()
                }
                is Result.Error -> snack("❌  No se pudo renombrar: ${r.message}")
            }
        }
    }

    // ── Crear carpeta ──────────────────────────────────────────────

    private fun showCreateFolderDialog() {
        val et = EditText(this).apply {
            hint = "Nombre de la carpeta"
            setTextColor(getColor(R.color.text_primary))
            textSize = 20f; background = null
        }
        AlertDialog.Builder(this, R.style.VaultDialog)
            .setTitle("📁  Nueva carpeta")
            .setView(LinearLayout(this).apply { setPadding(64, 24, 64, 0); addView(et) })
            .setPositiveButton("Crear") { _, _ ->
                val name = et.text.toString().trim()
                if (name.isNotBlank()) doCreateFolder(name)
                else snack("Escribe un nombre para la carpeta")
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun doCreateFolder(name: String) {
        lifecycleScope.launch {
            val token    = getToken() ?: return@launch
            val parentId = currentFolder?.id ?: "root"
            when (val r = repo.createFolder(token, parentId, name, currentDriveId)) {
                is Result.Success -> { snack("✅  Carpeta \"$name\" creada"); refresh() }
                is Result.Error   -> snack("❌  ${r.message}")
            }
        }
    }

    // ── Cámara ─────────────────────────────────────────────────────

    private fun checkCameraAndLaunch() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED) launchCamera()
        else cameraPermLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun launchCamera() {
        try {
            val dir   = File(cacheDir, "camera_photos").also { it.mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val tmp   = File(dir, "cam_$stamp.jpg")
            pendingCameraUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", tmp)
            cameraLauncher.launch(pendingCameraUri)
        } catch (e: Exception) {
            snack("No se pudo abrir la cámara: ${e.message}")
        }
    }

    private fun askRenameBeforeUpload(uri: Uri, defaultName: String) {
        val base = defaultName.substringBeforeLast('.')
        val et   = EditText(this).apply {
            setText(base); setTextColor(getColor(R.color.text_primary))
            textSize = 20f; background = null; selectAll()
        }
        AlertDialog.Builder(this, R.style.VaultDialog)
            .setTitle("📷  Nombre de la foto")
            .setView(LinearLayout(this).apply { setPadding(64, 24, 64, 0); addView(et) })
            .setPositiveButton("Subir foto") { _, _ ->
                uploadFile(uri, (et.text.toString().trim().ifBlank { base }) + ".jpg")
            }
            .setNegativeButton("Cancelar", null).setCancelable(false).show()
    }

    private fun askRenameAndUpload(uri: Uri) {
        val orig = getFileName(uri)
        val ext  = if (orig.contains('.')) ".${orig.substringAfterLast('.')}" else ""
        val base = orig.removeSuffix(ext)
        val et   = EditText(this).apply {
            setText(base); setTextColor(getColor(R.color.text_primary))
            textSize = 20f; background = null; selectAll()
        }
        AlertDialog.Builder(this, R.style.VaultDialog)
            .setTitle("⬆️  Nombre del archivo")
            .setView(LinearLayout(this).apply { setPadding(64, 24, 64, 0); addView(et) })
            .setPositiveButton("Subir") { _, _ ->
                uploadFile(uri, (et.text.toString().trim().ifBlank { base }) + ext)
            }
            .setNegativeButton("Subir sin renombrar") { _, _ -> uploadFile(uri, null) }.show()
    }

    // ── Upload ─────────────────────────────────────────────────────

    private fun uploadFile(uri: Uri, customName: String?) {
        lifecycleScope.launch {
            val token    = getToken() ?: return@launch
            val parentId = currentFolder?.id ?: "root"
            b.layoutUploadProgress.visibility = View.VISIBLE
            b.uploadBar.visibility            = View.VISIBLE
            b.tvUploadPct.visibility          = View.VISIBLE
            when (val r = repo.uploadFile(token, parentId, uri, customName, currentDriveId) { pct ->
                runOnUiThread { b.uploadBar.progress = pct; b.tvUploadPct.text = "$pct%" }
            }) {
                is Result.Success -> { snack("✅  Subido correctamente"); refresh() }
                is Result.Error   -> snackRetry("❌  Error al subir: ${r.message}") { uploadFile(uri, customName) }
            }
            b.layoutUploadProgress.visibility = View.GONE
        }
    }

    // ── Helpers ────────────────────────────────────────────────────

    private fun getFileName(uri: Uri): String {
        var name = "archivo_${System.currentTimeMillis()}"
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) name = c.getString(idx) ?: name
        }
        return name
    }

    private fun confirmSignOut() {
        AlertDialog.Builder(this, R.style.VaultDialog)
            .setTitle("¿Desea salir?")
            .setMessage("Se cerrará su sesión de empresa.")
            .setPositiveButton("Sí, salir") { _, _ ->
                FolderCache.invalidateAll()
                TokenManager.signOut {
                    startActivity(Intent(this, AuthActivity::class.java)); finish()
                }
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private suspend fun getToken(): String? {
        if (Prefs.isTokenValid()) return Prefs.token
        val r = TokenManager.refreshSilently()
        if (r == null) { startActivity(Intent(this, AuthActivity::class.java)); finish() }
        return r
    }

    private fun checkPermAndPick() {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        if (perms.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED })
            openPicker() else permLauncher.launch(perms)
    }

    private fun openPicker() {
        pickLauncher.launch(Intent.createChooser(
            Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                    "image/*", "video/*", "application/pdf",
                    "application/msword",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.ms-excel",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                ))
            }, "Seleccionar archivos"
        ))
    }

    private fun snack(msg: String) =
        Snackbar.make(b.root, msg, Snackbar.LENGTH_LONG).show()

    private fun snackRetry(msg: String, onRetry: () -> Unit) {
        Snackbar.make(b.root, msg, Snackbar.LENGTH_LONG)
            .setAction("Reintentar") { onRetry() }
            .show()
    }
}
