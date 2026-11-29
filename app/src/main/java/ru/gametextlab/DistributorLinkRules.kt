package ru.gametextlab

data class DistributorLinkCleanResult(
    val text: String,
    val removedCount: Int,
    val changed: Boolean
)

/**
 * Explicit fingerprints for the named APK distribution portals.
 * Match both full URLs and bare hosts, including subdomains.
 */
object DistributorLinkRules {
    private val hostPattern =
        """(?:[a-z0-9-]+\.)*(?:apkvision\.(?:org|com|net|tr|su|info|ru|es|me)|pdalife\.(?:to|ru)|androidapplications\.store)"""

    private val domainUrlRegex = Regex(
        """(?i)(?:(?:https?|ftp)://)?""" + hostPattern + """(?::\d+)?(?:/[^\s"'<>]*)?"""
    )
    private val brandedAnchorRegex = Regex(
        """(?is)<a\b(?=[^>]*""" + hostPattern + """)[^>]*>.*?</a\s*>"""
    )
    private val brandedMetaRegex = Regex(
        """(?is)<meta\b(?=[^>]*""" + hostPattern + """)[^>]*>"""
    )
    private val brandedLinkTagRegex = Regex(
        """(?is)<link\b(?=[^>]*""" + hostPattern + """)[^>]*>"""
    )

    fun findMatches(text: String): List<String> =
        domainUrlRegex.findAll(text).map { it.value }.distinct().take(100).toList()

    fun clean(text: String): DistributorLinkCleanResult {
        val count = domainUrlRegex.findAll(text).count()
        var output = brandedAnchorRegex.replace(text, "")
        output = brandedMetaRegex.replace(output, "")
        output = brandedLinkTagRegex.replace(output, "")
        output = domainUrlRegex.replace(output, "")
        return DistributorLinkCleanResult(
            text = output,
            removedCount = count,
            changed = output != text
        )
    }
}
