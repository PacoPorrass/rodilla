package com.empresa.vaultdrive.data.repository

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.empresa.vaultdrive.data.api.OneDriveApi
import com.empresa.vaultdrive.data.cache.FolderCache
import com.empresa.vaultdrive.data.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

private const val TAG = "VaultDrive"

class Repository(private val context: Context) {

    private val api = OneDriveApi.create()
    private val uploadClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    private fun bearer(t: String) = "Bearer $t"

    // ── Archivos propios y externos ───────────────────────────────

    suspend fun getChildren(
        token: String,
        folderId: String,
        driveId: String? = null,
        forceRefresh: Boolean = false
    ): Result<List<FileItem>> = withContext(Dispatchers.IO) {
        // Devolver caché si está fresca
        if (!forceRefresh) {
            FolderCache.get(folderId, driveId)?.let { return@withContext Result.Success(it) }
        }
        try {
            val resp = if (!driveId.isNullOrBlank())
                api.getChildrenByDrive(bearer(token), driveId, folderId)
            else
                api.getChildren(bearer(token), folderId)

            if (resp.isSuccessful) {
                val items = resp.body()?.value?.map { it.toFileItem() } ?: emptyList()
                FolderCache.put(folderId, driveId, items)
                Result.Success(items)
            } else {
                Result.Error("Error ${resp.code()}: ${resp.message()}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "getChildren: ${e.message}")
            // Si hay caché aunque sea vieja, devolver eso
            FolderCache.get(folderId, driveId)?.let { return@withContext Result.Success(it) }
            Result.Error(e.message ?: "Error de red")
        }
    }

    // ── sharedWithMe ──────────────────────────────────────────────

    suspend fun getSharedWithMe(token: String): Result<List<FileItem>> =
        withContext(Dispatchers.IO) {
            try {
                val resp = api.getSharedWithMe(bearer(token))
                if (resp.isSuccessful) {
                    val items = resp.body()?.value
                        ?.map { it.toFileItem() }
                        ?.filter { it.name.isNotBlank() }
                        ?: emptyList()
                    Log.d(TAG, "sharedWithMe: ${items.size}")
                    Result.Success(items)
                } else {
                    Log.e(TAG, "sharedWithMe error ${resp.code()}")
                    Result.Success(emptyList())
                }
            } catch (e: Exception) {
                Log.e(TAG, "sharedWithMe: ${e.message}")
                Result.Success(emptyList())
            }
        }

    // ── Carpeta SharePoint específica: 04_Obras en UCIG ──────────
    // URL origen: https://urbanconstruccion.sharepoint.com/sites/UCIG/Documentos compartidos/04_Obras
    // Acceso directo por ruta — sin descubrir todos los sites del tenant

    private val SP_HOSTNAME    = "urbanconstruccion.sharepoint.com"
    private val SP_SITE_PATH   = "UCIG"
    private val SP_FOLDER_PATH = "Documentos compartidos/04_Obras"
    private val SP_FOLDER_NAME = "04_Obras"

    suspend fun getSharedFoldersFromSites(token: String): Result<List<FileItem>> =
        withContext(Dispatchers.IO) {
            try {
                Log.d(TAG, "Resolviendo carpeta SharePoint: $SP_FOLDER_NAME")

                // Una sola llamada API: resuelve el item de la carpeta y devuelve
                // su id y su parentReference.driveId en la misma respuesta
                val resp = api.getSiteFolderItem(
                    bearer(token),
                    SP_HOSTNAME,
                    SP_SITE_PATH,
                    SP_FOLDER_PATH,
                    select = "id,name,folder,parentReference"
                )

                if (!resp.isSuccessful) {
                    val err = resp.errorBody()?.string() ?: ""
                    Log.e(TAG, "getSiteFolderItem error ${resp.code()}: $err")
                    return@withContext Result.Success(emptyList())
                }

                val item    = resp.body() ?: return@withContext Result.Success(emptyList())
                val itemId  = item.id
                val driveId = item.parentReference?.driveId

                if (itemId.isBlank() || driveId.isNullOrBlank()) {
                    Log.e(TAG, "04_Obras: id o driveId vacíos — id='$itemId' driveId='$driveId'")
                    return@withContext Result.Success(emptyList())
                }

                Log.d(TAG, "04_Obras resuelta: id=$itemId driveId=$driveId")

                Result.Success(listOf(FileItem(
                    id       = itemId,
                    name     = SP_FOLDER_NAME,
                    isFolder = true,
                    isShared = true,
                    driveId  = driveId
                )))
            } catch (e: Exception) {
                Log.e(TAG, "getSharedFoldersFromSites: ${e.message}", e)
                Result.Success(emptyList())
            }
        }

    // ── Crear carpeta ─────────────────────────────────────────────

    suspend fun createFolder(
        token: String, parentId: String, name: String, driveId: String? = null
    ): Result<FileItem> = withContext(Dispatchers.IO) {
        try {
            val realId = if (parentId.startsWith("site_")) "root" else parentId
            val isRoot = realId == "root"
            val hasExt = !driveId.isNullOrBlank()
            val body   = CreateFolderRequest(name.trim())
            val resp = when {
                isRoot && hasExt -> api.createFolderInDriveRoot(bearer(token), driveId!!, body)
                hasExt           -> api.createFolderInDrive(bearer(token), driveId!!, realId, body)
                else             -> api.createFolder(bearer(token), realId, body)
            }
            if (resp.isSuccessful) {
                FolderCache.invalidate(parentId, driveId)
                Result.Success(resp.body()!!.toFileItem())
            } else Result.Error("Error ${resp.code()}: ${resp.message()}")
        } catch (e: Exception) { Result.Error(e.message ?: "Error") }
    }

    // ── Renombrar ─────────────────────────────────────────────────

    suspend fun renameItem(
        token: String, itemId: String, newName: String, driveId: String? = null
    ): Result<FileItem> = withContext(Dispatchers.IO) {
        try {
            val resp = if (!driveId.isNullOrBlank())
                api.renameItemByDrive(bearer(token), driveId, itemId, RenameRequest(newName.trim()))
            else
                api.renameItem(bearer(token), itemId, RenameRequest(newName.trim()))
            if (resp.isSuccessful) {
                FolderCache.invalidateAll()   // nombre cambió, invalidar todo
                Result.Success(resp.body()!!.toFileItem())
            } else Result.Error("Error ${resp.code()}: ${resp.message()}")
        } catch (e: Exception) { Result.Error(e.message ?: "Error al renombrar") }
    }

    // ── Subir archivo ─────────────────────────────────────────────

    suspend fun uploadFile(
        token: String, parentId: String, uri: Uri,
        customName: String? = null, driveId: String? = null,
        onProgress: (Int) -> Unit = {}
    ): Result<FileItem> = withContext(Dispatchers.IO) {
        var tmp: File? = null
        try {
            val finalName  = customName?.ifBlank { null } ?: getFileName(uri)
            tmp = File(context.cacheDir, "up_${System.currentTimeMillis()}")
            context.contentResolver.openInputStream(uri)?.use { i ->
                FileOutputStream(tmp).use { o -> i.copyTo(o) }
            } ?: return@withContext Result.Error("No se puede abrir el archivo")

            val realId   = if (parentId.startsWith("site_")) "root" else parentId
            val isRoot   = realId == "root"
            val hasExt   = !driveId.isNullOrBlank()
            val mimeType = getMime(finalName).toMediaType()

            val resp = if (tmp.length() <= 4 * 1024 * 1024) {
                onProgress(10)
                val body = tmp.asRequestBody(mimeType)
                val r = when {
                    isRoot && hasExt -> api.uploadSmallToRootByDrive(bearer(token), driveId!!, finalName, body)
                    isRoot           -> api.uploadSmallToRoot(bearer(token), finalName, body)
                    hasExt           -> api.uploadSmallByDrive(bearer(token), driveId!!, realId, finalName, body)
                    else             -> api.uploadSmall(bearer(token), realId, finalName, body)
                }
                onProgress(100)
                r
            } else {
                return@withContext uploadLarge(token, realId, finalName, tmp, driveId, isRoot, onProgress)
            }

            if (resp.isSuccessful) {
                FolderCache.invalidate(parentId, driveId)
                Result.Success(resp.body()!!.toFileItem())
            } else {
                val err = resp.errorBody()?.string() ?: ""
                Log.e(TAG, "upload error ${resp.code()}: $err")
                Result.Error("Error ${resp.code()}: ${resp.message()}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "uploadFile: ${e.message}", e)
            Result.Error(e.message ?: "Error al subir")
        } finally { tmp?.delete() }
    }

    private suspend fun uploadLarge(
        token: String, parentId: String, name: String,
        file: File, driveId: String?, isRoot: Boolean, onProgress: (Int) -> Unit
    ): Result<FileItem> {
        val hasExt = !driveId.isNullOrBlank()
        val sessionResp = when {
            isRoot && hasExt -> api.createUploadSessionToRootByDrive(bearer(token), driveId!!, name, UploadSessionRequest())
            isRoot           -> api.createUploadSessionToRoot(bearer(token), name, UploadSessionRequest())
            hasExt           -> api.createUploadSessionByDrive(bearer(token), driveId!!, parentId, name, UploadSessionRequest())
            else             -> api.createUploadSession(bearer(token), parentId, name, UploadSessionRequest())
        }
        if (!sessionResp.isSuccessful)
            return Result.Error("No se pudo iniciar la subida (${sessionResp.code()})")

        val uploadUrl = sessionResp.body()!!.uploadUrl
        val fileSize  = file.length()
        val chunkSize = 5 * 1024 * 1024
        var offset    = 0L

        file.inputStream().use { stream ->
            while (offset < fileSize) {
                val len   = minOf(chunkSize.toLong(), fileSize - offset).toInt()
                val chunk = ByteArray(len).also { stream.read(it) }
                val req   = Request.Builder().url(uploadUrl)
                    .put(chunk.toRequestBody("application/octet-stream".toMediaType()))
                    .header("Content-Range", "bytes $offset-${offset + len - 1}/$fileSize").build()
                val resp = uploadClient.newCall(req).execute()
                if (!resp.isSuccessful && resp.code != 202)
                    return Result.Error("Error en fragmento: ${resp.code}")
                offset += len
                onProgress(((offset.toFloat() / fileSize) * 100).toInt())
            }
        }
        FolderCache.invalidate(parentId, driveId)
        return Result.Success(FileItem(id = "", name = name, isFolder = false, size = fileSize))
    }

    // ── Utils ─────────────────────────────────────────────────────

    fun cleanCameraCache() {
        try {
            File(context.cacheDir, "camera_photos").listFiles()?.forEach { it.delete() }
        } catch (_: Exception) {}
    }

    private fun getFileName(uri: Uri): String {
        var name = "archivo_${System.currentTimeMillis()}"
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) name = c.getString(idx) ?: name
        }
        return name.replace(Regex("[/\\\\:*?\"<>|]"), "_")
    }

    private fun getMime(name: String) = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png"  -> "image/png"
        "gif"  -> "image/gif"
        "mp4"  -> "video/mp4"
        "pdf"  -> "application/pdf"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        else   -> "application/octet-stream"
    }
}
