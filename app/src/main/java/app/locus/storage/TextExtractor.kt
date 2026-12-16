package app.locus.storage

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.InputStream
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream

/** Extracts plain text from documents. All parsing is local; sizes are capped so a huge file cannot exhaust memory. */
class TextExtractor(context: Context) {
    init { PDFBoxResourceLoader.init(context.applicationContext) }

    enum class Kind { TEXT, PDF, DOCX, ODT, UNSUPPORTED }

    fun kindOf(name: String, mime: String): Kind {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            ext == "pdf" || mime == "application/pdf" -> Kind.PDF
            ext == "docx" -> Kind.DOCX
            ext == "odt" -> Kind.ODT
            ext in TEXT_EXT || mime.startsWith("text/") || mime == "application/json" || mime == "application/xml" -> Kind.TEXT
            else -> Kind.UNSUPPORTED
        }
    }

    fun isSearchable(name: String, mime: String) = kindOf(name, mime) != Kind.UNSUPPORTED

    /** @return extracted text, truncated to [maxChars]. Throws [FsException] for unsupported or unreadable files. */
    fun extract(name: String, mime: String, size: Long, open: () -> InputStream, maxChars: Int = 400_000, maxPdfPages: Int = 300): String =
        when (kindOf(name, mime)) {
            Kind.TEXT -> open().use { readText(it, maxChars) }
            Kind.PDF -> {
                if (size > 200L * 1024 * 1024) throw FsException("$name is too large to extract (over 200 MB).")
                open().use { input ->
                    // Size may be unknown (-1) for shared files: cap the bytes read and keep parsing state mostly on disk.
                    val capped = LimitedInputStream(input, 200L * 1024 * 1024)
                    PDDocument.load(capped, MemoryUsageSetting.setupMixed(24L * 1024 * 1024)).use { doc ->
                        if (doc.isEncrypted && !doc.currentAccessPermission.canExtractContent()) throw FsException("$name is encrypted; text extraction is not permitted.")
                        val stripper = PDFTextStripper().apply { startPage = 1; endPage = minOf(doc.numberOfPages, maxPdfPages) }
                        stripper.getText(doc).take(maxChars)
                    }
                }
            }
            Kind.DOCX -> open().use { zipXmlText(it, "word/document.xml", maxChars) }
            Kind.ODT -> open().use { zipXmlText(it, "content.xml", maxChars) }
            Kind.UNSUPPORTED -> throw FsException("Cannot read text from $name ($mime). Supported: text, markdown, code, CSV, JSON, PDF, DOCX, ODT.")
        }

    private class LimitedInputStream(private val inner: InputStream, private var left: Long) : java.io.FilterInputStream(inner) {
        override fun read(): Int { if (left <= 0) throw FsException("File is too large to extract."); val r = inner.read(); if (r >= 0) left--; return r }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) throw FsException("File is too large to extract.")
            val r = inner.read(b, off, minOf(len.toLong(), left).toInt()); if (r > 0) left -= r; return r
        }
    }

    companion object {
        val TEXT_EXT = setOf(
            "txt", "md", "markdown", "csv", "tsv", "json", "xml", "html", "htm", "log", "yaml", "yml", "ini", "cfg", "conf", "toml",
            "kt", "java", "py", "js", "ts", "c", "cpp", "h", "hpp", "rs", "go", "sh", "sql", "css", "srt", "vtt", "tex", "rtf", "properties",
        )

        fun readText(input: InputStream, maxChars: Int): String {
            val bytes = input.readNBytesCompat(maxChars * 4)
            if (bytes.take(8000).count { it == 0.toByte() } > 0) throw FsException("File looks binary, not text.")
            val dec = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            val s = try { dec.decode(java.nio.ByteBuffer.wrap(bytes)).toString() } catch (_: CharacterCodingException) { String(bytes, Charsets.ISO_8859_1) }
            return s.removePrefix("\uFEFF").take(maxChars)
        }

        fun zipXmlText(input: InputStream, entryName: String, maxChars: Int): String {
            ZipInputStream(input).use { z ->
                var e = z.nextEntry
                while (e != null) {
                    if (e.name == entryName) {
                        val xml = String(z.readNBytesCompat(32 * 1024 * 1024), Charsets.UTF_8)
                        return xmlToText(xml).take(maxChars)
                    }
                    e = z.nextEntry
                }
            }
            throw FsException("Document has no readable text body.")
        }

        fun xmlToText(xml: String): String = xml
            .replace(Regex("</w:p>|</text:p>|</text:h>|<w:br/>|<w:tab/>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()

        private fun InputStream.readNBytesCompat(n: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0
            while (total < n) {
                val r = read(buf, 0, minOf(buf.size, n - total))
                if (r < 0) break
                out.write(buf, 0, r); total += r
            }
            return out.toByteArray()
        }
    }
}
