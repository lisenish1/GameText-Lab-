package ru.gametextlab

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

data class ScanFinding(
    val entryName: String,
    val category: String,
    val reason: String,
    val sample: String
)

data class ScanReport(
    val scannedEntries: Int,
    val truncatedEntries: Int,
    val findings: List<ScanFinding>,
    val error: String? = null
)

object ArchiveScanner {
    private const val MAX_ENTRIES = 15_000
    private const val MAX_ENTRY_BYTES = 2 * 1024 * 1024

    private val promoFileName = Regex(
        """(?i)(^|[/_.-])(promo|advert|advertisement|banner|interstitial|popup|sponsor|campaign)([/_.-]|$)"""
    )
    private val urlPattern = Regex(
        """https?://[A-Za-z0-9._~:/?#\[\]@!$&'()*+,;=%-]+""",
        RegexOption.IGNORE_CASE
    )
    private val promoText = Regex(
        """(?i)(advertisement|sponsored|visit our website|official website|download now|follow us|join our|наш сайт|перейти на сайт|скачать сейчас|подписывайтесь|реклама|реклам|перейдите на сайт|поддержите проект)"""
    )
    private val redirectPattern = Regex(
        """(?i)(window\s*\.\s*location|location\s*\.\s*href|intent://|market://|ACTION_VIEW|openURL|open_url|deep[_-]?link|redirect[_-]?url)"""
    )

    fun scan(context: Context, uri: Uri): ScanReport {
        val input = context.contentResolver.openInputStream(uri)
            ?: return ScanReport(0, 0, emptyList(), "Android не смог открыть выбранный файл")
        val findings = LinkedHashMap<String, ScanFinding>()
        var scanned = 0
        var truncated = 0

        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null && scanned < MAX_ENTRIES) {
                if (!entry.isDirectory) {
                    scanned++
                    if (entry.size > MAX_ENTRY_BYTES) truncated++
                    val bytes = readEntryLimited(zip, MAX_ENTRY_BYTES)
                    inspectEntry(entry.name, bytes).forEach { finding ->
                        val key = finding.entryName + "|" + finding.category + "|" + finding.sample
                        findings.putIfAbsent(key, finding)
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return ScanReport(scanned, truncated, findings.values.toList())
    }

    private fun readEntryLimited(zip: ZipInputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = zip.read(buffer)
            if (count < 0) break
            val remaining = limit - output.size()
            if (remaining > 0) output.write(buffer, 0, minOf(count, remaining))
        }
        return output.toByteArray()
    }

    private fun inspectEntry(name: String, bytes: ByteArray): List<ScanFinding> {
        val found = mutableListOf<ScanFinding>()
        if (promoFileName.containsMatchIn(name)) {
            found += ScanFinding(name, "Возможный рекламный ресурс",
                "Имя файла похоже на баннер, попап или промо-материал", name.take(180))
        }
        if (bytes.isEmpty()) return found

        val candidates = listOf(
            String(bytes, Charsets.UTF_8),
            String(bytes, Charsets.ISO_8859_1)
        ).distinct()

        candidates.forEach { text ->
            DistributorLinkRules.findMatches(text).forEach { domain ->
                found += ScanFinding(
                    name,
                    "Ссылка сайта-распространителя",
                    "Найден адрес одного из известных сайтов из списка очистки",
                    domain.take(180)
                )
            }
            urlPattern.findAll(text).take(30).forEach { match ->
                val url = match.value.trimEnd('.', ',', ';', ')', ']', '}')
                found += ScanFinding(name, "Внешняя ссылка",
                    "Найдена строка URL; проверьте, не является ли она рекламной",
                    url.take(180))
            }
            promoText.findAll(text).take(20).forEach { match ->
                found += ScanFinding(name, "Промо-текст",
                    "Найдена фраза, встречающаяся в рекламных вставках",
                    contextSnippet(text, match.range.first, match.range.last))
            }
            redirectPattern.findAll(text).take(20).forEach { match ->
                found += ScanFinding(name, "Возможный переход",
                    "Найден маркер открытия ссылки или перенаправления",
                    contextSnippet(text, match.range.first, match.range.last))
            }
        }
        return found.distinctBy { it.category + "|" + it.sample }
    }

    private fun contextSnippet(text: String, start: Int, end: Int): String {
        val left = (start - 70).coerceAtLeast(0)
        val right = (end + 71).coerceAtMost(text.length)
        return text.substring(left, right)
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(Regex("\\s{2,}"), " ")
            .take(180)
    }
}
