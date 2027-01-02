package com.ink.reader.data.gdrive

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import com.ink.reader.BuildConfig
import com.ink.reader.data.local.LocalLibraryManager
import com.ink.reader.data.model.Chapter
import com.ink.reader.data.model.DriveEntry
import com.ink.reader.data.model.PageItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * Native Google Drive v3 connector for Android with 1-click OAuth PKCE loopback,
 * recursive chapter discovery, smart library container detection, and offline caching.
 */
class GoogleDriveClient(
    private val context: Context,
    private val localManager: LocalLibraryManager
) {
    private val prefs = context.getSharedPreferences("ink_gdrive", Context.MODE_PRIVATE)
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        const val DEFAULT_CLIENT_ID = "276262269814-vegk01gt2kj7njrhci76rbgpi7gh8595.apps.googleusercontent.com"
        private const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        private const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.readonly https://www.googleapis.com/auth/drive.file"
        private const val SYNC_FILE_NAME = "ink-sync.json"
    }

    private val oauthScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    var clientId: String
        get() = prefs.getString("client_id", "").orEmpty().ifBlank { DEFAULT_CLIENT_ID }
        set(value) = prefs.edit().putString("client_id", value.trim()).apply()

    var clientSecret: String
        get() = prefs.getString("client_secret", "").orEmpty().ifBlank { BuildConfig.GDRIVE_CLIENT_SECRET }
        set(value) = prefs.edit().putString("client_secret", value.trim()).apply()

    var rootFolderId: String
        get() = prefs.getString("root_folder_id", "root").orEmpty().ifBlank { "root" }
        set(value) = prefs.edit().putString("root_folder_id", value).apply()

    var rootFolderName: String
        get() = prefs.getString("root_folder_name", "Mi Unidad").orEmpty().ifBlank { "Mi Unidad" }
        set(value) = prefs.edit().putString("root_folder_name", value).apply()

    var accessToken: String
        get() = prefs.getString("access_token", "").orEmpty()
        set(value) = prefs.edit().putString("access_token", value.trim()).apply()

    private var refreshToken: String
        get() = prefs.getString("refresh_token", "").orEmpty()
        set(value) = prefs.edit().putString("refresh_token", value.trim()).apply()

    private var expiresAt: Long
        get() = prefs.getLong("expires_at", 0L)
        set(value) = prefs.edit().putLong("expires_at", value).apply()

    fun isConnected(): Boolean = accessToken.isNotBlank() || refreshToken.isNotBlank()

    fun disconnect() {
        prefs.edit()
            .remove("access_token")
            .remove("refresh_token")
            .remove("expires_at")
            .apply()
    }

    /**
     * 1-click OAuth 2.0 PKCE loopback flow using the system browser on Android.
     */
    suspend fun authorizeWithBrowser(): Unit = oauthScope.async {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val verifier = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )

        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 180_000
            val port = server.localPort
            val redirectUri = "http://127.0.0.1:$port/callback"

            val authUrl = AUTH_ENDPOINT.toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("client_id", clientId)
                .addQueryParameter("redirect_uri", redirectUri)
                .addQueryParameter("response_type", "code")
                .addQueryParameter("scope", DRIVE_SCOPE)
                .addQueryParameter("code_challenge", challenge)
                .addQueryParameter("code_challenge_method", "S256")
                .addQueryParameter("access_type", "offline")
                .addQueryParameter("prompt", "consent")
                .build()
                .toString()

            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)

            var authCode: String? = null
            var authError: String? = null

            // Loop until /callback arrives (ignore Chrome preconnect sockets & /favicon.ico)
            var attempts = 0
            while (authCode == null && authError == null && attempts < 10) {
                attempts++
                server.accept().use { socket ->
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    val requestLine = reader.readLine().orEmpty()
                    if (requestLine.isBlank()) return@use
                    val pathAndQuery = requestLine.substringAfter(' ', "").substringBefore(' ', "")
                    if (!pathAndQuery.startsWith("/callback")) {
                        val notFound = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().write(notFound.toByteArray())
                        socket.getOutputStream().flush()
                        return@use
                    }
                    val queryPart = pathAndQuery.substringAfter('?', "")
                    queryPart.split('&').forEach { pair ->
                        val k = pair.substringBefore('=')
                        val v = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                        if (k == "code") authCode = v
                        if (k == "error") authError = v
                    }

                    val html = if (authError != null) {
                        "<html><body style='background:#0a0a0a;color:#fff;font-family:sans-serif;text-align:center;padding:48px'><h2>Error OAuth: $authError</h2><p><a href='ink://oauth-done' style='color:#fff'>Volver a Ink</a></p></body></html>"
                    } else {
                        "<html><head><meta http-equiv='refresh' content='0;url=ink://oauth-done'/></head><body style='background:#0a0a0a;color:#fff;font-family:sans-serif;text-align:center;padding:48px'><h2>Ink conectado a Google Drive</h2><p><a href='ink://oauth-done' style='color:#fff'>Volver a Ink</a></p></body></html>"
                    }
                    val httpResp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=UTF-8\r\nContent-Length: ${html.toByteArray().size}\r\nConnection: close\r\n\r\n$html"
                    socket.getOutputStream().write(httpResp.toByteArray())
                    socket.getOutputStream().flush()
                }
            }

            if (authError != null) error("OAuth error: $authError")
            val code = authCode ?: error("No se recibió código de autorización")

            val form = FormBody.Builder()
                .add("client_id", clientId)
                .apply { if (clientSecret.isNotBlank()) add("client_secret", clientSecret) }
                .add("code", code)
                .add("code_verifier", verifier)
                .add("grant_type", "authorization_code")
                .add("redirect_uri", redirectUri)
                .build()

            // Give Android a moment to bring Ink back to foreground (via ink://oauth-done)
            // so background network/DNS restrictions lift before exchanging the OAuth code.
            var lastErr: Exception? = null
            for (attempt in 0 until 5) {
                if (attempt > 0) Thread.sleep(700L * attempt) else Thread.sleep(600L)
                try {
                    exchangeToken(form)
                    lastErr = null
                    break
                } catch (e: Exception) {
                    lastErr = e
                }
            }
            if (lastErr != null) throw lastErr
        }
    }.await()

    private fun exchangeToken(form: FormBody) {
        val req = Request.Builder().url(TOKEN_ENDPOINT).post(form).build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Token HTTP ${resp.code}: $body")
            val obj = json.parseToJsonElement(body).jsonObject
            accessToken = obj["access_token"]?.jsonPrimitive?.content.orEmpty()
            val newRefresh = obj["refresh_token"]?.jsonPrimitive?.content.orEmpty()
            if (newRefresh.isNotBlank()) refreshToken = newRefresh
            val expiresIn = obj["expires_in"]?.jsonPrimitive?.content?.toLongOrNull() ?: 3600L
            expiresAt = System.currentTimeMillis() / 1000 + expiresIn - 60
        }
    }

    private fun ensureAccessToken(forceRefresh: Boolean = false): String {
        if (!forceRefresh && accessToken.isNotBlank() && (expiresAt == 0L || System.currentTimeMillis() / 1000 < expiresAt)) {
            return accessToken
        }
        if (refreshToken.isBlank()) {
            if (!forceRefresh && accessToken.isNotBlank()) return accessToken
            error("Sesión de Google Drive expirada. Vuelve a conectar Google Drive.")
        }
        val form = FormBody.Builder()
            .add("client_id", clientId)
            .apply { if (clientSecret.isNotBlank()) add("client_secret", clientSecret) }
            .add("refresh_token", refreshToken)
            .add("grant_type", "refresh_token")
            .build()
        exchangeToken(form)
        return accessToken
    }

    private fun cacheFile(fileId: String, format: String): File {
        val dir = File(context.filesDir, "offline_cache/gdrive").apply { mkdirs() }
        val ext = if (format.isBlank() || format == "image") "img" else format
        return File(dir, "$fileId.$ext")
    }

    fun isCached(fileId: String, format: String): Boolean {
        val f = cacheFile(fileId, format)
        return f.exists() && f.length() > 0L
    }

    suspend fun listFolder(folderId: String = "root"): List<DriveEntry> = withContext(Dispatchers.IO) {
        val token = ensureAccessToken()
        val url = "https://www.googleapis.com/drive/v3/files".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("q", "'$folderId' in parents and trashed = false")
            .addQueryParameter("fields", "files(id,name,mimeType,thumbnailLink,shortcutDetails)")
            .addQueryParameter("pageSize", "500")
            .addQueryParameter("orderBy", "folder,name")
            .addQueryParameter("supportsAllDrives", "true")
            .addQueryParameter("includeItemsFromAllDrives", "true")
            .build()

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Google Drive HTTP ${resp.code}")
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val files = root["files"]?.jsonArray ?: return@withContext emptyList()

            files.mapNotNull { el ->
                val obj = el.jsonObject
                var id = obj["id"]?.jsonPrimitive?.content.orEmpty()
                val name = obj["name"]?.jsonPrimitive?.content.orEmpty()
                var mime = obj["mimeType"]?.jsonPrimitive?.content.orEmpty()
                val thumb = obj["thumbnailLink"]?.jsonPrimitive?.content.orEmpty()

                if (mime == "application/vnd.google-apps.shortcut") {
                    val sd = obj["shortcutDetails"]?.jsonObject
                    id = sd?.get("targetId")?.jsonPrimitive?.content ?: id
                    mime = sd?.get("targetMimeType")?.jsonPrimitive?.content ?: mime
                }

                val isFolder = mime == "application/vnd.google-apps.folder"
                val fmt = when {
                    isFolder -> "folder"
                    localManager.detectFormat(name).isNotBlank() -> localManager.detectFormat(name)
                    mime == "application/pdf" -> "pdf"
                    mime == "application/zip" || mime == "application/x-zip-compressed" || mime == "application/x-cbz" -> "cbz"
                    mime.startsWith("image/") -> "image"
                    else -> ""
                }
                if (!isFolder && fmt.isBlank()) return@mapNotNull null

                DriveEntry(
                    id = id,
                    name = name,
                    mimeType = mime,
                    isFolder = isFolder,
                    format = fmt,
                    isCached = isCached(id, fmt),
                    thumbnailUrl = thumb
                )
            }.sortedWith(
                compareByDescending<DriveEntry> { it.isFolder }
                    .thenBy(LocalLibraryManager.NaturalComparator) { it.name }
            )
        }
    }

    suspend fun isLibraryContainer(folderId: String): Pair<Boolean, List<DriveEntry>> = withContext(Dispatchers.IO) {
        val children = runCatching { listFolder(folderId) }.getOrDefault(emptyList())
        if (children.isEmpty()) return@withContext false to emptyList()
        val subfolders = mutableListOf<DriveEntry>()
        for (ch in children) {
            if (ch.format == "image" || ch.format == "cbz" || ch.format == "zip" || ch.format == "pdf") {
                return@withContext false to children
            }
            if (ch.isFolder) subfolders.add(ch)
        }
        if (subfolders.isEmpty()) return@withContext false to children
        val grandChildren = runCatching { listFolder(subfolders.first().id) }.getOrDefault(emptyList())
        val isContainer = grandChildren.any {
            it.isFolder || it.format == "cbz" || it.format == "zip" || it.format == "pdf"
        }
        isContainer to if (isContainer) subfolders else children
    }

    private val chapterCache = mutableMapOf<String, List<Chapter>>()

    suspend fun collectChapters(
        mangaId: String,
        folderId: String,
        prefix: String = "",
        depth: Int = 0
    ): List<Chapter> = withContext(Dispatchers.IO) {
        if (depth == 0) {
            chapterCache[folderId]?.let { cached ->
                return@withContext cached.map { ch ->
                    if (ch.format != "folder") ch.copy(isOffline = isCached(ch.pathOrId, ch.format)) else ch
                }
            }
        }
        val entries = listFolder(folderId)
        val chapters = mutableListOf<Chapter>()
        val subfolders = mutableListOf<DriveEntry>()
        var imageCount = 0

        for (e in entries) {
            if (e.format == "image") {
                imageCount++
                continue
            }
            val clean = e.name.substringBeforeLast('.')
            val label = if (prefix.isBlank()) clean else "$prefix / $clean"
            if (e.format == "cbz" || e.format == "zip" || e.format == "pdf") {
                chapters.add(
                    Chapter(
                        id = e.id,
                        mangaId = mangaId,
                        title = label,
                        sourceType = "gdrive",
                        sourceId = "gdrive",
                        pathOrId = e.id,
                        format = e.format,
                        isOffline = e.isCached
                    )
                )
            } else if (e.isFolder) {
                subfolders.add(e)
            }
        }

        if (subfolders.isNotEmpty() && depth < 2) {
            val sample = runCatching { listFolder(subfolders.first().id) }.getOrDefault(emptyList())
            val hasNested = sample.any { it.isFolder || it.format == "cbz" || it.format == "zip" || it.format == "pdf" }
            if (!hasNested) {
                subfolders.forEach { sf ->
                    val label = if (prefix.isBlank()) sf.name else "$prefix / ${sf.name}"
                    chapters.add(
                        Chapter(
                            id = sf.id,
                            mangaId = mangaId,
                            title = label,
                            sourceType = "gdrive",
                            sourceId = "gdrive",
                            pathOrId = sf.id,
                            format = "folder"
                        )
                    )
                }
            } else {
                subfolders.forEach { sf ->
                    val label = if (prefix.isBlank()) sf.name else "$prefix / ${sf.name}"
                    val sub = runCatching { collectChapters(mangaId, sf.id, label, depth + 1) }.getOrDefault(emptyList())
                    chapters.addAll(sub)
                }
            }
        }

        if (imageCount > 0) {
            chapters.add(
                0,
                Chapter(
                    id = folderId,
                    mangaId = mangaId,
                    title = prefix.ifBlank { "Capítulo 1" },
                    sourceType = "gdrive",
                    sourceId = "gdrive",
                    pathOrId = folderId,
                    format = "folder",
                    pageCount = imageCount
                )
            )
        }
        val numbered = chapters.mapIndexed { idx, ch -> ch.copy(number = (idx + 1).toDouble()) }
        if (depth == 0) chapterCache[folderId] = numbered
        numbered
    }

    suspend fun downloadToOfflineCache(
        fileId: String,
        format: String,
        onProgress: ((Int) -> Unit)? = null
    ): File = withContext(Dispatchers.IO) {
        val target = cacheFile(fileId, format)
        if (target.exists() && target.length() > 0L) {
            onProgress?.invoke(100)
            return@withContext target
        }

        val token = ensureAccessToken()
        val req = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files/$fileId?alt=media")
            .header("Authorization", "Bearer $token")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Drive download HTTP ${resp.code}")
            val body = resp.body!!
            val total = body.contentLength()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            onProgress?.invoke(1)
            FileOutputStream(tmp).use { out ->
                val buf = ByteArray(16 * 1024)
                var readTotal = 0L
                var lastPct = 1
                val input = body.byteStream()
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    readTotal += n
                    if (onProgress != null && total > 0L) {
                        val pct = ((readTotal * 100L) / total).toInt().coerceIn(1, 100)
                        if (pct - lastPct >= 3 || pct == 100) {
                            lastPct = pct
                            onProgress(pct)
                        }
                    }
                }
            }
            tmp.renameTo(target)
        }
        target
    }

    suspend fun getPages(
        fileId: String,
        format: String,
        onProgress: ((String, Int) -> Unit)? = null
    ): List<PageItem> = withContext(Dispatchers.IO) {
        if (format == "folder") {
            onProgress?.invoke("Listando imágenes de la carpeta...", 10)
            val entries = listFolder(fileId).filter { it.format == "image" }
            return@withContext entries.mapIndexed { idx, e ->
                val pct = 10 + ((idx + 1) * 90 / entries.size.coerceAtLeast(1))
                onProgress?.invoke("Descargando página ${idx + 1}/${entries.size}...", pct)
                val localImg = downloadToOfflineCache(e.id, "image")
                PageItem(idx, localImg.toURI().toString(), e.name)
            }
        }
        if (format == "image") {
            onProgress?.invoke("Descargando imagen...", 40)
            val localImg = downloadToOfflineCache(fileId, "image")
            return@withContext listOf(PageItem(0, localImg.toURI().toString(), "Página 1"))
        }
        onProgress?.invoke("Descargando desde Google Drive...", 5)
        val cached = downloadToOfflineCache(fileId, format) { pct ->
            onProgress?.invoke("Descargando tomo... $pct%", (pct * 75) / 100)
        }
        onProgress?.invoke("Preparando páginas...", 82)
        when (format) {
            "pdf" -> localManager.renderPdfPages(cached)
            "cbz", "zip", "epub", "cbr" -> localManager.extractZipPages(cached)
            else -> listOf(PageItem(0, cached.toURI().toString(), cached.name))
        }
    }

    private suspend fun findSyncFileId(token: String): String = withContext(Dispatchers.IO) {
        val url = "https://www.googleapis.com/drive/v3/files".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("q", "name = '$SYNC_FILE_NAME' and trashed = false")
            .addQueryParameter("fields", "files(id)")
            .addQueryParameter("pageSize", "1")
            .build()
        val req = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext ""
            val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            obj["files"]?.jsonArray?.firstOrNull()?.jsonObject?.get("id")?.jsonPrimitive?.content.orEmpty()
        }
    }

    suspend fun readSyncJson(): String = withContext(Dispatchers.IO) {
        val token = ensureAccessToken()
        val fileId = findSyncFileId(token)
        if (fileId.isBlank()) return@withContext ""
        val req = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files/$fileId?alt=media")
            .header("Authorization", "Bearer $token")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) "" else resp.body?.string().orEmpty()
        }
    }

    suspend fun writeSyncJson(payload: String) = withContext(Dispatchers.IO) {
        val token = ensureAccessToken()
        val fileId = findSyncFileId(token)
        if (fileId.isNotBlank()) {
            val req = Request.Builder()
                .url("https://www.googleapis.com/upload/drive/v3/files/$fileId?uploadType=media")
                .patch(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Drive sync update HTTP ${resp.code}")
            }
            return@withContext
        }
        val boundary = "ink_sync_boundary_7f9a"
        val multipart = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" +
            "{\"name\":\"$SYNC_FILE_NAME\",\"mimeType\":\"application/json\"}\r\n" +
            "--$boundary\r\nContent-Type: application/json\r\n\r\n$payload\r\n--$boundary--"
        val req = Request.Builder()
            .url("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart")
            .post(multipart.toRequestBody("multipart/related; boundary=$boundary".toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Drive sync create HTTP ${resp.code}")
        }
    }
}
