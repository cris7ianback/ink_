package com.ink.reader.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.ink.reader.BuildConfig
import com.ink.reader.R
import com.ink.reader.data.CloudSyncClient
import com.ink.reader.data.SyncSnapshot
import com.ink.reader.data.db.ChapterTrackerEntity
import com.ink.reader.data.db.InkDatabase
import com.ink.reader.data.db.LibraryEntity
import com.ink.reader.data.db.ProgressEntity
import com.ink.reader.data.gdrive.GoogleDriveClient
import com.ink.reader.data.local.LocalLibraryManager
import com.ink.reader.data.model.Chapter
import com.ink.reader.data.model.ChapterUpdate
import com.ink.reader.data.model.CustomSourceConfig
import com.ink.reader.data.model.DriveEntry
import com.ink.reader.data.model.LibraryItem
import com.ink.reader.data.model.MangaSearchResult
import com.ink.reader.data.model.OpdsFeedConfig
import com.ink.reader.data.model.PageItem
import com.ink.reader.data.model.PrefetchStatus
import com.ink.reader.data.model.ReadingMode
import com.ink.reader.data.model.ReadingProgress
import com.ink.reader.data.sources.AnzMangaSource
import com.ink.reader.data.sources.ArchiveComicsSource
import com.ink.reader.data.sources.CustomWebSource
import com.ink.reader.data.sources.MangaDexSource
import com.ink.reader.data.sources.OpdsSource
import com.ink.reader.data.sources.SourceRegistry
import com.ink.reader.ui.reader.ReaderScreen
import com.ink.reader.ui.theme.InkTheme
import com.ink.reader.ui.theme.InkThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.math.roundToInt

private enum class StatusFilter(val label: String) {
    ALL("Todos"),
    READING("Leyendo"),
    UNREAD("Sin leer"),
    DONE("Finalizados")
}

private data class ReadBadge(val label: String, val filter: StatusFilter, val pct: Int)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InkApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val db = remember { InkDatabase.get(context) }
    val localManager = remember { LocalLibraryManager(context) }
    val driveClient = remember { GoogleDriveClient(context, localManager) }
    val cloudSync = remember { CloudSyncClient(context) }
    val customSrcPrefs = remember { context.getSharedPreferences("ink_custom_sources", android.content.Context.MODE_PRIVATE) }
    var customSources by remember {
        val raw = customSrcPrefs.getStringSet("list", emptySet()).orEmpty()
        val parsed = raw.mapNotNull { line ->
            val parts = line.split("||")
            if (parts.size >= 3) CustomSourceConfig(parts[0], parts[1], parts[2]) else null
        }
        mutableStateOf(parsed)
    }

    val anzmanga = remember { AnzMangaSource() }
    val mangadex = remember { MangaDexSource() }
    val archiveComics = remember { ArchiveComicsSource(context, localManager) }
    val registry = remember {
        SourceRegistry().apply {
            if (BuildConfig.INCLUDE_PUBLIC_SOURCES) {
                register(anzmanga)
            }
            register(mangadex)
            register(archiveComics)
            customSources.forEach { register(CustomWebSource(it)) }
        }
    }

    // Priority background offline prefetch queue (1 worker; active manga jumps to front)
    val prefetchLock = remember { Any() }
    val prefetchQueue = remember { ArrayDeque<Chapter>() }
    val prefetchSignal = remember { Channel<Unit>(capacity = Channel.CONFLATED) }
    val prefetchSeen = remember { mutableSetOf<String>() }
    var prefetchStatus by remember { mutableStateOf(PrefetchStatus()) }

    LaunchedEffect(Unit) {
        launch(Dispatchers.IO) {
            while (true) {
                val ch = synchronized(prefetchLock) { prefetchQueue.removeFirstOrNull() }
                if (ch == null) {
                    prefetchStatus = PrefetchStatus()
                    prefetchSignal.receive()
                    continue
                }
                if (ch.sourceType == "gdrive" && ch.format.isNotBlank() && ch.format != "folder") {
                    if (!driveClient.isCached(ch.pathOrId, ch.format)) {
                        runCatching {
                            driveClient.downloadToOfflineCache(ch.pathOrId, ch.format) { pct ->
                                val rem = synchronized(prefetchLock) { prefetchQueue.size + 1 }
                                prefetchStatus = PrefetchStatus(
                                    active = true,
                                    mangaId = ch.mangaId,
                                    current = ch.title,
                                    percent = pct,
                                    remaining = rem
                                )
                            }
                        }
                    }
                }
                val emptyNow = synchronized(prefetchLock) { prefetchQueue.isEmpty() }
                if (emptyNow) {
                    prefetchStatus = PrefetchStatus()
                }
            }
        }
    }

    fun enqueueDrivePrefetch(ch: Chapter, highPriority: Boolean = false) {
        if (ch.sourceType != "gdrive" || ch.format.isBlank() || ch.format == "folder") return
        if (driveClient.isCached(ch.pathOrId, ch.format)) return
        var shouldSignal = false
        synchronized(prefetchLock) {
            if (!prefetchSeen.add(ch.pathOrId)) {
                if (highPriority) {
                    val existing = prefetchQueue.indexOfFirst { it.pathOrId == ch.pathOrId }
                    if (existing > 0) {
                        val item = prefetchQueue.removeAt(existing)
                        prefetchQueue.addFirst(item)
                    }
                }
            } else {
                if (highPriority) prefetchQueue.addFirst(ch) else prefetchQueue.addLast(ch)
                shouldSignal = true
            }
        }
        if (shouldSignal) prefetchSignal.trySend(Unit)
    }

    val uiPrefs = remember { context.getSharedPreferences("ink_ui_prefs", android.content.Context.MODE_PRIVATE) }
    var themeMode by remember {
        val saved = uiPrefs.getString("theme_mode", InkThemeMode.DARK.name).orEmpty()
        mutableStateOf(runCatching { InkThemeMode.valueOf(saved) }.getOrDefault(InkThemeMode.DARK))
    }
    var defaultMode by remember { mutableStateOf(ReadingMode.WEBTOON) }
    var activeTab by remember { mutableIntStateOf(0) }
    var statusFilter by remember { mutableStateOf(StatusFilter.ALL) }

    val libraryEntities by db.libraryDao().observeAll().collectAsState(initial = emptyList())
    val progressEntities by db.progressDao().observeAll().collectAsState(initial = emptyList())
    val updateEntities by db.chapterTrackerDao().observeUpdates().collectAsState(initial = emptyList())

    val library = remember(libraryEntities) { libraryEntities.map { it.toModel() } }
    val latestProgressByManga = remember(progressEntities) {
        progressEntities.groupBy { it.mangaId }.mapValues { it.value.first().toModel() }
    }
    val updatesByManga = remember(updateEntities) {
        updateEntities.associate { it.mangaId to it.toModel() }
    }

    fun readBadgeFor(item: LibraryItem): ReadBadge {
        val prog = latestProgressByManga[item.id]
        if (prog == null || prog.totalPages <= 0) {
            return ReadBadge("Sin leer", StatusFilter.UNREAD, 0)
        }
        val raw = (((prog.pageIndex + 1).toFloat() / prog.totalPages) * 100f).roundToInt()
        val pct = raw.coerceIn(1, 100)
        return if (prog.pageIndex + 1 >= prog.totalPages || pct >= 100) {
            ReadBadge("✓ Finalizado", StatusFilter.DONE, 100)
        } else {
            ReadBadge("$pct%", StatusFilter.READING, pct)
        }
    }

    val filteredLibrary = remember(library, latestProgressByManga, statusFilter) {
        if (statusFilter == StatusFilter.ALL) library
        else library.filter { readBadgeFor(it).filter == statusFilter }
    }
    val continueReading = remember(library, latestProgressByManga) {
        library.filter { readBadgeFor(it).filter == StatusFilter.READING }.take(4)
    }

    // Detail & Reader state
    var selectedManga by remember { mutableStateOf<LibraryItem?>(null) }
    var chapters by remember { mutableStateOf<List<Chapter>>(emptyList()) }
    var chaptersLoading by remember { mutableStateOf(false) }
    var activeReader by remember { mutableStateOf<Pair<LibraryItem, Chapter>?>(null) }
    var readerPages by remember { mutableStateOf<List<PageItem>>(emptyList()) }
    var readerInitialPage by remember { mutableIntStateOf(0) }
    var readerLoading by remember { mutableStateOf(false) }
    var readerLoadingLabel by remember { mutableStateOf("Cargando páginas...") }
    var readerLoadingPercent by remember { mutableIntStateOf(0) }
    var readerError by remember { mutableStateOf<String?>(null) }

    // Explore state
    var selectedSourceId by remember { mutableStateOf(if (BuildConfig.INCLUDE_PUBLIC_SOURCES) "anzmanga" else "mangadex") }
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<MangaSearchResult>>(emptyList()) }
    var sourceVersion by remember { mutableIntStateOf(0) }

    // Drive state
    var driveConnected by remember { mutableStateOf(driveClient.isConnected()) }
    var driveConnecting by remember { mutableStateOf(false) }
    var driveFolderStack by remember {
        mutableStateOf(
            if (driveClient.rootFolderId == "root") listOf("root" to "Mi Unidad")
            else listOf("root" to "Mi Unidad", driveClient.rootFolderId to driveClient.rootFolderName)
        )
    }
    var driveEntries by remember { mutableStateOf<List<DriveEntry>>(emptyList()) }
    var driveLoading by remember { mutableStateOf(false) }
    var driveSelectMode by remember { mutableStateOf(false) }
    var selectedDriveIds by remember { mutableStateOf(setOf<String>()) }
    var driveSecretInput by remember { mutableStateOf(driveClient.clientSecret) }

    // OPDS, Custom Web Source & Cloud Account forms
    var opdsName by remember { mutableStateOf("") }
    var opdsUrl by remember { mutableStateOf("") }
    var customSrcName by remember { mutableStateOf("") }
    var customSrcUrl by remember { mutableStateOf("") }
    var accountEmail by remember { mutableStateOf("") }
    var accountPassword by remember { mutableStateOf("") }
    var signedInEmail by remember { mutableStateOf(if (cloudSync.isSignedIn()) cloudSync.email else "") }
    var cloudSyncing by remember { mutableStateOf(false) }

    fun notify(msg: String) {
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    val coverHttp = remember { OkHttpClient() }
    val coverJson = remember { Json { ignoreUnknownKeys = true } }

    fun fetchAniListCoverUrl(title: String): String {
        val q = title.trim()
        if (q.isBlank()) return ""
        return runCatching {
            val payload = buildJsonObject {
                put("query", "query (\$s: String) { Media(search: \$s, type: MANGA) { coverImage { large } } }")
                putJsonObject("variables") { put("s", q) }
            }.toString()
            val req = Request.Builder()
                .url("https://graphql.anilist.co")
                .post(payload.toRequestBody("application/json".toMediaType()))
                .header("Accept", "application/json")
                .build()
            coverHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use ""
                val root = coverJson.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root["data"]?.jsonObject
                    ?.get("Media")?.jsonObject
                    ?.get("coverImage")?.jsonObject
                    ?.get("large")?.jsonPrimitive?.content.orEmpty()
            }
        }.getOrDefault("")
    }

    fun fetchDriveCoversAndPrefetchAsync(entries: List<DriveEntry>) {
        scope.launch(Dispatchers.IO) {
            for (e in entries) {
                val title = e.name.substringBeforeLast('.')
                val cover = fetchAniListCoverUrl(title)
                    .ifBlank {
                        if (BuildConfig.INCLUDE_PUBLIC_SOURCES) {
                            runCatching { anzmanga.search(title, 1).firstOrNull()?.coverUrl.orEmpty() }.getOrDefault("")
                        } else ""
                    }
                    .ifBlank { e.thumbnailUrl }
                if (cover.isNotBlank()) {
                    db.libraryDao().updateCover("gdrive_${e.id}", cover)
                }
                // Prefetch first chapter/volume in background
                if (e.format == "cbz" || e.format == "zip" || e.format == "pdf") {
                    enqueueDrivePrefetch(
                        Chapter(
                            id = e.id,
                            mangaId = "gdrive_${e.id}",
                            title = title,
                            sourceType = "gdrive",
                            sourceId = "gdrive",
                            pathOrId = e.id,
                            format = e.format
                        )
                    )
                } else if (e.isFolder) {
                    val chs = runCatching { driveClient.collectChapters("gdrive_${e.id}", e.id, title) }
                        .getOrDefault(emptyList())
                    chs.firstOrNull()?.let { enqueueDrivePrefetch(it) }
                }
                delay(550)
            }
        }
    }

    fun checkForNewChapters(silent: Boolean = false) {
        scope.launch(Dispatchers.IO) {
            val all = db.libraryDao().getAll().map { it.toModel() }
            var foundCount = 0
            val now = System.currentTimeMillis()
            for (it in all) {
                if (it.sourceType == "local" || it.sourceType == "gdrive") continue
                val chs = runCatching { registry.get(it.sourceId)?.getChapters(it.pathOrId).orEmpty() }
                    .getOrDefault(emptyList())
                if (chs.isEmpty()) continue
                val latestTitle = chs.last().title
                val prev = db.chapterTrackerDao().getById(it.id)
                if (prev == null) {
                    db.chapterTrackerDao().upsert(
                        ChapterTrackerEntity(it.id, it.title, chs.size, 0, latestTitle, now)
                    )
                } else {
                    val diff = chs.size - prev.knownCount
                    if (diff > 0) {
                        foundCount++
                        db.chapterTrackerDao().upsert(
                            ChapterTrackerEntity(it.id, it.title, chs.size, prev.newCount + diff, latestTitle, now)
                        )
                    }
                }
            }
            if (!silent) {
                notify(if (foundCount > 0) "¡$foundCount manga(s) con capítulos nuevos!" else "Todo al día — sin capítulos nuevos")
            } else if (foundCount > 0) {
                notify("¡$foundCount manga(s) tienen capítulos nuevos!")
            }
        }
    }

    LaunchedEffect(Unit) {
        delay(3000)
        checkForNewChapters(silent = true)
    }

    val localPrefs = remember { context.getSharedPreferences("ink_local", android.content.Context.MODE_PRIVATE) }

    fun saveLocalFolderUri(uriStr: String) {
        val existing = localPrefs.getStringSet("folders", emptySet())?.toMutableSet() ?: mutableSetOf()
        existing.add(uriStr)
        localPrefs.edit().putStringSet("folders", existing).apply()
    }

    // Sync progress bar state
    var syncActive by remember { mutableStateOf(false) }
    var syncDone by remember { mutableStateOf(false) }
    var syncLabel by remember { mutableStateOf("") }
    var syncProgress by remember { mutableStateOf(0f) }

    fun refreshLibrary() {
        if (syncActive) return
        scope.launch(Dispatchers.IO) {
            syncActive = true
            syncDone = false
            syncProgress = 0.1f
            syncLabel = "Escaneando carpetas locales..."

            val beforeIds = db.libraryDao().getAll().map { it.id }.toSet()
            var added = 0
            // 1. Re-scan saved local folders
            val savedFolders = localPrefs.getStringSet("folders", emptySet()).orEmpty()
            for (u in savedFolders) {
                val scanned = runCatching { localManager.scanFolderUri(android.net.Uri.parse(u)) }.getOrDefault(emptyList())
                scanned.forEach { item ->
                    if (item.id !in beforeIds) added++
                    db.libraryDao().upsert(LibraryEntity.fromModel(item))
                }
            }
            syncProgress = 0.45f

            // 2. Re-scan pinned Google Drive folder if connected
            val newDriveEntries = mutableListOf<DriveEntry>()
            if (driveClient.isConnected() && driveClient.rootFolderId != "root") {
                syncLabel = "Sincronizando Google Drive..."
                val entries = runCatching { driveClient.listFolder(driveClient.rootFolderId) }.getOrDefault(emptyList())
                val now = System.currentTimeMillis()
                entries.filter { it.isFolder || it.format == "cbz" || it.format == "zip" || it.format == "pdf" }
                    .forEach { m ->
                        val id = "gdrive_${m.id}"
                        if (id !in beforeIds) {
                            added++
                            db.libraryDao().upsert(
                                LibraryEntity.fromModel(
                                    LibraryItem(
                                        id = id,
                                        title = m.name.substringBeforeLast('.'),
                                        sourceType = "gdrive",
                                        sourceId = "gdrive",
                                        pathOrId = m.id,
                                        format = m.format,
                                        addedAt = now
                                    )
                                )
                            )
                            newDriveEntries.add(m)
                        }
                    }
            }
            syncProgress = 0.75f

            // 3. Backfill missing covers for Drive items
            val allAfter = db.libraryDao().getAll().map { it.toModel() }
            val missingCovers = allAfter.filter { it.sourceType == "gdrive" && it.coverUrl.isBlank() }
                .map { DriveEntry(it.pathOrId, it.title, "", it.format == "folder", it.format, false) }
            val toFetch = (newDriveEntries + missingCovers).distinctBy { it.id }
            if (toFetch.isNotEmpty()) {
                syncLabel = "Buscando ${toFetch.size} portada(s) HD..."
                fetchDriveCoversAndPrefetchAsync(toFetch)
            }

            syncProgress = 1f
            syncDone = true
            syncLabel = if (added > 0) "✓ Sincronizado · +$added manga(s) nuevo(s)" else "✓ Sincronizado · Todo al día"
            delay(3200)
            syncActive = false
            syncDone = false
        }
    }

    suspend fun applyMergedSnapshot(merged: SyncSnapshot) {
        val existingIds = db.libraryDao().getAll().map { it.id }.toSet()
        for (item in merged.library) {
            if (item.sourceType == "local") continue
            if (!existingIds.contains(item.id) || item.coverUrl.isNotBlank()) {
                db.libraryDao().upsert(LibraryEntity.fromModel(item))
            }
        }
        for ((mangaId, rp) in merged.progress) {
            val lp = latestProgressByManga[mangaId]
            if (lp == null || cloudSync.normalizeEpochSec(rp.updatedAt) > cloudSync.normalizeEpochSec(lp.updatedAt)) {
                db.progressDao().upsert(ProgressEntity.fromModel(rp))
            }
        }
        if (merged.gdriveRootFolderId.isNotBlank() && merged.gdriveRootFolderId != "root" && driveClient.rootFolderId == "root") {
            driveClient.rootFolderId = merged.gdriveRootFolderId
            driveClient.rootFolderName = merged.gdriveRootFolderName.ifBlank { "Mangas" }
        }
    }

    fun syncCloudNow(silent: Boolean = false) {
        val hasDrive = driveClient.isConnected()
        val hasAccount = cloudSync.isSignedIn()
        if (!hasDrive && !hasAccount) {
            if (!silent) notify("Conecta Google Drive o inicia sesión en tu Cuenta Ink primero")
            return
        }
        scope.launch {
            cloudSyncing = true
            runCatching {
                val localLib = db.libraryDao().getAll().map { it.toModel() }.filter { it.sourceType != "local" }
                var snap = SyncSnapshot(
                    version = 1,
                    updatedAt = System.currentTimeMillis() / 1000L,
                    gdriveRootFolderId = driveClient.rootFolderId,
                    gdriveRootFolderName = driveClient.rootFolderName,
                    library = localLib,
                    progress = latestProgressByManga
                )
                if (hasDrive) {
                    val remoteRaw = runCatching { driveClient.readSyncJson() }.getOrDefault("")
                    val remoteSnap = cloudSync.parseSnapshot(remoteRaw)
                    snap = cloudSync.mergeSnapshots(snap, remoteSnap)
                    runCatching { driveClient.writeSyncJson(cloudSync.toJsonString(snap)) }
                    cloudSync.markSynced()
                    applyMergedSnapshot(snap)
                }
                if (hasAccount) {
                    val merged = cloudSync.syncWithSupabase(snap)
                    if (merged != null) {
                        applyMergedSnapshot(merged)
                    }
                }
                if (!silent) notify("✓ Biblioteca y progreso sincronizados")
            }.onFailure { err ->
                if (!silent) notify("Sync: ${err.message}")
            }
            cloudSyncing = false
        }
    }

    LaunchedEffect(Unit) {
        if (driveClient.isConnected() && driveClient.rootFolderId != "root") {
            refreshLibrary()
        }
        if (driveClient.isConnected() || cloudSync.isSignedIn()) {
            syncCloudNow(silent = true)
        }
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            saveLocalFolderUri(uri.toString())
            scope.launch {
                val scanned = localManager.scanFolderUri(uri)
                scanned.forEach { db.libraryDao().upsert(LibraryEntity.fromModel(it)) }
                notify("${scanned.size} título(s) agregados desde carpeta local")
            }
        }
    }

    fun openManga(item: LibraryItem) {
        selectedManga = item
        chapters = emptyList()
        chaptersLoading = true
        scope.launch {
            if (updatesByManga.containsKey(item.id)) {
                db.chapterTrackerDao().clearNew(item.id)
            }
            val result = runCatching {
                when (item.sourceType) {
                    "local" -> localManager.listChapters(item)
                    "gdrive" -> {
                        if (item.format == "folder") {
                            driveClient.collectChapters(item.id, item.pathOrId)
                        } else {
                            listOf(
                                Chapter(
                                    id = item.pathOrId,
                                    mangaId = item.id,
                                    title = item.title,
                                    sourceType = "gdrive",
                                    sourceId = "gdrive",
                                    pathOrId = item.pathOrId,
                                    format = item.format,
                                    isOffline = driveClient.isCached(item.pathOrId, item.format)
                                )
                            )
                        }
                    }
                    else -> registry.get(item.sourceId)?.getChapters(item.pathOrId).orEmpty()
                }
            }
            result.onSuccess { loaded ->
                chapters = loaded
                if (item.sourceType == "gdrive") {
                    loaded.take(2).reversed().forEach { enqueueDrivePrefetch(it, highPriority = true) }
                }
            }.onFailure { err ->
                notify("Error cargando capítulos: ${err.message}")
            }
            chaptersLoading = false
        }
    }

    fun openChapter(manga: LibraryItem, chapter: Chapter) {
        activeReader = manga to chapter
        readerLoading = true
        readerLoadingLabel = "Cargando páginas..."
        readerLoadingPercent = 5
        readerError = null
        readerPages = emptyList()
        scope.launch {
            val saved = db.progressDao().getChapterProgress(manga.id, chapter.id)
            readerInitialPage = saved?.pageIndex ?: 0
            val result = runCatching {
                when (chapter.sourceType) {
                    "local" -> localManager.getPages(chapter.pathOrId, chapter.format)
                    "gdrive" -> driveClient.getPages(chapter.pathOrId, chapter.format) { lbl, pct ->
                        readerLoadingLabel = lbl
                        readerLoadingPercent = pct
                    }
                    else -> registry.get(chapter.sourceId)?.getPages(chapter.pathOrId).orEmpty()
                }
            }
            result.onSuccess {
                readerPages = it
                // Turbo prefetch: download the NEXT chapter in background while user reads current one
                if (chapter.sourceType == "gdrive") {
                    val idx = chapters.indexOfFirst { c -> c.id == chapter.id }
                    if (idx >= 0 && idx < chapters.lastIndex) {
                        enqueueDrivePrefetch(chapters[idx + 1], highPriority = true)
                    }
                }
            }
                .onFailure { readerError = it.message ?: "Error cargando páginas" }
            readerLoading = false
        }
    }

    fun addDriveEntrySmart(entry: DriveEntry) {
        scope.launch {
            if (entry.isFolder) {
                val (isContainer, mangas) = driveClient.isLibraryContainer(entry.id)
                if (isContainer && mangas.isNotEmpty()) {
                    db.libraryDao().deleteById("gdrive_${entry.id}")
                    val now = System.currentTimeMillis()
                    mangas.forEach { m ->
                        db.libraryDao().upsert(
                            LibraryEntity.fromModel(
                                LibraryItem(
                                    id = "gdrive_${m.id}",
                                    title = m.name.substringBeforeLast('.'),
                                    sourceType = "gdrive",
                                    sourceId = "gdrive",
                                    pathOrId = m.id,
                                    format = m.format,
                                    addedAt = now
                                )
                            )
                        )
                    }
                    notify("${mangas.size} mangas agregados — descargando portadas en 2º plano")
                    fetchDriveCoversAndPrefetchAsync(mangas)
                    return@launch
                }
            }
            val title = entry.name.substringBeforeLast('.')
            db.libraryDao().upsert(
                LibraryEntity.fromModel(
                    LibraryItem(
                        id = "gdrive_${entry.id}",
                        title = title,
                        sourceType = "gdrive",
                        sourceId = "gdrive",
                        pathOrId = entry.id,
                        format = entry.format,
                        coverUrl = entry.thumbnailUrl
                    )
                )
            )
            notify("\"$title\" agregado a Biblioteca")
            fetchDriveCoversAndPrefetchAsync(listOf(entry))
        }
    }

    InkTheme(themeMode = themeMode) {
        // Native Android back gesture / button handling
        BackHandler(
            enabled = activeReader != null ||
                selectedManga != null ||
                (activeTab == 2 && driveFolderStack.size > 1) ||
                activeTab != 0
        ) {
            when {
                activeReader != null -> activeReader = null
                selectedManga != null -> selectedManga = null
                activeTab == 2 && driveFolderStack.size > 1 -> {
                    driveFolderStack = driveFolderStack.dropLast(1)
                    scope.launch {
                        driveEntries = runCatching {
                            driveClient.listFolder(driveFolderStack.last().first)
                        }.getOrDefault(emptyList())
                    }
                }
                activeTab != 0 -> activeTab = 0
            }
        }

        val currentReader = activeReader
        if (currentReader != null) {
            val chIdx = chapters.indexOfFirst { it.id == currentReader.second.id }
            val nextCh = if (chIdx >= 0 && chIdx < chapters.lastIndex) chapters[chIdx + 1] else null
            ReaderScreen(
                manga = currentReader.first,
                chapter = currentReader.second,
                pages = readerPages,
                initialPage = readerInitialPage,
                initialMode = defaultMode,
                loading = readerLoading,
                loadingLabel = readerLoadingLabel,
                loadingPercent = readerLoadingPercent,
                error = readerError,
                onRetry = { openChapter(currentReader.first, currentReader.second) },
                nextChapterTitle = nextCh?.title,
                onNextChapter = nextCh?.let { target -> { openChapter(currentReader.first, target) } },
                onSaveProgress = { pageIdx, total, mode ->
                    scope.launch {
                        val now = System.currentTimeMillis()
                        db.progressDao().upsert(
                            ProgressEntity.fromModel(
                                ReadingProgress(
                                    mangaId = currentReader.first.id,
                                    chapterId = currentReader.second.id,
                                    chapterTitle = currentReader.second.title,
                                    pageIndex = pageIdx,
                                    totalPages = total,
                                    readingMode = mode,
                                    updatedAt = now
                                )
                            )
                        )
                        db.libraryDao().touchLastRead(currentReader.first.id, now)
                    }
                },
                onBack = {
                    activeReader = null
                    syncCloudNow(silent = true)
                }
            )
            return@InkTheme
        }

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_ink_logo),
                                contentDescription = "Ink",
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            )
                            Text("Ink", fontWeight = FontWeight.Bold)
                        }
                    },
                    actions = {
                        if (activeTab == 0) {
                            IconButton(onClick = { refreshLibrary() }) {
                                Icon(Icons.Default.Refresh, contentDescription = "Actualizar biblioteca")
                            }
                            IconButton(onClick = { checkForNewChapters(silent = false) }) {
                                Icon(Icons.Default.Notifications, contentDescription = "Buscar nuevos capítulos")
                            }
                            IconButton(onClick = { folderPicker.launch(null) }) {
                                Icon(Icons.Default.FolderOpen, contentDescription = "Añadir carpeta local")
                            }
                        }
                    }
                )
            },
            bottomBar = {
                Column {
                    if (prefetchStatus.active) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "↓ Caché offline: ${prefetchStatus.current} · ${prefetchStatus.percent}%",
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                            )
                        }
                    }
                    NavigationBar {
                        NavigationBarItem(
                            selected = activeTab == 0,
                            onClick = { activeTab = 0 },
                            icon = { Icon(Icons.Default.LibraryBooks, contentDescription = null) },
                            label = { Text("Biblioteca") }
                        )
                        NavigationBarItem(
                            selected = activeTab == 1,
                            onClick = { activeTab = 1 },
                            icon = { Icon(Icons.Default.Explore, contentDescription = null) },
                            label = { Text("Explorar") }
                        )
                        NavigationBarItem(
                            selected = activeTab == 2,
                            onClick = {
                                activeTab = 2
                                if (driveConnected && driveEntries.isEmpty()) {
                                    scope.launch {
                                        driveEntries = runCatching {
                                            driveClient.listFolder(driveFolderStack.last().first)
                                        }.getOrDefault(emptyList())
                                    }
                                }
                            },
                            icon = { Icon(Icons.Default.Cloud, contentDescription = null) },
                            label = { Text("Drive") }
                        )
                        NavigationBarItem(
                            selected = activeTab == 3,
                            onClick = { activeTab = 3 },
                            icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                            label = { Text("Ajustes") }
                        )
                    }
                }
            }
        ) { padding ->
            Box(modifier = Modifier.padding(padding).fillMaxSize()) {
                when (activeTab) {
                    // ---------- BIBLIOTECA ----------
                    0 -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            if (syncActive) {
                                Surface(
                                    color = if (syncDone) Color(0x2222C55E) else MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 6.dp)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            syncLabel,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (syncDone) Color(0xFF22C55E) else MaterialTheme.colorScheme.onSurface
                                        )
                                        LinearProgressIndicator(
                                            progress = { syncProgress },
                                            color = if (syncDone) Color(0xFF22C55E) else MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                StatusFilter.entries.forEach { f ->
                                    FilterChip(
                                        selected = statusFilter == f,
                                        onClick = { statusFilter = f },
                                        label = { Text(f.label) }
                                    )
                                }
                            }

                            val finishedChapters = remember(progressEntities) {
                                progressEntities.count { it.totalPages > 0 && it.pageIndex + 1 >= it.totalPages }
                            }
                            val finishedMangas = remember(library, latestProgressByManga) {
                                library.count { readBadgeFor(it).filter == StatusFilter.DONE }
                            }
                            val streakDays = remember(progressEntities) {
                                val days = progressEntities
                                    .map { (if (it.updatedAt > 10_000_000_000L) it.updatedAt else it.updatedAt * 1000L) / 86_400_000L }
                                    .distinct()
                                    .sortedDescending()
                                if (days.isEmpty()) 0 else {
                                    val today = System.currentTimeMillis() / 86_400_000L
                                    var streak = 0
                                    var expected = if (days.first() >= today - 1L) days.first() else -1L
                                    for (d in days) {
                                        if (d == expected) {
                                            streak++
                                            expected--
                                        } else break
                                    }
                                    streak
                                }
                            }

                            if (progressEntities.isNotEmpty() && statusFilter == StatusFilter.ALL) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("🔥 Racha: $streakDays día(s)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                        Text("$finishedChapters cap. leídos · $finishedMangas finalizados", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }

                            if (continueReading.isNotEmpty() && statusFilter == StatusFilter.ALL) {
                                val hero = continueReading.first()
                                val heroBadge = readBadgeFor(hero)
                                val heroProg = latestProgressByManga[hero.id]
                                Card(
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 6.dp)
                                        .height(126.dp)
                                        .clickable { openManga(hero) }
                                ) {
                                    Box(modifier = Modifier.fillMaxSize()) {
                                        if (hero.coverUrl.isNotBlank()) {
                                            AsyncImage(
                                                model = hero.coverUrl,
                                                contentDescription = null,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize().blur(18.dp)
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(
                                                    Brush.horizontalGradient(
                                                        listOf(Color(0xE60A0A0A), Color(0xB30A0A0A))
                                                    )
                                                )
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxSize().padding(12.dp),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .width(68.dp)
                                                    .fillMaxSize()
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                            ) {
                                                if (hero.coverUrl.isNotBlank()) {
                                                    AsyncImage(
                                                        model = hero.coverUrl,
                                                        contentDescription = hero.title,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier.fillMaxSize()
                                                    )
                                                }
                                            }
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Text("SEGUIR LEYENDO", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color(0xFFB3B3B3))
                                                Text(hero.title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(
                                                    heroProg?.chapterTitle ?: hero.sourceType,
                                                    fontSize = 11.sp,
                                                    color = Color(0xFFD4D4D4),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                LinearProgressIndicator(
                                                    progress = { heroBadge.pct / 100f },
                                                    color = Color.White,
                                                    trackColor = Color(0x44FFFFFF),
                                                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp)
                                                )
                                            }
                                            Button(onClick = { openManga(hero) }) {
                                                Text("▶")
                                            }
                                        }
                                    }
                                }
                                Text(
                                    "CONTINUAR LEYENDO",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 14.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    continueReading.forEach { item ->
                                        val b = readBadgeFor(item)
                                        Card(
                                            shape = RoundedCornerShape(14.dp),
                                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                            modifier = Modifier
                                                .width(220.dp)
                                                .clickable { openManga(item) }
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(8.dp),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .width(42.dp)
                                                        .height(60.dp)
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                                ) {
                                                    if (item.coverUrl.isNotBlank()) {
                                                        AsyncImage(
                                                            model = item.coverUrl,
                                                            contentDescription = item.title,
                                                            contentScale = ContentScale.Crop,
                                                            modifier = Modifier.fillMaxSize()
                                                        )
                                                    }
                                                }
                                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    Text(item.title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text(b.label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                    LinearProgressIndicator(
                                                        progress = { b.pct / 100f },
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (filteredLibrary.isEmpty()) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                        modifier = Modifier.padding(24.dp)
                                    ) {
                                        Text("Sin mangas aquí", style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            if (BuildConfig.INCLUDE_PUBLIC_SOURCES)
                                                "Agrega una carpeta local, conecta Google Drive o explora AnzManga y MangaDex."
                                            else
                                                "Agrega una carpeta local (.cbz, .zip, .pdf, imágenes), conecta Google Drive o añade un servidor OPDS.",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Button(onClick = { folderPicker.launch(null) }) {
                                            Text("Seleccionar carpeta local")
                                        }
                                    }
                                }
                            } else {
                                LazyVerticalGrid(
                                    columns = GridCells.Adaptive(124.dp),
                                    contentPadding = PaddingValues(14.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    items(filteredLibrary, key = { it.id }) { item ->
                                        val badge = readBadgeFor(item)
                                        val upd = updatesByManga[item.id]
                                        Column(
                                            modifier = Modifier.clickable { openManga(item) },
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Card(
                                                shape = RoundedCornerShape(14.dp),
                                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                                            ) {
                                                Box(
                                                    modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    if (item.coverUrl.isNotBlank()) {
                                                        AsyncImage(
                                                            model = item.coverUrl,
                                                            contentDescription = item.title,
                                                            contentScale = ContentScale.Crop,
                                                            modifier = Modifier.fillMaxSize()
                                                        )
                                                    } else {
                                                        Text(
                                                            item.format.uppercase(),
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            fontSize = 11.sp
                                                        )
                                                    }

                                                    // Source badge (top-left)
                                                    Surface(
                                                        shape = RoundedCornerShape(999.dp),
                                                        color = Color(0xCC0A0A0A),
                                                        modifier = Modifier.align(Alignment.TopStart).padding(6.dp)
                                                    ) {
                                                        Text(
                                                            item.sourceType.uppercase(),
                                                            color = Color.White,
                                                            fontSize = 9.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }

                                                    // Status badge (top-right)
                                                    Surface(
                                                        shape = RoundedCornerShape(999.dp),
                                                        color = if (badge.filter == StatusFilter.DONE) Color(0xE622C55E) else Color(0xCC0A0A0A),
                                                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                                                    ) {
                                                        Text(
                                                            badge.label,
                                                            color = if (badge.filter == StatusFilter.DONE) Color(0xFF052E16) else Color.White,
                                                            fontSize = 9.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }

                                                    // New chapter badge (bottom-left)
                                                    if (upd != null && upd.newCount > 0) {
                                                        Surface(
                                                            shape = RoundedCornerShape(999.dp),
                                                            color = Color(0xFF2563EB),
                                                            modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)
                                                        ) {
                                                            Text(
                                                                "+${upd.newCount} NUEVO",
                                                                color = Color.White,
                                                                fontSize = 9.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    }

                                                    val isDownloadingCard = prefetchStatus.active && prefetchStatus.mangaId == item.id
                                                    if (isDownloadingCard) {
                                                        Surface(
                                                            shape = RoundedCornerShape(999.dp),
                                                            color = Color(0xEB2563EB),
                                                            modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp)
                                                        ) {
                                                            Text(
                                                                "↓ ${prefetchStatus.percent}%",
                                                                color = Color.White,
                                                                fontSize = 9.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                        LinearProgressIndicator(
                                                            progress = { prefetchStatus.percent / 100f },
                                                            color = Color(0xFF3B82F6),
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .align(Alignment.BottomCenter)
                                                        )
                                                    } else if (badge.pct > 0) {
                                                        LinearProgressIndicator(
                                                            progress = { badge.pct / 100f },
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .align(Alignment.BottomCenter)
                                                        )
                                                    }
                                                }
                                            }
                                            Text(
                                                item.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // ---------- FUENTES / OPDS ----------
                    1 -> {
                        val allSources = remember(sourceVersion) { registry.list() }
                        if (allSources.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.padding(24.dp)
                                ) {
                                    Text("Catálogos OPDS", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                    Text(
                                        "Conecta tu servidor propio de Komga, Kavita o Calibre-Web desde Ajustes para explorar tu biblioteca remota.",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Button(onClick = { activeTab = 3 }) {
                                        Text("Añadir servidor OPDS")
                                    }
                                }
                            }
                        } else {
                            LaunchedEffect(selectedSourceId, sourceVersion) {
                                val effectiveId = selectedSourceId.ifBlank { allSources.first().id }
                                selectedSourceId = effectiveId
                                searchResults = runCatching {
                                    registry.get(effectiveId)?.search(searchQuery).orEmpty()
                                }.getOrDefault(emptyList())
                            }
                            Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    allSources.forEach { src ->
                                        FilterChip(
                                            selected = selectedSourceId == src.id,
                                            onClick = { selectedSourceId = src.id },
                                            label = { Text(src.name) }
                                        )
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        placeholder = { Text("Buscar en catálogo...") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Button(onClick = {
                                        scope.launch {
                                            searchResults = runCatching {
                                                registry.get(selectedSourceId)?.search(searchQuery).orEmpty()
                                            }.getOrDefault(emptyList())
                                        }
                                    }) {
                                        Text("Buscar")
                                    }
                                }
                                LazyVerticalGrid(
                                    columns = GridCells.Adaptive(124.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    items(searchResults, key = { "${it.sourceId}_${it.id}" }) { res ->
                                        Column(
                                            modifier = Modifier.clickable {
                                                openManga(
                                                    LibraryItem(
                                                        id = "${res.sourceId}_${res.id}",
                                                        title = res.title,
                                                        sourceType = res.sourceType,
                                                        sourceId = res.sourceId,
                                                        pathOrId = res.id,
                                                        format = "remote",
                                                        coverUrl = res.coverUrl,
                                                        description = res.description,
                                                        author = res.author
                                                    )
                                                )
                                            },
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(2f / 3f)
                                                    .clip(RoundedCornerShape(14.dp))
                                                    .background(MaterialTheme.colorScheme.surface)
                                            ) {
                                                AsyncImage(
                                                    model = res.coverUrl,
                                                    contentDescription = res.title,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            }
                                            Text(res.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // ---------- GOOGLE DRIVE (Grilla visual 2:3 + 1-click OAuth) ----------
                    2 -> {
                        LaunchedEffect(driveConnected, driveFolderStack) {
                            if (driveConnected) {
                                driveLoading = true
                                driveEntries = emptyList()
                                runCatching { driveClient.listFolder(driveFolderStack.last().first) }
                                    .onSuccess { driveEntries = it }
                                    .onFailure { notify("Drive: ${it.message}") }
                                driveLoading = false
                            }
                        }
                        Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (!driveConnected) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(14.dp),
                                        modifier = Modifier.padding(24.dp)
                                    ) {
                                        Text("Conecta tu Google Drive", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                        Text(
                                            "Inicia sesión con tu cuenta de Google, importa tu carpeta de mangas y lee con caché offline automático.",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Button(
                                            enabled = !driveConnecting,
                                            onClick = {
                                                driveConnecting = true
                                                scope.launch {
                                                    runCatching { driveClient.authorizeWithBrowser() }
                                                        .onSuccess {
                                                            driveConnected = true
                                                            driveEntries = runCatching {
                                                                driveClient.listFolder(driveFolderStack.last().first)
                                                            }.getOrDefault(emptyList())
                                                            notify("Google Drive conectado")
                                                        }
                                                        .onFailure { notify(it.message ?: "Error OAuth") }
                                                    driveConnecting = false
                                                }
                                            }
                                        ) {
                                            Text(if (driveConnecting) "Esperando permiso..." else "Conectar con Google Drive")
                                        }
                                    }
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (driveFolderStack.size > 1) {
                                        OutlinedButton(onClick = {
                                            driveFolderStack = driveFolderStack.dropLast(1)
                                            scope.launch {
                                                driveEntries = runCatching {
                                                    driveClient.listFolder(driveFolderStack.last().first)
                                                }.getOrDefault(emptyList())
                                            }
                                        }) { Text("← Subir") }
                                    }
                                    Text(driveFolderStack.last().second, fontWeight = FontWeight.SemiBold)
                                    val driveImgCount = driveEntries.count { it.format == "image" }
                                    if (driveImgCount > 0) {
                                        Button(onClick = {
                                            val curr = driveFolderStack.last()
                                            val item = LibraryItem(
                                                id = "gdrive_${curr.first}",
                                                title = curr.second,
                                                sourceType = "gdrive",
                                                sourceId = "gdrive",
                                                pathOrId = curr.first,
                                                format = "folder"
                                            )
                                            val ch = Chapter(
                                                id = curr.first,
                                                mangaId = item.id,
                                                title = curr.second,
                                                sourceType = "gdrive",
                                                sourceId = "gdrive",
                                                pathOrId = curr.first,
                                                format = "folder",
                                                pageCount = driveImgCount
                                            )
                                            chapters = listOf(ch)
                                            openChapter(item, ch)
                                        }) { Text("▶ Leer ($driveImgCount)") }
                                    }
                                    if (driveEntries.isNotEmpty() && driveImgCount == 0) {
                                        if (!driveSelectMode) {
                                            Button(onClick = {
                                                driveSelectMode = true
                                                selectedDriveIds = emptySet()
                                            }) { Text("☑ Elegir") }
                                        } else {
                                            val allSelected = selectedDriveIds.size == driveEntries.size
                                            OutlinedButton(onClick = {
                                                selectedDriveIds = if (allSelected) emptySet() else driveEntries.map { it.id }.toSet()
                                            }) { Text(if (allSelected) "☐ Quitar" else "☑ Todas") }
                                            Button(
                                                enabled = selectedDriveIds.isNotEmpty(),
                                                onClick = {
                                                    val chosen = driveEntries.filter { it.id in selectedDriveIds }
                                                    chosen.forEach { addDriveEntrySmart(it) }
                                                    driveSelectMode = false
                                                    selectedDriveIds = emptySet()
                                                }
                                            ) { Text("+ Importar (${selectedDriveIds.size})") }
                                            OutlinedButton(onClick = {
                                                driveSelectMode = false
                                                selectedDriveIds = emptySet()
                                            }) { Text("✕") }
                                        }
                                    }
                                    if (driveFolderStack.last().first != "root") {
                                        Button(onClick = {
                                            val curr = driveFolderStack.last()
                                            driveClient.rootFolderId = curr.first
                                            driveClient.rootFolderName = curr.second
                                            scope.launch {
                                                syncActive = true
                                                syncDone = false
                                                syncProgress = 0.1f
                                                syncLabel = "Importando \"${curr.second}\"..."
                                                db.libraryDao().deleteById("gdrive_${curr.first}")
                                                val toImport = driveEntries.filter {
                                                    it.isFolder || it.format == "cbz" || it.format == "zip" || it.format == "pdf"
                                                }
                                                val now = System.currentTimeMillis()
                                                toImport.forEachIndexed { idx, m ->
                                                    db.libraryDao().upsert(
                                                        LibraryEntity.fromModel(
                                                            LibraryItem(
                                                                id = "gdrive_${m.id}",
                                                                title = m.name.substringBeforeLast('.'),
                                                                sourceType = "gdrive",
                                                                sourceId = "gdrive",
                                                                pathOrId = m.id,
                                                                format = m.format,
                                                                addedAt = now
                                                            )
                                                        )
                                                    )
                                                    syncProgress = 0.15f + 0.85f * ((idx + 1).toFloat() / toImport.size.coerceAtLeast(1))
                                                    syncLabel = "Importando (${idx + 1}/${toImport.size}): ${m.name.substringBeforeLast('.')}"
                                                }
                                                activeTab = 0
                                                syncProgress = 1f
                                                syncDone = true
                                                syncLabel = "✓ ${toImport.size} manga(s) importados de \"${curr.second}\""
                                                fetchDriveCoversAndPrefetchAsync(toImport)
                                                delay(3000)
                                                syncActive = false
                                                syncDone = false
                                            }
                                        }) { Text("✓ Usar como Biblioteca") }
                                    }
                                    OutlinedButton(onClick = {
                                        driveClient.disconnect()
                                        driveConnected = false
                                        driveEntries = emptyList()
                                    }) { Text("Salir") }
                                }

                                if (driveLoading) {
                                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            CircularProgressIndicator()
                                            Text("Cargando carpeta de Google Drive...", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                } else if (driveEntries.isEmpty()) {
                                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text("Carpeta vacía o sin archivos compatibles", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                } else {
                                LazyVerticalGrid(
                                    columns = GridCells.Adaptive(124.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    items(driveEntries, key = { it.id }) { entry ->
                                        val isSelected = entry.id in selectedDriveIds
                                        Column(
                                            modifier = Modifier.clickable {
                                                if (driveSelectMode) {
                                                    selectedDriveIds = if (isSelected) selectedDriveIds - entry.id else selectedDriveIds + entry.id
                                                    return@clickable
                                                }
                                                if (entry.isFolder) {
                                                    driveFolderStack = driveFolderStack + (entry.id to entry.name)
                                                    scope.launch {
                                                        driveEntries = runCatching {
                                                            driveClient.listFolder(entry.id)
                                                        }.getOrDefault(emptyList())
                                                    }
                                                } else {
                                                    openManga(
                                                        LibraryItem(
                                                            id = "gdrive_${entry.id}",
                                                            title = entry.name.substringBeforeLast('.'),
                                                            sourceType = "gdrive",
                                                            sourceId = "gdrive",
                                                            pathOrId = entry.id,
                                                            format = entry.format,
                                                            coverUrl = entry.thumbnailUrl
                                                        )
                                                    )
                                                }
                                            },
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Card(
                                                shape = RoundedCornerShape(14.dp),
                                                colors = CardDefaults.cardColors(
                                                    containerColor = if (isSelected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface
                                                )
                                            ) {
                                                Box(
                                                    modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    if (entry.thumbnailUrl.isNotBlank()) {
                                                        AsyncImage(
                                                            model = entry.thumbnailUrl,
                                                            contentDescription = entry.name,
                                                            contentScale = ContentScale.Crop,
                                                            modifier = Modifier.fillMaxSize()
                                                        )
                                                    } else {
                                                        Text(
                                                            if (entry.isFolder) "CARPETA" else entry.format.uppercase(),
                                                            fontSize = 11.sp,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                    if (driveSelectMode) {
                                                        Surface(
                                                            shape = RoundedCornerShape(999.dp),
                                                            color = if (isSelected) Color.White else Color(0xAA0A0A0A),
                                                            modifier = Modifier
                                                                .align(Alignment.TopEnd)
                                                                .padding(6.dp)
                                                        ) {
                                                            Text(
                                                                if (isSelected) "✓" else "○",
                                                                color = if (isSelected) Color.Black else Color.White,
                                                                fontSize = 12.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    } else {
                                                        Surface(
                                                            shape = RoundedCornerShape(999.dp),
                                                            color = Color(0xCC0A0A0A),
                                                            modifier = Modifier
                                                                .align(Alignment.BottomEnd)
                                                                .padding(6.dp)
                                                                .clickable { addDriveEntrySmart(entry) }
                                                        ) {
                                                            Text(
                                                                "+ Bib",
                                                                color = Color.White,
                                                                fontSize = 10.sp,
                                                                fontWeight = FontWeight.SemiBold,
                                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                            Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                                }
                            }
                        }
                    }

                    // ---------- AJUSTES ----------
                    3 -> {
                        LazyColumn(
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Tema de la aplicación", style = MaterialTheme.typography.titleSmall)
                                    Row(
                                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        InkThemeMode.entries.forEach { tm ->
                                            FilterChip(
                                                selected = themeMode == tm,
                                                onClick = {
                                                    themeMode = tm
                                                    uiPrefs.edit().putString("theme_mode", tm.name).apply()
                                                },
                                                label = { Text(tm.label) }
                                            )
                                        }
                                    }
                                }
                            }
                            item {
                                Text("Cuenta Ink & Sincronización", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Sincroniza biblioteca y progreso con iPhone, Android y Windows vía Google Drive (ink-sync.json) y/o Cuenta Ink.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = { syncCloudNow(silent = false) },
                                    enabled = !cloudSyncing,
                                    modifier = Modifier.padding(top = 8.dp)
                                ) {
                                    Text(if (cloudSyncing) "Sincronizando..." else "↻ Sincronizar ahora")
                                }
                                if (signedInEmail.isNotBlank()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("Sesión: $signedInEmail", style = MaterialTheme.typography.bodyMedium)
                                        TextButton(onClick = {
                                            cloudSync.signOut()
                                            signedInEmail = ""
                                            notify("Sesión de Cuenta Ink cerrada")
                                        }) { Text("Salir") }
                                    }
                                } else {
                                    OutlinedTextField(
                                        value = accountEmail,
                                        onValueChange = { accountEmail = it },
                                        placeholder = { Text("Correo electrónico") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                                    )
                                    OutlinedTextField(
                                        value = accountPassword,
                                        onValueChange = { accountPassword = it },
                                        placeholder = { Text("Contraseña (mín. 6 caracteres)") },
                                        visualTransformation = PasswordVisualTransformation(),
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.padding(top = 8.dp)
                                    ) {
                                        Button(onClick = {
                                            if (accountEmail.isBlank() || accountPassword.length < 6) {
                                                notify("Ingresa correo y contraseña (mín. 6 caracteres)")
                                            } else {
                                                scope.launch {
                                                    runCatching { cloudSync.signIn(accountEmail, accountPassword) }
                                                        .onSuccess {
                                                            signedInEmail = cloudSync.email
                                                            accountPassword = ""
                                                            notify("Sesión iniciada — sincronizando...")
                                                            syncCloudNow(silent = false)
                                                        }
                                                        .onFailure { notify(it.message ?: "Error al iniciar sesión") }
                                                }
                                            }
                                        }) { Text("Iniciar sesión") }
                                        OutlinedButton(onClick = {
                                            if (accountEmail.isBlank() || accountPassword.length < 6) {
                                                notify("Ingresa correo y contraseña (mín. 6 caracteres)")
                                            } else {
                                                scope.launch {
                                                    runCatching { cloudSync.signUp(accountEmail, accountPassword) }
                                                        .onSuccess { needsConfirm ->
                                                            accountPassword = ""
                                                            if (needsConfirm) {
                                                                notify("Cuenta creada. Confirma tu correo para iniciar sesión.")
                                                            } else {
                                                                signedInEmail = cloudSync.email
                                                                notify("Cuenta Ink creada — sincronizando...")
                                                                syncCloudNow(silent = false)
                                                            }
                                                        }
                                                        .onFailure { notify(it.message ?: "Error al crear cuenta") }
                                                }
                                            }
                                        }) { Text("Crear cuenta") }
                                    }
                                    TextButton(
                                        onClick = {
                                            if (accountEmail.isBlank()) {
                                                notify("Escribe tu correo electrónico arriba primero")
                                            } else {
                                                scope.launch {
                                                    runCatching { cloudSync.sendPasswordReset(accountEmail) }
                                                        .onSuccess { notify("Te enviamos un correo para restablecer tu contraseña") }
                                                        .onFailure { notify(it.message ?: "Error al enviar correo") }
                                                }
                                            }
                                        },
                                        modifier = Modifier.padding(top = 4.dp)
                                    ) { Text("¿Olvidaste tu contraseña?") }
                                }
                            }
                            item {
                                Text("Google Drive Client Secret (OAuth)", style = MaterialTheme.typography.titleSmall)
                                OutlinedTextField(
                                    value = driveSecretInput,
                                    onValueChange = { driveSecretInput = it },
                                    placeholder = { Text("GOCSPX-...") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                                )
                                Button(
                                    onClick = {
                                        driveClient.clientSecret = driveSecretInput
                                        notify("Client Secret guardado")
                                    },
                                    modifier = Modifier.padding(top = 8.dp)
                                ) { Text("Guardar secreto") }
                            }
                            item {
                                Text("Añadir fuente web de mangas", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Compatible con sitios como anzmangashd.com, MyMangaReader y Madara.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedTextField(
                                    value = customSrcName,
                                    onValueChange = { customSrcName = it },
                                    placeholder = { Text("Nombre (ej. AnzMangasHD)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                                )
                                OutlinedTextField(
                                    value = customSrcUrl,
                                    onValueChange = { customSrcUrl = it },
                                    placeholder = { Text("https://www.anzmangashd.com/") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                                )
                                Button(
                                    onClick = {
                                        if (customSrcName.isNotBlank() && customSrcUrl.isNotBlank()) {
                                            val cfg = CustomSourceConfig(
                                                id = System.currentTimeMillis().toString(),
                                                name = customSrcName.trim(),
                                                baseUrl = customSrcUrl.trim()
                                            )
                                            val updated = customSources + cfg
                                            customSources = updated
                                            customSrcPrefs.edit()
                                                .putStringSet("list", updated.map { "${it.id}||${it.name}||${it.baseUrl}" }.toSet())
                                                .apply()
                                            registry.register(CustomWebSource(cfg))
                                            selectedSourceId = "web_${cfg.id}"
                                            customSrcName = ""
                                            customSrcUrl = ""
                                            sourceVersion++
                                            notify("Fuente \"${cfg.name}\" añadida")
                                        }
                                    },
                                    modifier = Modifier.padding(top = 8.dp)
                                ) { Text("+ Añadir fuente web") }
                                customSources.forEach { cs ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("${cs.name} (${cs.baseUrl})", modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                                        OutlinedButton(onClick = {
                                            val updated = customSources.filterNot { it.id == cs.id }
                                            customSources = updated
                                            customSrcPrefs.edit()
                                                .putStringSet("list", updated.map { "${it.id}||${it.name}||${it.baseUrl}" }.toSet())
                                                .apply()
                                            registry.unregister("web_${cs.id}")
                                            sourceVersion++
                                            notify("Fuente eliminada")
                                        }) { Text("Quitar") }
                                    }
                                }
                            }
                            item {
                                Text("Añadir servidor OPDS", style = MaterialTheme.typography.titleSmall)
                                OutlinedTextField(
                                    value = opdsName,
                                    onValueChange = { opdsName = it },
                                    placeholder = { Text("Nombre (Komga / Kavita)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                                )
                                OutlinedTextField(
                                    value = opdsUrl,
                                    onValueChange = { opdsUrl = it },
                                    placeholder = { Text("https://.../opds/v1.2/catalog") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                                )
                                Button(
                                    onClick = {
                                        if (opdsName.isNotBlank() && opdsUrl.isNotBlank()) {
                                            val cfg = OpdsFeedConfig(
                                                id = System.currentTimeMillis().toString(),
                                                name = opdsName.trim(),
                                                url = opdsUrl.trim()
                                            )
                                            registry.register(OpdsSource(cfg, context, localManager))
                                            selectedSourceId = "opds_${cfg.id}"
                                            opdsName = ""
                                            opdsUrl = ""
                                            sourceVersion++
                                            notify("Servidor OPDS añadido")
                                        }
                                    },
                                    modifier = Modifier.padding(top = 8.dp)
                                ) { Text("Añadir OPDS") }
                            }
                        }
                    }
                }
            }
        }

        // ---------- DETAIL SHEET ----------
        val mangaDetail = selectedManga
        if (mangaDetail != null) {
            ModalBottomSheet(onDismissRequest = { selectedManga = null }) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(onClick = { selectedManga = null }) {
                            Text("← Atrás")
                        }
                    }
                    Text(mangaDetail.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (chapters.isNotEmpty()) {
                            Button(onClick = {
                                val lastProg = latestProgressByManga[mangaDetail.id]
                                val target = chapters.find { it.id == lastProg?.chapterId } ?: chapters.first()
                                selectedManga = null
                                openChapter(mangaDetail, target)
                            }) { Text(if (latestProgressByManga.containsKey(mangaDetail.id)) "Continuar" else "Leer") }
                        }
                        OutlinedButton(onClick = {
                            scope.launch {
                                db.libraryDao().upsert(LibraryEntity.fromModel(mangaDetail))
                                notify("Guardado en biblioteca")
                            }
                        }) { Text("+ Biblioteca") }
                        OutlinedButton(onClick = {
                            scope.launch {
                                val lastCh = chapters.lastOrNull()
                                val now = System.currentTimeMillis()
                                db.progressDao().upsert(
                                    ProgressEntity.fromModel(
                                        ReadingProgress(
                                            mangaId = mangaDetail.id,
                                            chapterId = lastCh?.id ?: mangaDetail.id,
                                            chapterTitle = lastCh?.title ?: mangaDetail.title,
                                            pageIndex = (lastCh?.pageCount ?: 1).coerceAtLeast(1) - 1,
                                            totalPages = (lastCh?.pageCount ?: 1).coerceAtLeast(1),
                                            readingMode = defaultMode,
                                            updatedAt = now
                                        )
                                    )
                                )
                                notify("Marcado como finalizado")
                            }
                        }) { Text("✓ Finalizado") }
                    }
                    if (chaptersLoading) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp))
                            Text(
                                "  Cargando capítulos...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else if (chapters.isEmpty()) {
                        Text(
                            "No se encontraron capítulos legibles.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 16.dp)
                        )
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(chapters, key = { it.id }) { ch ->
                            val chProg = progressEntities.firstOrNull { it.mangaId == mangaDetail.id && it.chapterId == ch.id }
                            val chDone = chProg != null && chProg.totalPages > 0 && chProg.pageIndex + 1 >= chProg.totalPages
                            val chPct = if (chProg != null && chProg.totalPages > 0 && !chDone) {
                                (((chProg.pageIndex + 1).toFloat() / chProg.totalPages) * 100f).roundToInt().coerceIn(1, 99)
                            } else 0
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    selectedManga = null
                                    openChapter(mangaDetail, ch)
                                }
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(ch.title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (chDone) {
                                        Text("✓ Leído", fontSize = 11.sp, color = Color(0xFF22C55E), fontWeight = FontWeight.Bold)
                                    } else if (chPct > 0) {
                                        Text("$chPct%", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (ch.isOffline) {
                                        Text("OFFLINE", fontSize = 10.sp, color = Color(0xFF22C55E), fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
