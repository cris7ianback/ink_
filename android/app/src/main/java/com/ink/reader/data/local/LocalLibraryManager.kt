package com.ink.reader.data.local

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.documentfile.provider.DocumentFile
import com.ink.reader.data.model.Chapter
import com.ink.reader.data.model.LibraryItem
import com.ink.reader.data.model.PageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

class LocalLibraryManager(private val context: Context) {

    private val imageExts = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")

    fun isImageName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in imageExts
    }

    fun detectFormat(name: String, isDir: Boolean = false): String {
        if (isDir) return "folder"
        return when (name.substringAfterLast('.', "").lowercase()) {
            "cbz" -> "cbz"
            "zip" -> "zip"
            "epub" -> "epub"
            "cbr" -> "cbr"
            "pdf" -> "pdf"
            else -> if (isImageName(name)) "image" else ""
        }
    }

    suspend fun scanFolderUri(treeUri: Uri): List<LibraryItem> = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return@withContext emptyList()
        val items = mutableListOf<LibraryItem>()
        var hasDirectImages = false

        root.listFiles().forEach { child ->
            val name = child.name ?: return@forEach
            if (name.startsWith(".")) return@forEach
            if (child.isDirectory) {
                items.add(
                    LibraryItem(
                        id = stableId("local", child.uri.toString()),
                        title = name,
                        sourceType = "local",
                        sourceId = "local",
                        pathOrId = child.uri.toString(),
                        format = "folder"
                    )
                )
            } else {
                val format = detectFormat(name)
                when (format) {
                    "cbz", "zip", "pdf" -> {
                        items.add(
                            LibraryItem(
                                id = stableId("local", child.uri.toString()),
                                title = name.substringBeforeLast('.'),
                                sourceType = "local",
                                sourceId = "local",
                                pathOrId = child.uri.toString(),
                                format = format
                            )
                        )
                    }
                    "image" -> hasDirectImages = true
                }
            }
        }

        if (hasDirectImages && items.isEmpty()) {
            items.add(
                LibraryItem(
                    id = stableId("local", treeUri.toString()),
                    title = root.name ?: "Carpeta Local",
                    sourceType = "local",
                    sourceId = "local",
                    pathOrId = treeUri.toString(),
                    format = "folder"
                )
            )
        }
        items.sortedWith(compareBy(NaturalComparator) { it.title })
    }

    suspend fun listChapters(item: LibraryItem): List<Chapter> = withContext(Dispatchers.IO) {
        if (item.format != "folder") {
            return@withContext listOf(
                Chapter(
                    id = stableId("ch", item.pathOrId),
                    mangaId = item.id,
                    title = item.title,
                    number = 1.0,
                    sourceType = "local",
                    sourceId = "local",
                    pathOrId = item.pathOrId,
                    format = item.format,
                    isOffline = true
                )
            )
        }

        val uri = Uri.parse(item.pathOrId)
        val dir = DocumentFile.fromTreeUri(context, uri)
            ?: DocumentFile.fromSingleUri(context, uri)
            ?: return@withContext emptyList()

        val chapters = mutableListOf<Chapter>()
        var directImages = 0

        dir.listFiles().forEach { child ->
            val name = child.name ?: return@forEach
            if (name.startsWith(".")) return@forEach
            if (child.isDirectory) {
                chapters.add(
                    Chapter(
                        id = stableId("ch", child.uri.toString()),
                        mangaId = item.id,
                        title = name,
                        sourceType = "local",
                        sourceId = "local",
                        pathOrId = child.uri.toString(),
                        format = "folder",
                        isOffline = true
                    )
                )
            } else {
                val fmt = detectFormat(name)
                if (fmt == "cbz" || fmt == "zip" || fmt == "pdf") {
                    chapters.add(
                        Chapter(
                            id = stableId("ch", child.uri.toString()),
                            mangaId = item.id,
                            title = name.substringBeforeLast('.'),
                            sourceType = "local",
                            sourceId = "local",
                            pathOrId = child.uri.toString(),
                            format = fmt,
                            isOffline = true
                        )
                    )
                } else if (fmt == "image") {
                    directImages++
                }
            }
        }

        if (directImages > 0) {
            chapters.add(
                Chapter(
                    id = stableId("ch", item.pathOrId),
                    mangaId = item.id,
                    title = item.title,
                    sourceType = "local",
                    sourceId = "local",
                    pathOrId = item.pathOrId,
                    format = "folder",
                    pageCount = directImages,
                    isOffline = true
                )
            )
        }

        chapters.sortedWith(compareBy(NaturalComparator) { it.title })
            .mapIndexed { idx, ch -> ch.copy(number = (idx + 1).toDouble()) }
    }

    suspend fun getPages(pathOrUri: String, format: String): List<PageItem> = withContext(Dispatchers.IO) {
        when (format) {
            "folder" -> {
                val uri = Uri.parse(pathOrUri)
                val dir = runCatching { DocumentFile.fromTreeUri(context, uri) }.getOrNull()
                    ?: runCatching { DocumentFile.fromSingleUri(context, uri) }.getOrNull()
                    ?: return@withContext emptyList()
                dir.listFiles()
                    .filter { !it.isDirectory && isImageName(it.name ?: "") }
                    .sortedWith(compareBy(NaturalComparator) { it.name ?: "" })
                    .mapIndexed { idx, f -> PageItem(idx, f.uri.toString(), f.name ?: "p$idx") }
            }
            "cbz", "zip", "epub", "cbr" -> {
                val localFile = ensureLocalFile(pathOrUri, ".$format")
                extractZipPages(localFile)
            }
            "pdf" -> {
                val localFile = ensureLocalFile(pathOrUri, ".pdf")
                renderPdfPages(localFile)
            }
            else -> emptyList()
        }
    }

    private fun ensureLocalFile(pathOrUri: String, ext: String): File {
        val direct = File(pathOrUri)
        if (direct.exists()) return direct

        val cacheDir = File(context.cacheDir, "local_archives").apply { mkdirs() }
        val target = File(cacheDir, "${stableId("f", pathOrUri)}$ext")
        if (target.exists() && target.length() > 0) return target

        val uri = Uri.parse(pathOrUri)
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(target).use { output -> input.copyTo(output) }
        }
        return target
    }

    fun extractZipPages(zipFile: File): List<PageItem> {
        if (!zipFile.exists() || zipFile.length() < 4L) {
            error("Archivo vacío o incompleto")
        }
        val header = ByteArray(4)
        zipFile.inputStream().use { it.read(header) }
        val isRar = header[0] == 'R'.code.toByte() && header[1] == 'a'.code.toByte() &&
            header[2] == 'r'.code.toByte() && header[3] == '!'.code.toByte()
        if (isRar) {
            error("Este archivo está en formato RAR (.cbr). Conviértelo a .cbz o .pdf para leerlo.")
        }
        val isPdf = header[0] == '%'.code.toByte() && header[1] == 'P'.code.toByte() &&
            header[2] == 'D'.code.toByte() && header[3] == 'F'.code.toByte()
        if (isPdf) {
            return renderPdfPages(zipFile)
        }

        val outDir = File(context.cacheDir, "pages/${stableId("zip", zipFile.absolutePath)}").apply { mkdirs() }
        val pages = mutableListOf<PageItem>()

        ZipFile(zipFile).use { zf ->
            val entries = zf.entries().toList()
                .filter { !it.isDirectory && !it.name.contains("__MACOSX") && isImageName(it.name) }
                .sortedWith(compareBy(NaturalComparator) { it.name })

            entries.forEachIndexed { idx, entry ->
                val ext = entry.name.substringAfterLast('.', "jpg")
                val outFile = File(outDir, "${idx.toString().padStart(5, '0')}.$ext")
                if (!outFile.exists() || outFile.length() == 0L) {
                    zf.getInputStream(entry).use { input ->
                        java.io.BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { output ->
                            input.copyTo(output, 64 * 1024)
                        }
                    }
                }
                pages.add(PageItem(idx, Uri.fromFile(outFile).toString(), entry.name))
            }
        }
        if (pages.isEmpty()) error("No se encontraron páginas de imagen dentro de este archivo")
        return pages
    }

    fun renderPdfPages(pdfFile: File): List<PageItem> {
        val outDir = File(context.cacheDir, "pages/${stableId("pdf", pdfFile.absolutePath)}").apply { mkdirs() }
        val pages = mutableListOf<PageItem>()

        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                for (i in 0 until renderer.pageCount) {
                    val outFile = File(outDir, "${i.toString().padStart(5, '0')}.jpg")
                    if (!outFile.exists() || outFile.length() == 0L) {
                        renderer.openPage(i).use { page ->
                            val maxWidth = 1440f
                            val scale = (maxWidth / page.width.coerceAtLeast(1)).coerceIn(1f, 2f)
                            val w = (page.width * scale).toInt().coerceAtLeast(1)
                            val h = (page.height * scale).toInt().coerceAtLeast(1)
                            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            try {
                                Canvas(bitmap).drawColor(Color.WHITE)
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                FileOutputStream(outFile).use { fos ->
                                    bitmap.compress(Bitmap.CompressFormat.JPEG, 88, fos)
                                }
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    }
                    pages.add(PageItem(i, Uri.fromFile(outFile).toString(), "Página ${i + 1}"))
                }
            }
        }
        return pages
    }

    companion object {
        fun stableId(prefix: String, raw: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            val hex = digest.take(10).joinToString("") { "%02x".format(it) }
            return "${prefix}_$hex"
        }

        val NaturalComparator = Comparator<String> { a, b ->
            val la = a.lowercase()
            val lb = b.lowercase()
            var ia = 0
            var ib = 0
            while (ia < la.length && ib < lb.length) {
                val ca = la[ia]
                val cb = lb[ib]
                if (ca.isDigit() && cb.isDigit()) {
                    var ja = ia
                    while (ja < la.length && la[ja].isDigit()) ja++
                    var jb = ib
                    while (jb < lb.length && lb[jb].isDigit()) jb++
                    val na = la.substring(ia, ja).toLongOrNull() ?: 0L
                    val nb = lb.substring(ib, jb).toLongOrNull() ?: 0L
                    if (na != nb) return@Comparator na.compareTo(nb)
                    ia = ja
                    ib = jb
                } else {
                    if (ca != cb) return@Comparator ca.compareTo(cb)
                    ia++
                    ib++
                }
            }
            la.length.compareTo(lb.length)
        }
    }
}
