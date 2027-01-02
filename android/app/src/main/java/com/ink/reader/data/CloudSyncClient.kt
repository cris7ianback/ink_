package com.ink.reader.data

import android.content.Context
import com.ink.reader.data.model.LibraryItem
import com.ink.reader.data.model.ReadingMode
import com.ink.reader.data.model.ReadingProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant
import java.util.concurrent.TimeUnit

data class SyncSnapshot(
    val version: Int = 1,
    val updatedAt: Long = System.currentTimeMillis() / 1000L,
    val gdriveRootFolderId: String = "root",
    val gdriveRootFolderName: String = "Mi Unidad",
    val library: List<LibraryItem> = emptyList(),
    val progress: Map<String, ReadingProgress> = emptyMap()
)

class CloudSyncClient(context: Context) {
    private val prefs = context.getSharedPreferences("ink_cloud_sync", Context.MODE_PRIVATE)
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        private const val SUPABASE_URL = "https://vbtgedixzoxatxzolhfw.supabase.co"
        private const val SUPABASE_ANON_KEY = "sb_publishable_lDOytNfGGzmWPF2gUFszQg_Dwxu_CPL"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    var accessToken: String
        get() = prefs.getString("access_token", "").orEmpty()
        private set(value) = prefs.edit().putString("access_token", value).apply()

    private var refreshToken: String
        get() = prefs.getString("refresh_token", "").orEmpty()
        set(value) = prefs.edit().putString("refresh_token", value).apply()

    private var expiresAt: Long
        get() = prefs.getLong("expires_at", 0L)
        set(value) = prefs.edit().putLong("expires_at", value).apply()

    var userId: String
        get() = prefs.getString("user_id", "").orEmpty()
        private set(value) = prefs.edit().putString("user_id", value).apply()

    var email: String
        get() = prefs.getString("email", "").orEmpty()
        private set(value) = prefs.edit().putString("email", value).apply()

    var lastSyncAt: Long
        get() = prefs.getLong("last_sync_at", 0L)
        private set(value) = prefs.edit().putLong("last_sync_at", value).apply()

    fun isSignedIn(): Boolean = userId.isNotBlank() && (accessToken.isNotBlank() || refreshToken.isNotBlank())

    fun signOut() {
        prefs.edit().remove("access_token").remove("refresh_token").remove("expires_at")
            .remove("user_id").remove("email").apply()
    }

    suspend fun sendPasswordReset(userEmail: String) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("email", userEmail.trim())
            put("redirect_to", "https://cris7ianback.github.io/ink_/")
        }.toString().toRequestBody(JSON_MEDIA)
        val req = Request.Builder()
            .url("$SUPABASE_URL/auth/v1/recover?redirect_to=https%3A%2F%2Fcris7ianback.github.io%2Fink_%2F")
            .post(body)
            .header("apikey", SUPABASE_ANON_KEY)
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val raw = resp.body?.string().orEmpty()
                val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                val msg = obj?.get("msg")?.jsonPrimitive?.contentOrNull
                    ?: obj?.get("error_description")?.jsonPrimitive?.contentOrNull
                    ?: "Error al enviar correo (${resp.code})"
                error(msg)
            }
        }
    }

    suspend fun signIn(userEmail: String, password: String) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("email", userEmail.trim())
            put("password", password)
        }.toString().toRequestBody(JSON_MEDIA)
        val req = Request.Builder()
            .url("$SUPABASE_URL/auth/v1/token?grant_type=password")
            .post(body)
            .header("apikey", SUPABASE_ANON_KEY)
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            if (!resp.isSuccessful || obj == null || obj["access_token"] == null) {
                val msg = obj?.get("error_description")?.jsonPrimitive?.contentOrNull
                    ?: obj?.get("msg")?.jsonPrimitive?.contentOrNull
                    ?: "Correo o contraseña incorrectos"
                error(msg)
            }
            saveSessionFromAuthJson(obj, userEmail.trim())
        }
    }

    suspend fun signUp(userEmail: String, password: String): Boolean = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("email", userEmail.trim())
            put("password", password)
        }.toString().toRequestBody(JSON_MEDIA)
        val req = Request.Builder()
            .url("$SUPABASE_URL/auth/v1/signup")
            .post(body)
            .header("apikey", SUPABASE_ANON_KEY)
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            if (!resp.isSuccessful || obj == null) {
                val msg = obj?.get("msg")?.jsonPrimitive?.contentOrNull
                    ?: obj?.get("error_description")?.jsonPrimitive?.contentOrNull
                    ?: "Error al crear cuenta (${resp.code})"
                error(msg)
            }
            if (obj["access_token"] != null) {
                saveSessionFromAuthJson(obj, userEmail.trim())
                false // no email confirmation needed
            } else {
                true // email confirmation required
            }
        }
    }

    private fun saveSessionFromAuthJson(obj: JsonObject, fallbackEmail: String) {
        val now = System.currentTimeMillis() / 1000L
        accessToken = obj["access_token"]?.jsonPrimitive?.contentOrNull.orEmpty()
        refreshToken = obj["refresh_token"]?.jsonPrimitive?.contentOrNull ?: refreshToken
        val expIn = obj["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600L
        expiresAt = now + expIn
        val userObj = obj["user"]?.jsonObject
        userId = userObj?.get("id")?.jsonPrimitive?.contentOrNull ?: userId
        email = userObj?.get("email")?.jsonPrimitive?.contentOrNull ?: fallbackEmail
    }

    private suspend fun ensureValidToken(): String? = withContext(Dispatchers.IO) {
        if (!isSignedIn()) return@withContext null
        val now = System.currentTimeMillis() / 1000L
        if (accessToken.isNotBlank() && expiresAt > now + 60L) return@withContext accessToken
        if (refreshToken.isBlank()) {
            signOut()
            return@withContext null
        }
        val body = buildJsonObject { put("refresh_token", refreshToken) }.toString().toRequestBody(JSON_MEDIA)
        val req = Request.Builder()
            .url("$SUPABASE_URL/auth/v1/token?grant_type=refresh_token")
            .post(body)
            .header("apikey", SUPABASE_ANON_KEY)
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                signOut()
                return@withContext null
            }
            val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            saveSessionFromAuthJson(obj, email)
            accessToken
        }
    }

    fun normalizeEpochSec(ts: Long): Long = if (ts > 10_000_000_000L) ts / 1000L else ts

    fun mergeSnapshots(local: SyncSnapshot, remote: SyncSnapshot?): SyncSnapshot {
        if (remote == null) return local
        val libMap = LinkedHashMap<String, LibraryItem>()
        remote.library.filter { it.sourceType != "local" }.forEach { libMap[it.id] = it }
        local.library.filter { it.sourceType != "local" }.forEach { item ->
            val prev = libMap[item.id]
            if (prev == null) {
                libMap[item.id] = item
            } else {
                libMap[item.id] = item.copy(
                    coverUrl = item.coverUrl.ifBlank { prev.coverUrl },
                    lastReadAt = maxOf(normalizeEpochSec(item.lastReadAt), normalizeEpochSec(prev.lastReadAt)),
                    addedAt = minOf(normalizeEpochSec(item.addedAt), normalizeEpochSec(prev.addedAt))
                )
            }
        }

        val mergedProg = LinkedHashMap<String, ReadingProgress>(remote.progress)
        for ((mangaId, lp) in local.progress) {
            val rp = mergedProg[mangaId]
            if (rp == null || normalizeEpochSec(lp.updatedAt) >= normalizeEpochSec(rp.updatedAt)) {
                mergedProg[mangaId] = lp.copy(updatedAt = normalizeEpochSec(lp.updatedAt))
            }
        }

        val localRoot = local.gdriveRootFolderId.takeIf { it.isNotBlank() && it != "root" }
        val remoteRoot = remote.gdriveRootFolderId.takeIf { it.isNotBlank() && it != "root" }

        return SyncSnapshot(
            version = 1,
            updatedAt = System.currentTimeMillis() / 1000L,
            gdriveRootFolderId = localRoot ?: remoteRoot ?: "root",
            gdriveRootFolderName = when {
                localRoot != null -> local.gdriveRootFolderName.ifBlank { "Mangas" }
                remoteRoot != null -> remote.gdriveRootFolderName.ifBlank { "Mangas" }
                else -> "Mi Unidad"
            },
            library = libMap.values.toList(),
            progress = mergedProg
        )
    }

    fun toJsonString(snap: SyncSnapshot): String {
        val obj = buildJsonObject {
            put("version", snap.version)
            put("updatedAt", normalizeEpochSec(snap.updatedAt))
            put("gdriveRootFolderId", snap.gdriveRootFolderId)
            put("gdriveRootFolderName", snap.gdriveRootFolderName)
            put("library", buildJsonArray {
                snap.library.filter { it.sourceType != "local" }.forEach { it ->
                    add(buildJsonObject {
                        put("id", it.id)
                        put("title", it.title)
                        put("sourceType", it.sourceType)
                        put("sourceId", it.sourceId)
                        put("pathOrId", it.pathOrId)
                        put("format", it.format)
                        put("coverUrl", it.coverUrl)
                        put("description", it.description)
                        put("author", it.author)
                        put("addedAt", normalizeEpochSec(it.addedAt))
                        put("lastReadAt", normalizeEpochSec(it.lastReadAt))
                    })
                }
            })
            put("progress", buildJsonObject {
                snap.progress.forEach { (mangaId, p) ->
                    put(mangaId, buildJsonObject {
                        put("mangaId", p.mangaId)
                        put("chapterId", p.chapterId)
                        put("chapterTitle", p.chapterTitle)
                        put("pageIndex", p.pageIndex)
                        put("totalPages", p.totalPages)
                        put("readingMode", p.readingMode.name.lowercase())
                        put("updatedAt", normalizeEpochSec(p.updatedAt))
                    })
                }
            })
        }
        return obj.toString()
    }

    fun parseSnapshot(raw: String): SyncSnapshot? {
        if (raw.isBlank() || !raw.trimStart().startsWith("{")) return null
        return runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            val lib = obj["library"]?.jsonArray?.mapNotNull { el ->
                val o = el.jsonObject
                val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                LibraryItem(
                    id = id,
                    title = o["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    sourceType = o["sourceType"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    sourceId = o["sourceId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    pathOrId = o["pathOrId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    format = o["format"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    coverUrl = o["coverUrl"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    description = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    author = o["author"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    addedAt = o["addedAt"]?.jsonPrimitive?.longOrNull ?: (System.currentTimeMillis() / 1000L),
                    lastReadAt = o["lastReadAt"]?.jsonPrimitive?.longOrNull ?: 0L
                )
            }.orEmpty()
            val prog = LinkedHashMap<String, ReadingProgress>()
            obj["progress"]?.jsonObject?.forEach { (k, v) ->
                val o = v.jsonObject
                val modeStr = o["readingMode"]?.jsonPrimitive?.contentOrNull.orEmpty().uppercase()
                val mode = runCatching { ReadingMode.valueOf(modeStr) }.getOrDefault(ReadingMode.WEBTOON)
                prog[k] = ReadingProgress(
                    mangaId = o["mangaId"]?.jsonPrimitive?.contentOrNull ?: k,
                    chapterId = o["chapterId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    chapterTitle = o["chapterTitle"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    pageIndex = o["pageIndex"]?.jsonPrimitive?.intOrNull ?: 0,
                    totalPages = o["totalPages"]?.jsonPrimitive?.intOrNull ?: 1,
                    readingMode = mode,
                    updatedAt = o["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L
                )
            }
            SyncSnapshot(
                version = obj["version"]?.jsonPrimitive?.intOrNull ?: 1,
                updatedAt = obj["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                gdriveRootFolderId = obj["gdriveRootFolderId"]?.jsonPrimitive?.contentOrNull ?: "root",
                gdriveRootFolderName = obj["gdriveRootFolderName"]?.jsonPrimitive?.contentOrNull ?: "Mi Unidad",
                library = lib,
                progress = prog
            )
        }.getOrNull()
    }

    suspend fun syncWithSupabase(local: SyncSnapshot): SyncSnapshot? = withContext(Dispatchers.IO) {
        val token = ensureValidToken() ?: return@withContext null
        val getReq = Request.Builder()
            .url("$SUPABASE_URL/rest/v1/ink_sync_states?user_id=eq.$userId&select=payload")
            .header("apikey", SUPABASE_ANON_KEY)
            .header("Authorization", "Bearer $token")
            .build()
        val remote = client.newCall(getReq).execute().use { resp ->
            if (!resp.isSuccessful) null
            else {
                val arr = runCatching { json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray }.getOrNull()
                val payloadEl = arr?.firstOrNull()?.jsonObject?.get("payload")
                payloadEl?.toString()?.let { parseSnapshot(it) }
            }
        }
        val merged = mergeSnapshots(local, remote)
        val mergedJson = json.parseToJsonElement(toJsonString(merged))
        val upsertBody = buildJsonObject {
            put("user_id", userId)
            put("payload", mergedJson)
            put("updated_at", Instant.now().toString())
        }.toString().toRequestBody(JSON_MEDIA)

        val postReq = Request.Builder()
            .url("$SUPABASE_URL/rest/v1/ink_sync_states?on_conflict=user_id")
            .post(upsertBody)
            .header("apikey", SUPABASE_ANON_KEY)
            .header("Authorization", "Bearer $token")
            .header("Prefer", "resolution=merge-duplicates,return=minimal")
            .build()
        client.newCall(postReq).execute().use { resp ->
            if (!resp.isSuccessful) error("Supabase sync HTTP ${resp.code}")
        }
        lastSyncAt = System.currentTimeMillis() / 1000L
        merged
    }

    fun markSynced() {
        lastSyncAt = System.currentTimeMillis() / 1000L
    }
}
