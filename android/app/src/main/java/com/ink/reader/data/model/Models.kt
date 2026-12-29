package com.ink.reader.data.model

enum class ReadingMode(val label: String) {
    WEBTOON("Cascada"),
    RTL("RTL"),
    LTR("LTR")
}

enum class ZoomMode(val label: String) {
    FIT_WIDTH("Ancho"),
    FIT_HEIGHT("Alto"),
    ORIGINAL("1:1")
}

data class LibraryItem(
    val id: String,
    val title: String,
    val sourceType: String, // "local", "gdrive", "anzmanga", "mangadex", "opds"
    val sourceId: String,
    val pathOrId: String,
    val format: String,     // "folder", "cbz", "zip", "pdf", "remote"
    val coverUrl: String = "",
    val description: String = "",
    val author: String = "",
    val addedAt: Long = System.currentTimeMillis(),
    val lastReadAt: Long = 0L
)

data class Chapter(
    val id: String,
    val mangaId: String,
    val title: String,
    val number: Double = 1.0,
    val language: String = "",
    val sourceType: String,
    val sourceId: String,
    val pathOrId: String,
    val format: String,
    val pageCount: Int = 0,
    val isOffline: Boolean = false
)

data class PageItem(
    val index: Int,
    val uriOrUrl: String,
    val name: String = ""
)

data class ReadingProgress(
    val mangaId: String,
    val chapterId: String,
    val chapterTitle: String,
    val pageIndex: Int,
    val totalPages: Int,
    val readingMode: ReadingMode = ReadingMode.WEBTOON,
    val updatedAt: Long = System.currentTimeMillis()
)

data class ChapterUpdate(
    val mangaId: String,
    val mangaTitle: String,
    val knownCount: Int,
    val newCount: Int,
    val latestChapter: String,
    val checkedAt: Long
)

data class SourceInfo(
    val id: String,
    val name: String,
    val type: String, // "anzmanga", "mangadex", "opds"
    val description: String
)

data class MangaSearchResult(
    val id: String,
    val sourceId: String,
    val sourceType: String,
    val title: String,
    val description: String = "",
    val coverUrl: String = "",
    val author: String = "",
    val status: String = ""
)

data class DriveEntry(
    val id: String,
    val name: String,
    val mimeType: String,
    val isFolder: Boolean,
    val format: String,
    val isCached: Boolean,
    val thumbnailUrl: String = ""
)

data class OpdsFeedConfig(
    val id: String,
    val name: String,
    val url: String,
    val username: String = "",
    val password: String = ""
)

data class CustomSourceConfig(
    val id: String,
    val name: String,
    val baseUrl: String
)

data class PrefetchStatus(
    val active: Boolean = false,
    val mangaId: String = "",
    val current: String = "",
    val percent: Int = 0,
    val remaining: Int = 0
)
