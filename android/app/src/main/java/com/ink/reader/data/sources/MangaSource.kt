package com.ink.reader.data.sources

import android.content.Context
import android.util.Xml
import com.ink.reader.data.local.LocalLibraryManager
import com.ink.reader.data.model.Chapter
import com.ink.reader.data.model.CustomSourceConfig
import com.ink.reader.data.model.MangaSearchResult
import com.ink.reader.data.model.OpdsFeedConfig
import com.ink.reader.data.model.PageItem
import com.ink.reader.data.model.SourceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Modular interface for external manga sources.
 * Plugging in a new site only requires implementing MangaSource and registering it in SourceRegistry.
 */
interface MangaSource {
    val info: SourceInfo
    suspend fun search(query: String, page: Int = 1): List<MangaSearchResult>
    suspend fun getChapters(mangaId: String): List<Chapter>
    suspend fun getPages(chapterId: String): List<PageItem>
}

class SourceRegistry {
    private val map = linkedMapOf<String, MangaSource>()

    fun register(source: MangaSource) {
        map[source.info.id] = source
    }

    fun unregister(id: String) {
        map.remove(id)
    }

    fun get(id: String): MangaSource? = map[id]

    fun list(): List<SourceInfo> = map.values.map { it.info }
}

class AnzMangaSource : MangaSource {

    private val baseUrl = "https://www.anzmanga25.com"
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    private val homeMangaRegex = Regex("""href="https://www\.anzmanga25\.com/manga/([a-zA-Z0-9\-_]+)"[^>]*>\s*([^<]{2,90})""")
    private val pageImgRegex = Regex("""class=["'][^"']*img-responsive[^"']*["'][^>]*data-src\s*=\s*['"]\s*(https?://[^'"]+?)\s*['"]""")

    override val info = SourceInfo(
        id = "anzmanga",
        name = "AnzManga",
        type = "anzmanga",
        description = "AnzManga (Español) — catálogo y estrenos diarios"
    )

    private fun fetchText(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "InkMangaReader/0.1")
            .header("Referer", "$baseUrl/")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("AnzManga HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    override suspend fun search(query: String, page: Int): List<MangaSearchResult> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isBlank()) {
            val html = fetchText(baseUrl)
            val seen = mutableSetOf<String>()
            val out = mutableListOf<MangaSearchResult>()
            homeMangaRegex.findAll(html).forEach { m ->
                val slug = m.groupValues[1].trim()
                val title = m.groupValues[2].trim()
                if (slug.isNotBlank() && title.isNotBlank() && seen.add(slug)) {
                    out.add(
                        MangaSearchResult(
                            id = slug,
                            sourceId = info.id,
                            sourceType = "anzmanga",
                            title = title,
                            coverUrl = "$baseUrl/uploads/manga/$slug/cover/cover_250x350.jpg",
                            status = "ES"
                        )
                    )
                }
            }
            return@withContext out.take(30)
        }

        val searchUrl = "$baseUrl/search".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("query", q)
            .build()
            .toString()
        val body = fetchText(searchUrl)
        val root = json.parseToJsonElement(body).jsonObject
        val suggestions = root["suggestions"]?.jsonArray ?: return@withContext emptyList()
        suggestions.mapNotNull { el ->
            val obj = el.jsonObject
            val slug = obj["data"]?.jsonPrimitive?.content?.trim().orEmpty()
            val title = obj["value"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (slug.isBlank()) return@mapNotNull null
            MangaSearchResult(
                id = slug,
                sourceId = info.id,
                sourceType = "anzmanga",
                title = title,
                coverUrl = "$baseUrl/uploads/manga/$slug/cover/cover_250x350.jpg",
                status = "ES"
            )
        }
    }

    override suspend fun getChapters(mangaId: String): List<Chapter> = withContext(Dispatchers.IO) {
        val html = fetchText("$baseUrl/manga/$mangaId")
        val re = Regex("""href="(https?://[^"]+/manga/${Regex.escape(mangaId)}/([^"/#?]+))"""")
        val seen = mutableSetOf<String>()
        val chapters = mutableListOf<Chapter>()
        re.findAll(html).forEach { m ->
            val chUrl = m.groupValues[1]
            val slug = m.groupValues[2].trim()
            if (slug.isNotBlank() && seen.add(slug)) {
                val num = slug.replace("-", ".").toDoubleOrNull() ?: 0.0
                chapters.add(
                    Chapter(
                        id = chUrl,
                        mangaId = mangaId,
                        title = "Capítulo $slug",
                        number = num,
                        language = "es",
                        sourceType = "anzmanga",
                        sourceId = info.id,
                        pathOrId = chUrl,
                        format = "remote"
                    )
                )
            }
        }
        chapters.sortedWith(compareBy<Chapter> { it.number }.thenBy(LocalLibraryManager.NaturalComparator) { it.title })
    }

    override suspend fun getPages(chapterId: String): List<PageItem> = withContext(Dispatchers.IO) {
        val url = if (chapterId.startsWith("http")) chapterId else "$baseUrl/${chapterId.trimStart('/')}"
        val html = fetchText(url)
        pageImgRegex.findAll(html)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotBlank() }
            .mapIndexed { idx, imgUrl -> PageItem(idx, imgUrl, "Página ${idx + 1}") }
            .toList()
    }
}

class MangaDexSource(
    private val languages: List<String> = listOf("es", "es-la", "en")
) : MangaSource {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val proxyBase = "https://fulpzrwmgszryheihmdf.supabase.co/functions/v1/ink-source-proxy"

    override val info = SourceInfo(
        id = "mangadex",
        name = "MangaDex",
        type = "mangadex",
        description = "API oficial v5 de MangaDex (con respaldo anti-bloqueo)"
    )

    private fun pickLang(obj: JsonObject?): String {
        if (obj == null) return ""
        for (l in languages + listOf("en", "es", "es-la", "ja-ro")) {
            val v = obj[l]?.jsonPrimitive?.content
            if (!v.isNullOrBlank()) return v
        }
        return obj.values.firstOrNull()?.jsonPrimitive?.content ?: ""
    }

    private fun searchViaProxy(query: String, page: Int): List<MangaSearchResult> {
        val url = proxyBase.toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("action", "mangadex-search")
            .addQueryParameter("q", query.trim())
            .addQueryParameter("page", page.toString())
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Origin", "https://cris7ianback.github.io")
            .header("User-Agent", "InkMangaReader/1.1")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("MangaDex proxy HTTP ${resp.code}")
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val items = root["items"]?.jsonArray ?: return emptyList()
            return items.map { el ->
                val o = el.jsonObject
                MangaSearchResult(
                    id = o["id"]?.jsonPrimitive?.content.orEmpty(),
                    sourceId = info.id,
                    sourceType = "mangadex",
                    title = o["title"]?.jsonPrimitive?.content.orEmpty(),
                    description = o["description"]?.jsonPrimitive?.content.orEmpty(),
                    coverUrl = o["coverUrl"]?.jsonPrimitive?.content.orEmpty(),
                    author = o["author"]?.jsonPrimitive?.content.orEmpty(),
                    status = o["status"]?.jsonPrimitive?.content.orEmpty()
                )
            }
        }
    }

    override suspend fun search(query: String, page: Int): List<MangaSearchResult> = withContext(Dispatchers.IO) {
        runCatching {
            val urlBuilder = "https://api.mangadex.org/manga".toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("limit", "24")
                .addQueryParameter("offset", ((page - 1).coerceAtLeast(0) * 24).toString())
                .addQueryParameter("includes[]", "cover_art")
                .addQueryParameter("includes[]", "author")
                .addQueryParameter("contentRating[]", "safe")
                .addQueryParameter("contentRating[]", "suggestive")

            if (query.isNotBlank()) {
                urlBuilder.addQueryParameter("title", query)
                urlBuilder.addQueryParameter("order[relevance]", "desc")
            } else {
                urlBuilder.addQueryParameter("order[followedCount]", "desc")
            }

            val req = Request.Builder()
                .url(urlBuilder.build())
                .header("User-Agent", "InkMangaReader/1.1")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("MangaDex HTTP ${resp.code}")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val data = root["data"]?.jsonArray ?: return@use emptyList()

                data.map { el ->
                    val obj = el.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.content.orEmpty()
                    val attrs = obj["attributes"]?.jsonObject
                    val title = pickLang(attrs?.get("title")?.jsonObject)
                    val desc = pickLang(attrs?.get("description")?.jsonObject)
                    val status = attrs?.get("status")?.jsonPrimitive?.content.orEmpty()

                    var coverUrl = ""
                    var author = ""
                    obj["relationships"]?.jsonArray?.forEach { relEl ->
                        val rel = relEl.jsonObject
                        val type = rel["type"]?.jsonPrimitive?.content
                        val relAttrs = rel["attributes"]?.jsonObject
                        if (type == "cover_art") {
                            val fileName = relAttrs?.get("fileName")?.jsonPrimitive?.content
                            if (!fileName.isNullOrBlank()) {
                                coverUrl = "https://uploads.mangadex.org/covers/$id/$fileName.256.jpg"
                            }
                        } else if (type == "author" && author.isBlank()) {
                            author = relAttrs?.get("name")?.jsonPrimitive?.content.orEmpty()
                        }
                    }

                    MangaSearchResult(
                        id = id,
                        sourceId = info.id,
                        sourceType = "mangadex",
                        title = title,
                        description = desc,
                        coverUrl = coverUrl,
                        author = author,
                        status = status
                    )
                }
            }
        }.getOrElse { searchViaProxy(query, page) }
    }

    private fun getChaptersViaProxy(mangaId: String): List<Chapter> {
        val url = proxyBase.toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("action", "mangadex-chapters")
            .addQueryParameter("mangaId", mangaId)
            .addQueryParameter("langs", languages.joinToString(","))
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Origin", "https://cris7ianback.github.io")
            .header("User-Agent", "InkMangaReader/1.1")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("MangaDex proxy HTTP ${resp.code}")
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val arr = root["chapters"]?.jsonArray ?: return emptyList()
            return arr.map { el ->
                val o = el.jsonObject
                val id = o["id"]?.jsonPrimitive?.content.orEmpty()
                Chapter(
                    id = id,
                    mangaId = mangaId,
                    title = o["title"]?.jsonPrimitive?.content.orEmpty(),
                    number = o["number"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0,
                    language = o["language"]?.jsonPrimitive?.content.orEmpty(),
                    sourceType = "mangadex",
                    sourceId = info.id,
                    pathOrId = id,
                    format = "remote",
                    pageCount = o["pageCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                )
            }
        }
    }

    override suspend fun getChapters(mangaId: String): List<Chapter> = withContext(Dispatchers.IO) {
        runCatching {
            val urlBuilder = "https://api.mangadex.org/manga/$mangaId/feed".toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("limit", "100")
                .addQueryParameter("order[chapter]", "asc")
                .addQueryParameter("contentRating[]", "safe")
                .addQueryParameter("contentRating[]", "suggestive")
                .addQueryParameter("contentRating[]", "erotica")

            languages.forEach { urlBuilder.addQueryParameter("translatedLanguage[]", it) }

            val req = Request.Builder()
                .url(urlBuilder.build())
                .header("User-Agent", "InkMangaReader/1.1")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("MangaDex HTTP ${resp.code}")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val data = root["data"]?.jsonArray ?: return@use emptyList()

                data.mapNotNull { el ->
                    val obj = el.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.content.orEmpty()
                    val attrs = obj["attributes"]?.jsonObject ?: return@mapNotNull null
                    val external = attrs["externalUrl"]?.jsonPrimitive?.content
                    val pages = attrs["pages"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                    if (!external.isNullOrBlank() || pages <= 0) return@mapNotNull null

                    val chNumStr = attrs["chapter"]?.jsonPrimitive?.content.orEmpty()
                    val rawTitle = attrs["title"]?.jsonPrimitive?.content.orEmpty()
                    val lang = attrs["translatedLanguage"]?.jsonPrimitive?.content.orEmpty()
                    val title = when {
                        rawTitle.isBlank() && chNumStr.isNotBlank() -> "Capítulo $chNumStr"
                        rawTitle.isBlank() -> "One-shot"
                        chNumStr.isNotBlank() -> "Cap. $chNumStr — $rawTitle"
                        else -> rawTitle
                    }

                    Chapter(
                        id = id,
                        mangaId = mangaId,
                        title = title,
                        number = chNumStr.toDoubleOrNull() ?: 0.0,
                        language = lang,
                        sourceType = "mangadex",
                        sourceId = info.id,
                        pathOrId = id,
                        format = "remote",
                        pageCount = pages
                    )
                }
            }
        }.getOrElse { getChaptersViaProxy(mangaId) }
    }

    private fun getPagesViaProxy(chapterId: String): List<PageItem> {
        val url = proxyBase.toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("action", "mangadex-pages")
            .addQueryParameter("chapterId", chapterId)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Origin", "https://cris7ianback.github.io")
            .header("User-Agent", "InkMangaReader/1.1")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("MangaDex proxy HTTP ${resp.code}")
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val arr = root["pages"]?.jsonArray ?: return emptyList()
            return arr.mapIndexed { idx, el ->
                val o = el.jsonObject
                PageItem(
                    index = idx,
                    uriOrUrl = o["url"]?.jsonPrimitive?.content.orEmpty(),
                    name = o["name"]?.jsonPrimitive?.content ?: "Página ${idx + 1}"
                )
            }
        }
    }

    override suspend fun getPages(chapterId: String): List<PageItem> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("https://api.mangadex.org/at-home/server/$chapterId")
                .header("User-Agent", "InkMangaReader/1.1")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("MangaDex At-Home HTTP ${resp.code}")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val baseUrl = root["baseUrl"]?.jsonPrimitive?.content.orEmpty()
                val ch = root["chapter"]?.jsonObject ?: return@use emptyList()
                val hash = ch["hash"]?.jsonPrimitive?.content.orEmpty()
                val files = ch["data"]?.jsonArray ?: return@use emptyList()

                files.mapIndexed { idx, el ->
                    val file = el.jsonPrimitive.content
                    PageItem(idx, "$baseUrl/data/$hash/$file", file)
                }
            }
        }.getOrElse { getPagesViaProxy(chapterId) }
    }
}

class OpdsSource(
    private val config: OpdsFeedConfig,
    private val context: Context,
    private val localManager: LocalLibraryManager
) : MangaSource {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    override val info = SourceInfo(
        id = "opds_${config.id}",
        name = config.name,
        type = "opds",
        description = "Catálogo OPDS 1.2 (${config.url})"
    )

    private fun buildRequest(url: String): Request {
        val b = Request.Builder().url(url).header("User-Agent", "InkMangaReader/0.1")
        if (config.username.isNotBlank()) {
            b.header("Authorization", Credentials.basic(config.username, config.password))
        }
        return b.build()
    }

    private fun resolveUrl(base: String, href: String): String =
        runCatching { URI(base).resolve(href).toString() }.getOrDefault(href)

    private data class ParsedEntry(
        val title: String,
        val summary: String,
        val coverUrl: String,
        val links: List<Triple<String, String, String>> // href, rel, type
    )

    private fun parseAtomFeed(feedUrl: String): List<ParsedEntry> {
        client.newCall(buildRequest(feedUrl)).execute().use { resp ->
            if (!resp.isSuccessful) error("OPDS HTTP ${resp.code}")
            val parser = Xml.newPullParser()
            parser.setInput(resp.body!!.byteStream(), "UTF-8")

            val entries = mutableListOf<ParsedEntry>()
            var inEntry = false
            var title = ""
            var summary = ""
            var cover = ""
            var links = mutableListOf<Triple<String, String, String>>()
            var currentTag = ""

            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        currentTag = parser.name
                        if (currentTag == "entry") {
                            inEntry = true
                            title = ""
                            summary = ""
                            cover = ""
                            links = mutableListOf()
                        } else if (inEntry && currentTag == "link") {
                            val href = parser.getAttributeValue(null, "href").orEmpty()
                            val rel = parser.getAttributeValue(null, "rel").orEmpty()
                            val type = parser.getAttributeValue(null, "type").orEmpty()
                            val abs = resolveUrl(feedUrl, href)
                            if ((rel.contains("image") || rel.contains("thumbnail")) && cover.isBlank()) {
                                cover = abs
                            }
                            links.add(Triple(abs, rel, type))
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (inEntry) {
                            when (currentTag) {
                                "title" -> title += parser.text
                                "summary", "content" -> if (summary.isBlank()) summary = parser.text
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "entry" && inEntry) {
                            entries.add(ParsedEntry(title.trim(), summary.trim(), cover, links))
                            inEntry = false
                        }
                        currentTag = ""
                    }
                }
                event = parser.next()
            }
            return entries
        }
    }

    override suspend fun search(query: String, page: Int): List<MangaSearchResult> = withContext(Dispatchers.IO) {
        val q = query.trim().lowercase()
        parseAtomFeed(config.url)
            .filter { q.isBlank() || it.title.lowercase().contains(q) || it.summary.lowercase().contains(q) }
            .map { e ->
                val target = e.links.firstOrNull { (_, rel, type) ->
                    rel.contains("acquisition") || type.contains("atom+xml")
                }?.first ?: config.url
                MangaSearchResult(
                    id = target,
                    sourceId = info.id,
                    sourceType = "opds",
                    title = e.title,
                    description = e.summary,
                    coverUrl = e.coverUrl
                )
            }
    }

    override suspend fun getChapters(mangaId: String): List<Chapter> = withContext(Dispatchers.IO) {
        val lower = mangaId.lowercase()
        if (lower.endsWith(".cbz") || lower.endsWith(".zip") || lower.endsWith(".pdf")) {
            val fmt = lower.substringAfterLast('.')
            return@withContext listOf(
                Chapter(
                    id = mangaId,
                    mangaId = mangaId,
                    title = mangaId.substringAfterLast('/'),
                    number = 1.0,
                    sourceType = "opds",
                    sourceId = info.id,
                    pathOrId = mangaId,
                    format = fmt
                )
            )
        }
        parseAtomFeed(mangaId).mapIndexedNotNull { idx, e ->
            val acq = e.links.firstOrNull { (_, rel, _) -> rel.contains("acquisition") }
                ?: return@mapIndexedNotNull null
            val fmt = when {
                acq.third.contains("pdf", true) || acq.first.endsWith(".pdf", true) -> "pdf"
                acq.first.endsWith(".zip", true) -> "zip"
                else -> "cbz"
            }
            Chapter(
                id = acq.first,
                mangaId = mangaId,
                title = e.title,
                number = (idx + 1).toDouble(),
                sourceType = "opds",
                sourceId = info.id,
                pathOrId = acq.first,
                format = fmt
            )
        }
    }

    override suspend fun getPages(chapterId: String): List<PageItem> = withContext(Dispatchers.IO) {
        val fmt = when {
            chapterId.endsWith(".pdf", true) -> "pdf"
            chapterId.endsWith(".zip", true) -> "zip"
            else -> "cbz"
        }
        val cacheDir = File(context.filesDir, "offline_cache/opds").apply { mkdirs() }
        val file = File(cacheDir, "${LocalLibraryManager.stableId("opds", chapterId)}.$fmt")
        if (!file.exists() || file.length() == 0L) {
            client.newCall(buildRequest(chapterId)).execute().use { resp ->
                if (!resp.isSuccessful) error("OPDS download HTTP ${resp.code}")
                FileOutputStream(file).use { out -> resp.body!!.byteStream().copyTo(out) }
            }
        }
        if (fmt == "pdf") localManager.renderPdfPages(file)
        else localManager.extractZipPages(file)
    }
}

/**
 * Universal user-added web manga source (supports MyMangaReaderCMS like anzmangashd.com,
 * WordPress Madara sites, and generic HTML manga pages).
 */
class CustomWebSource(private val config: CustomSourceConfig) : MangaSource {

    private val baseUrl = config.baseUrl.trim().trimEnd('/').let {
        if (it.isNotBlank() && !it.startsWith("http://") && !it.startsWith("https://")) "https://$it" else it
    }
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    private val linkRegex = Regex("""href="(https?://[^"]+/manga/([a-zA-Z0-9\-_]+)/?)"[^>]*>\s*([^<]{2,90})""")
    private val imgDataSrcRegex = Regex("""<img[^>]+(?:data-src|data-lazy-src|data-original)\s*=\s*['"]\s*(https?://[^'"]+?)\s*['"]""")
    private val imgSrcRegex = Regex("""<img[^>]+class=['"][^'"]*(?:wp-manga-chapter-img|img-responsive|reading-content)[^'"]*['"][^>]+src\s*=\s*['"]\s*(https?://[^'"]+?)\s*['"]""")

    override val info = SourceInfo(
        id = "web_${config.id}",
        name = config.name,
        type = "web",
        description = "Fuente web ($baseUrl)"
    )

    private fun fetchText(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "InkMangaReader/0.1")
            .header("Referer", "$baseUrl/")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("${config.name} HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    override suspend fun search(query: String, page: Int): List<MangaSearchResult> = withContext(Dispatchers.IO) {
        val q = query.trim()
        // 1. Try MyMangaReaderCMS JSON search (/search?query=...)
        if (q.isNotBlank()) {
            val searchUrl = "$baseUrl/search".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("query", q)
                ?.build()
                ?.toString()
            if (searchUrl != null) {
                val parsed: List<MangaSearchResult> = runCatching {
                    val body = fetchText(searchUrl)
                    val root = json.parseToJsonElement(body).jsonObject
                    val arr = root["suggestions"]?.jsonArray ?: return@runCatching emptyList<MangaSearchResult>()
                    arr.mapNotNull { el ->
                        val obj = el.jsonObject
                        val slug = obj["data"]?.jsonPrimitive?.content?.trim().orEmpty()
                        val title = obj["value"]?.jsonPrimitive?.content?.trim().orEmpty()
                        if (slug.isBlank()) return@mapNotNull null
                        MangaSearchResult(
                            id = "$baseUrl/manga/$slug",
                            sourceId = info.id,
                            sourceType = "web",
                            title = title,
                            coverUrl = "$baseUrl/uploads/manga/$slug/cover/cover_250x350.jpg",
                            status = config.name
                        )
                    }
                }.getOrDefault(emptyList())
                if (parsed.isNotEmpty()) return@withContext parsed
            }
        }

        // 2. Homepage or Madara WP search
        val target = if (q.isBlank()) baseUrl else {
            "$baseUrl/".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("s", q)
                ?.addQueryParameter("post_type", "wp-manga")
                ?.build()
                ?.toString() ?: baseUrl
        }
        val html = fetchText(target)
        val seen = mutableSetOf<String>()
        val out = mutableListOf<MangaSearchResult>()
        linkRegex.findAll(html).forEach { m ->
            val mangaUrl = m.groupValues[1].trimEnd('/')
            val slug = m.groupValues[2].trim()
            val title = m.groupValues[3].trim()
            if (slug.isNotBlank() && title.isNotBlank() && seen.add(slug)) {
                out.add(
                    MangaSearchResult(
                        id = mangaUrl,
                        sourceId = info.id,
                        sourceType = "web",
                        title = title,
                        coverUrl = "$baseUrl/uploads/manga/$slug/cover/cover_250x350.jpg",
                        status = config.name
                    )
                )
            }
        }
        out.take(30)
    }

    override suspend fun getChapters(mangaId: String): List<Chapter> = withContext(Dispatchers.IO) {
        val mangaUrl = if (mangaId.startsWith("http")) mangaId else "$baseUrl/manga/${mangaId.trimStart('/')}"
        val html = fetchText(mangaUrl)
        val clean = mangaUrl.trimEnd('/')
        val re = Regex("""href="(${Regex.escape(clean)}/([^"/#?]+)/?)"""")
        val seen = mutableSetOf<String>()
        val chapters = mutableListOf<Chapter>()
        re.findAll(html).forEach { m ->
            val chUrl = m.groupValues[1].trimEnd('/')
            val slug = m.groupValues[2].trim()
            if (slug.isNotBlank() && slug != "feed" && seen.add(slug)) {
                val num = Regex("""[0-9]+(?:\.[0-9]+)?""").find(slug.replace("-", "."))?.value?.toDoubleOrNull() ?: 0.0
                val title = if (slug.lowercase().startsWith("capitulo") || slug.lowercase().startsWith("chapter")) {
                    slug.replace("-", " ")
                } else {
                    "Capítulo $slug"
                }
                chapters.add(
                    Chapter(
                        id = chUrl,
                        mangaId = mangaId,
                        title = title,
                        number = num,
                        sourceType = "web",
                        sourceId = info.id,
                        pathOrId = chUrl,
                        format = "remote"
                    )
                )
            }
        }
        chapters.sortedWith(compareBy<Chapter> { it.number }.thenBy(LocalLibraryManager.NaturalComparator) { it.title })
    }

    override suspend fun getPages(chapterId: String): List<PageItem> = withContext(Dispatchers.IO) {
        val url = if (chapterId.startsWith("http")) chapterId else "$baseUrl/${chapterId.trimStart('/')}"
        val html = fetchText(url)
        val seen = mutableSetOf<String>()
        val urls = mutableListOf<String>()
        fun add(raw: String) {
            val u = raw.trim()
            val low = u.lowercase()
            if (u.isNotBlank() && !low.contains("logo") && !low.contains("avatar") && seen.add(u)) {
                urls.add(u)
            }
        }
        imgDataSrcRegex.findAll(html).forEach { add(it.groupValues[1]) }
        if (urls.isEmpty()) {
            imgSrcRegex.findAll(html).forEach { add(it.groupValues[1]) }
        }
        urls.mapIndexed { idx, img -> PageItem(idx, img, "Página ${idx + 1}") }
    }
}

/**
 * 100% legal public-domain comics & manga from Internet Archive (Play Store compliant).
 */
class ArchiveComicsSource(
    private val context: Context,
    private val localManager: LocalLibraryManager
) : MangaSource {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    override val info = SourceInfo(
        id = "archive_comics",
        name = "Cómics Libres",
        type = "archive",
        description = "Cómics y mangas de dominio público (Internet Archive)"
    )

    override suspend fun search(query: String, page: Int): List<MangaSearchResult> = withContext(Dispatchers.IO) {
        val q = if (query.isBlank()) {
            "collection:comics AND format:CBZ"
        } else {
            "collection:comics AND format:CBZ AND title:(${query.trim()})"
        }
        val url = "https://archive.org/advancedsearch.php".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("fl[]", "identifier")
            .addQueryParameter("fl[]", "title")
            .addQueryParameter("fl[]", "creator")
            .addQueryParameter("sort[]", "downloads desc")
            .addQueryParameter("rows", "24")
            .addQueryParameter("page", page.coerceAtLeast(1).toString())
            .addQueryParameter("output", "json")
            .build()
        val req = Request.Builder().url(url).header("User-Agent", "InkMangaReader/1.1").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Archive HTTP ${resp.code}")
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val docs = root["response"]?.jsonObject?.get("docs")?.jsonArray ?: return@withContext emptyList()
            docs.mapNotNull { el ->
                val o = el.jsonObject
                val id = o["identifier"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val title = o["title"]?.jsonPrimitive?.content ?: id
                val author = runCatching { o["creator"]?.jsonPrimitive?.content.orEmpty() }.getOrDefault("")
                MangaSearchResult(
                    id = id,
                    sourceId = info.id,
                    sourceType = "archive",
                    title = title,
                    coverUrl = "https://archive.org/services/img/$id",
                    author = author,
                    status = "FREE"
                )
            }
        }
    }

    override suspend fun getChapters(mangaId: String): List<Chapter> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://archive.org/metadata/$mangaId/files")
            .header("User-Agent", "InkMangaReader/1.1")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Archive metadata HTTP ${resp.code}")
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val files = root["result"]?.jsonArray ?: return@withContext emptyList()
            files.mapNotNull { el ->
                val o = el.jsonObject
                val name = o["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val low = name.lowercase()
                if (!low.endsWith(".cbz") && !low.endsWith(".zip") && !low.endsWith(".pdf")) return@mapNotNull null
                val ext = low.substringAfterLast('.')
                val dlUrl = "https://archive.org/download/$mangaId/${java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")}"
                Chapter(
                    id = dlUrl,
                    mangaId = "${info.id}_$mangaId",
                    title = name.substringBeforeLast('.'),
                    sourceType = "archive",
                    sourceId = info.id,
                    pathOrId = dlUrl,
                    format = ext
                )
            }.sortedWith(compareBy(LocalLibraryManager.NaturalComparator) { it.title })
                .mapIndexed { idx, ch -> ch.copy(number = (idx + 1).toDouble()) }
        }
    }

    override suspend fun getPages(chapterId: String): List<PageItem> = withContext(Dispatchers.IO) {
        val cacheDir = File(context.cacheDir, "archive_cache").apply { mkdirs() }
        val ext = chapterId.substringAfterLast('.', "cbz").lowercase().take(4)
        val target = File(cacheDir, "${LocalLibraryManager.stableId("arc", chapterId)}.$ext")
        if (!target.exists() || target.length() == 0L) {
            val req = Request.Builder().url(chapterId).header("User-Agent", "InkMangaReader/1.1").build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Archive download HTTP ${resp.code}")
                val tmp = File(cacheDir, "${target.name}.tmp")
                FileOutputStream(tmp).use { out -> resp.body?.byteStream()?.copyTo(out, 64 * 1024) }
                tmp.renameTo(target)
            }
        }
        if (ext == "pdf") localManager.renderPdfPages(target) else localManager.extractZipPages(target)
    }
}
