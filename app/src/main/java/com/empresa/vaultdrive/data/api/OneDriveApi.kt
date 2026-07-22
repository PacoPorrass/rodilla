package com.empresa.vaultdrive.data.api

import com.empresa.vaultdrive.data.model.*
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.*
import java.util.concurrent.TimeUnit

interface OneDriveApi {

    // ── Drive propio ───────────────────────────────────────────────

    @GET("v1.0/me/drive/items/{itemId}/children")
    suspend fun getChildren(
        @Header("Authorization") token: String,
        @Path("itemId") itemId: String,
        @Query("\$select") select: String = "id,name,folder,file,size,lastModifiedDateTime,@microsoft.graph.downloadUrl,remoteItem",
        @Query("\$top") top: Int = 200,
        @Query("\$orderby") orderby: String = "name asc"
    ): Response<DriveItemListResponse>

    // ── Drive externo ──────────────────────────────────────────────

    @GET("v1.0/drives/{driveId}/items/{itemId}/children")
    suspend fun getChildrenByDrive(
        @Header("Authorization") token: String,
        @Path("driveId") driveId: String,
        @Path("itemId") itemId: String,
        @Query("\$select") select: String = "id,name,folder,file,size,lastModifiedDateTime,@microsoft.graph.downloadUrl,remoteItem",
        @Query("\$top") top: Int = 200,
        @Query("\$orderby") orderby: String = "name asc"
    ): Response<DriveItemListResponse>

    // ── sharedWithMe ───────────────────────────────────────────────

    @GET("v1.0/me/drive/sharedWithMe")
    suspend fun getSharedWithMe(
        @Header("Authorization") token: String,
        @Query("\$top") top: Int = 200
    ): Response<DriveItemListResponse>

    @GET("v1.0/me/drive/sharedWithMe")
    suspend fun getSharedWithMeRaw(
        @Header("Authorization") token: String
    ): Response<ResponseBody>

    // ── SharePoint: carpeta específica por ruta ────────────────────
    // Resuelve directamente 04_Obras en el site UCIG — una sola llamada

    @GET("v1.0/sites/{hostname}:/sites/{sitePath}:/drive/root:/{folderPath}")
    suspend fun getSiteFolderItem(
        @Header("Authorization") token: String,
        @Path("hostname", encoded = true) hostname: String,
        @Path("sitePath", encoded = true) sitePath: String,
        @Path("folderPath", encoded = true) folderPath: String,
        @Query("\$select") select: String = "id,name,folder,parentReference"
    ): Response<DriveItem>

    // ── Crear carpeta ──────────────────────────────────────────────

    @POST("v1.0/me/drive/items/{parentId}/children")
    suspend fun createFolder(
        @Header("Authorization") token: String,
        @Path("parentId") parentId: String,
        @Body body: CreateFolderRequest
    ): Response<DriveItem>

    @POST("v1.0/drives/{driveId}/items/{parentId}/children")
    suspend fun createFolderInDrive(
        @Header("Authorization") token: String,
        @Path("driveId") driveId: String,
        @Path("parentId") parentId: String,
        @Body body: CreateFolderRequest
    ): Response<DriveItem>

    @POST("v1.0/drives/{driveId}/root/children")
    suspend fun createFolderInDriveRoot(
        @Header("Authorization") token: String,
        @Path("driveId") driveId: String,
        @Body body: CreateFolderRequest
    ): Response<DriveItem>

    // ── Renombrar ──────────────────────────────────────────────────

    @PATCH("v1.0/me/drive/items/{itemId}")
    suspend fun renameItem(
        @Header("Authorization") token: String,
        @Path("itemId") itemId: String,
        @Body body: RenameRequest
    ): Response<DriveItem>

    @PATCH("v1.0/drives/{driveId}/items/{itemId}")
    suspend fun renameItemByDrive(
        @Header("Authorization") token: String,
        @Path("driveId") driveId: String,
        @Path("itemId") itemId: String,
        @Body body: RenameRequest
    ): Response<DriveItem>

    // ── Upload pequeño ─────────────────────────────────────────────

    @PUT("v1.0/me/drive/items/{parentId}:/{fileName}:/content")
    suspend fun uploadSmall(
        @Header("Authorization") token: String,
        @Path("parentId") parentId: String,
        @Path("fileName", encoded = false) fileName: String,
        @Body content: RequestBody
    ): Response<DriveItem>

    @PUT("v1.0/me/drive/root:/{fileName}:/content")
    suspend fun uploadSmallToRoot(
        @Header("Authorization") token: String,
        @Path("fileName", encoded = false) fileName: String,
        @Body content: RequestBody
    ): Response<DriveItem>

    @PUT("v1.0/drives/{driveId}/items/{parentId}:/{fileName}:/content")
    suspend fun uploadSmallByDrive(
        @Header("Authorization") token: String,
        @Path("driveId") driveId: String,
        @Path("parentId") parentId: String,
        @Path("fileName", encoded = false) fileName: String,
        @Body content: RequestBody
    ): Response<DriveItem>

    @PUT("v1.0/drives/{driveId}/root:/{fileName}:/content")
    suspend fun uploadSmallToRootByDrive(
        @Header("Authorization") token: String,
        @Path("driveId") driveId: String,
        @Path("fileName", encoded = false) fileName: String,
        @Body content: RequestBody
    ): Response<DriveItem>

    // ── Upload session (archivos grandes) ──────────────────────────

    @POST("v1.0/me/drive/items/{parentId}:/{fileName}:/createUploadSession")
    suspend fun createUploadSession(
        @Header("Authorization") token: String,
        @Path("parentId") parentId: String,
        @Path("fileName", encoded = false) fileName: String,
        @Body body: UploadSessionRequest
    ): Response<UploadSession>

    @POST("v1.0/me/drive/root:/{fileName}:/createUploadSession")
    suspend fun createUploadSessionToRoot(
        @Header("Authorization") token: String,
        @Path("fileName", encoded = false) fileName: String,
        @Body body: UploadSessionRequest
    ): Response<UploadSession>

    @POST("v1.0/drives/{driveId}/items/{parentId}:/{fileName}:/createUploadSession")
    suspend fun createUploadSessionByDrive(
        @Header("Authorization") token: String,
        @Path("driveId") driveId: String,
        @Path("parentId") parentId: String,
        @Path("fileName", encoded = false) fileName: String,
        @Body body: UploadSessionRequest
    ): Response<UploadSession>

    @POST("v1.0/drives/{driveId}/root:/{fileName}:/createUploadSession")
    suspend fun createUploadSessionToRootByDrive(
        @Header("Authorization") token: String,
        @Path("driveId") driveId: String,
        @Path("fileName", encoded = false) fileName: String,
        @Body body: UploadSessionRequest
    ): Response<UploadSession>

    companion object {
        fun create(): OneDriveApi {
            val clientBuilder = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(120, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)

            if (com.empresa.vaultdrive.BuildConfig.DEBUG) {
                try {
                    val logger = okhttp3.logging.HttpLoggingInterceptor().apply {
                        level = okhttp3.logging.HttpLoggingInterceptor.Level.BASIC
                    }
                    clientBuilder.addInterceptor(logger)
                } catch (_: Exception) {}
            }

            return Retrofit.Builder()
                .baseUrl("https://graph.microsoft.com/")
                .client(clientBuilder.build())
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(OneDriveApi::class.java)
        }
    }
}
