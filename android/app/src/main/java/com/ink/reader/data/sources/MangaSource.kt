package com.ink.reader.data.sources

import android.content.Context
import android.util.Xml
import com.ink.reader.data.local.LocalLibraryManager
import com.ink.reader.data.model.Chapter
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
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    override val info = SourceInfo(
        id = "mangadex",
        name = "MangaDex",
        type = "mangadex",
        description = "API oficial v5 de MangaDex"
    )

    private fun pickLang(obj: JsonObject?): String {
        if (obj == null) return ""
        for (l in languages + listOf("en", "es", "es-la", "ja-ro")) {
            val v = obj[l]?.jsonPrimitive?.content
            if (!v.isNullOrBlank()) return v
        }
        return obj.values.firstOrNull()?.jsonPrimitive?.content ?: ""
    }

    override suspend fun search(query: String, page: Int): List<MangaSearchResult> = withContext(Dispatchers.IO) {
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
            .header("User-Agent", "InkMangaReader/0.1")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("MangaDex HTTP ${resp.code}")
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val data = root["data"]?.jsonArray ?: return@withContext emptyList()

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
    }

    override suspend fun getChapters(mangaId: String): List<Chapter> = withContext(Dispatchers.IO) {
        val urlBuilder = "https://api.mangadex.org/manga/$mangaId/feed".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("limit", "100")
            .addQueryParameter("order[chapter]", "asc")
            .addQueryParameter("contentRating[]", "safe")
            .addQueryParameter("contentRating[]", "suggestive")
            .addQueryParameter("contentRating[]", "erotica")

        languages.forEach { urlBuilder.addQueryParameter("translatedLanguage[]", it) }

        val req = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", "InkMangaReader/0.1")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("MangaDex HTTP ${resp.code}")
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val data = root["data"]?.jsonArray ?: return@withContext emptyList()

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
    }

    override suspend fun getPages(chapterId: String): List<PageItem> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://api.mangadex.org/at-home/server/$chapterId")
            .header("User-Agent", "InkMangaReader/0.1")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("MangaDex At-Home HTTP ${resp.code}")
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val baseUrl = root["baseUrl"]?.jsonPrimitive?.content.orEmpty()
            val ch = root["chapter"]?.jsonObject ?: return@withContext emptyList()
            val hash = ch["hash"]?.jsonPrimitive?.content.orEmpty()
            val files = ch["data"]?.jsonArray ?: return@withContext emptyList()

            files.mapIndexed { idx, el ->
                val file = el.jsonPrimitive.content
                PageItem(idx, "$baseUrl/data/$hash/$file", file)
            }
        }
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
