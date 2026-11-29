package ru.gametextlab

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class PdalifePatchReport(
    val configAssetsFound: List<String> = emptyList(),
    val configAssetsRemoved: List<String> = emptyList(),
    val nativeLibrariesFound: List<String> = emptyList(),
    val applicationComponentFound: Boolean = false
) {
    val injectorDetected: Boolean
        get() = configAssetsFound.isNotEmpty() ||
            nativeLibrariesFound.isNotEmpty() ||
            applicationComponentFound
}

data class ApkPatchResult(
    val outputApk: File?,
    val removedEntries: List<String>,
    val ignoredSignatureEntries: Int,
    val possibleLinks: Int,
    val totalEntries: Int,
    val removedKnownDistributorLinks: Int = 0,
    val modifiedTextFiles: List<String> = emptyList(),
    val pdalifeReport: PdalifePatchReport = PdalifePatchReport(),
    val signatureVerified: Boolean = false,
    val error: String? = null
)

private data class DecodedText(val value: String, val charset: Charset)

object ApkAutoPatcher {
    private const val SIGNING_ALIAS = "GameTextLabLocalApkSignerV1"
    private const val MAX_ENTRIES = 150_000
    private const val MAX_TEXT_SCAN_BYTES = 4 * 1024 * 1024
    private const val MAX_MANIFEST_SCAN_BYTES = 1024 * 1024

    private val adDirectories = setOf(
        "ad", "ads", "advert", "advertising", "advertisements",
        "promo", "promotions", "sponsor", "sponsored", "interstitial"
    )
    private val mediaExtensions = setOf(
        "png", "jpg", "jpeg", "webp", "gif", "bmp", "mp4", "webm"
    )
    private val explicitPromoName = Regex(
        """^(ad|ads|advert|advertisement|promo|sponsor|interstitial)[_-].+\.(png|jpe?g|webp|gif|bmp|mp4|webm)$|^.+[_-](ad_banner|banner_ad|promo_splash|sponsor_logo|interstitial)\.(png|jpe?g|webp|gif|bmp|mp4|webm)$"""
    )
    private val urlRegex = Regex(
        """https?://[A-Za-z0-9._~:/?#\[\]@!$&'()*+,;=%-]+""",
        RegexOption.IGNORE_CASE
    )

    fun cleanAndSign(context: Context, sourceUri: Uri): ApkPatchResult {
        val cache = File(context.cacheDir, "apk-cleaner").apply { mkdirs() }
        val unsigned = File(cache, "patched-unsigned.apk")
        val signed = File(cache, "GameTextLab-patched.apk")
        unsigned.delete()
        signed.delete()

        val removed = mutableListOf<String>()
        val modifiedFiles = mutableListOf<String>()
        val pdalifeAssets = mutableListOf<String>()
        val pdalifeLibraries = mutableListOf<String>()
        var signaturesRemoved = 0
        var linksFound = 0
        var knownLinksRemoved = 0
        var total = 0
        var manifestFound = false
        var pdalifeApplicationFound = false

        val input = context.contentResolver.openInputStream(sourceUri)
            ?: return ApkPatchResult(null, emptyList(), 0, 0, 0, error = "Не удалось открыть исходный APK")

        input.use { raw ->
            ZipInputStream(raw).use { zip ->
                ZipOutputStream(FileOutputStream(unsigned)).use { output ->
                    output.setLevel(6)
                    var entry = zip.nextEntry
                    while (entry != null) {
                        if (++total > MAX_ENTRIES) {
                            throw IllegalArgumentException("Слишком много элементов в APK; лимит: $MAX_ENTRIES")
                        }
                        val name = entry.name
                        val normalizedName = name.replace('\\', '/')
                        if (normalizedName == "AndroidManifest.xml") manifestFound = true

                        when {
                            isOldSignatureFile(name) -> {
                                signaturesRemoved++
                                drainEntry(zip)
                            }
                            isPdalifeConfigAsset(name) -> {
                                // These two filenames are the documented PDALIFE injector config.
                                // Keep the native library and manifest entry: both may be required
                                // by the host game's JNI methods.
                                pdalifeAssets += name
                                removed += name
                                drainEntry(zip)
                            }
                            isPdalifeNativeLibrary(name) -> {
                                pdalifeLibraries += name
                                writeEntry(output, entry, zip, cache, null)
                            }
                            normalizedName == "AndroidManifest.xml" && !entry.isDirectory -> {
                                val bytes = readLimited(zip, MAX_MANIFEST_SCAN_BYTES + 1)
                                if (bytes.size <= MAX_MANIFEST_SCAN_BYTES) {
                                    pdalifeApplicationFound =
                                        containsEncodedText(bytes, "com.pdalife.PdaApplication")
                                }
                                // Binary AndroidManifest.xml is deliberately preserved byte-for-byte.
                                writeEntry(output, entry, zip, cache, bytes)
                            }
                            isHighConfidenceAdAsset(name) -> {
                                removed += name
                                drainEntry(zip)
                            }
                            isTextLike(name) && !entry.isDirectory -> {
                                val bytes = readLimited(zip, MAX_TEXT_SCAN_BYTES + 1)
                                val decoded = if (bytes.size <= MAX_TEXT_SCAN_BYTES) decodeText(bytes) else null
                                if (decoded != null) {
                                    linksFound += urlRegex.findAll(decoded.value).count()
                                    val cleaned = DistributorLinkRules.clean(decoded.value)
                                    if (cleaned.changed) {
                                        knownLinksRemoved += cleaned.removedCount
                                        modifiedFiles += name
                                        writeBytesEntry(output, entry, cleaned.text.toByteArray(decoded.charset))
                                    } else {
                                        writeEntry(output, entry, zip, cache, bytes)
                                    }
                                } else {
                                    writeEntry(output, entry, zip, cache, bytes)
                                }
                            }
                            else -> writeEntry(output, entry, zip, cache, null)
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            }
        }

        if (!manifestFound) {
            unsigned.delete()
            throw IllegalArgumentException("Файл не похож на обычный APK: AndroidManifest.xml не найден")
        }

        val signer = createSignerConfig()
        ApkSigner.Builder(listOf(signer))
            .setInputApk(unsigned)
            .setOutputApk(signed)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .setV4SigningEnabled(false)
            .setLibraryPageAlignmentBytes(16384)
            .setAlignmentPreserved(false)
            .build()
            .sign()

        unsigned.delete()
        if (!signed.exists() || signed.length() == 0L) {
            throw IllegalStateException("Подписчик не создал выходной APK")
        }

        val verification = ApkVerifier.Builder(signed).build().verify()
        if (!verification.isVerified) {
            signed.delete()
            val details = verification.errors.joinToString("; ").ifBlank { "неизвестная ошибка проверки" }
            throw IllegalStateException("Проверка подписи APK не пройдена: $details")
        }

        return ApkPatchResult(
            outputApk = signed,
            removedEntries = removed,
            ignoredSignatureEntries = signaturesRemoved,
            possibleLinks = linksFound,
            totalEntries = total,
            removedKnownDistributorLinks = knownLinksRemoved,
            modifiedTextFiles = modifiedFiles,
            pdalifeReport = PdalifePatchReport(
                configAssetsFound = pdalifeAssets.toList(),
                configAssetsRemoved = pdalifeAssets.toList(),
                nativeLibrariesFound = pdalifeLibraries.toList(),
                applicationComponentFound = pdalifeApplicationFound
            ),
            signatureVerified = true
        )
    }

    private fun isPdalifeConfigAsset(rawName: String): Boolean {
        val normalized = rawName.replace('\\', '/').trimStart('/').lowercase(Locale.ROOT)
        return normalized == "assets/pdalife.conf" || normalized == "assets/pdalife.bin"
    }

    private fun isPdalifeNativeLibrary(rawName: String): Boolean {
        val normalized = rawName.replace('\\', '/').lowercase(Locale.ROOT)
        return Regex("""^lib/[^/]+/libpdalife\.so$""").matches(normalized)
    }

    private fun containsEncodedText(bytes: ByteArray, value: String): Boolean {
        return containsBytes(bytes, value.toByteArray(StandardCharsets.UTF_8)) ||
            containsBytes(bytes, value.toByteArray(Charset.forName("UTF-16LE"))) ||
            containsBytes(bytes, value.toByteArray(Charset.forName("UTF-16BE")))
    }

    private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        val last = haystack.size - needle.size
        for (start in 0..last) {
            var match = true
            for (offset in needle.indices) {
                if (haystack[start + offset] != needle[offset]) {
                    match = false
                    break
                }
            }
            if (match) return true
        }
        return false
    }

    private fun decodeText(bytes: ByteArray): DecodedText? {
        val charset = when {
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                Charset.forName("UTF-16LE")
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                Charset.forName("UTF-16BE")
            else -> StandardCharsets.UTF_8
        }
        return try {
            val decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            DecodedText(decoder.decode(ByteBuffer.wrap(bytes)).toString(), charset)
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private fun writeBytesEntry(output: ZipOutputStream, original: ZipEntry, bytes: ByteArray) {
        val metadata = ZipEntry(original.name).apply {
            time = original.time
            comment = original.comment
        }
        if (original.method == ZipEntry.STORED) {
            val crc = CRC32().apply { update(bytes) }
            metadata.method = ZipEntry.STORED
            metadata.size = bytes.size.toLong()
            metadata.compressedSize = bytes.size.toLong()
            metadata.crc = crc.value
        } else {
            metadata.method = ZipEntry.DEFLATED
        }
        output.putNextEntry(metadata)
        output.write(bytes)
        output.closeEntry()
    }

    private fun writeEntry(
        output: ZipOutputStream,
        original: ZipEntry,
        input: ZipInputStream,
        cache: File,
        alreadyRead: ByteArray?
    ) {
        val metadata = ZipEntry(original.name).apply {
            time = original.time
            comment = original.comment
        }
        if (original.method == ZipEntry.STORED) {
            val temp = File(cache, "entry-" + UUID.randomUUID() + ".tmp")
            val crc = CRC32()
            var size = 0L
            temp.outputStream().buffered().use { fileOut ->
                if (alreadyRead != null) {
                    fileOut.write(alreadyRead)
                    crc.update(alreadyRead)
                    size += alreadyRead.size
                }
                size += copyAndChecksum(input, fileOut, crc)
            }
            metadata.method = ZipEntry.STORED
            metadata.size = size
            metadata.compressedSize = size
            metadata.crc = crc.value
            output.putNextEntry(metadata)
            temp.inputStream().buffered().use { it.copyTo(output) }
            output.closeEntry()
            temp.delete()
        } else {
            metadata.method = ZipEntry.DEFLATED
            output.putNextEntry(metadata)
            if (alreadyRead != null) {
                output.write(alreadyRead)
                copyAndChecksum(input, output, null)
            } else {
                input.copyTo(output)
            }
            output.closeEntry()
        }
    }

    private fun copyAndChecksum(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        crc: CRC32?
    ): Long {
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
            crc?.update(buffer, 0, count)
            total += count
        }
        return total
    }

    private fun isHighConfidenceAdAsset(rawName: String): Boolean {
        val name = rawName.replace('\\', '/').lowercase(Locale.ROOT)
        if (!name.startsWith("assets/")) return false
        val parts = name.split('/').filter { it.isNotBlank() }
        if (parts.size < 2) return false
        val extension = parts.last().substringAfterLast('.', "")
        if (extension !in mediaExtensions) return false
        val folders = parts.drop(1).dropLast(1).toSet()
        return folders.any { it in adDirectories } || explicitPromoName.matches(parts.last())
    }

    private fun isTextLike(name: String): Boolean {
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return extension in setOf("txt", "json", "xml", "html", "htm", "js", "css", "ini", "cfg", "properties")
    }

    private fun isOldSignatureFile(name: String): Boolean {
        val normalized = name.replace('\\', '/').uppercase(Locale.ROOT)
        if (!normalized.startsWith("META-INF/")) return false
        val leaf = normalized.substringAfterLast('/')
        return leaf == "MANIFEST.MF" ||
            leaf.endsWith(".SF") || leaf.endsWith(".RSA") ||
            leaf.endsWith(".DSA") || leaf.endsWith(".EC") ||
            leaf.startsWith("SIG-")
    }

    private fun drainEntry(input: ZipInputStream) {
        val buffer = ByteArray(16 * 1024)
        while (input.read(buffer) >= 0) { }
    }

    private fun readLimited(input: ZipInputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < limit) {
            val count = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (count < 0) break
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private fun createSignerConfig(): ApkSigner.SignerConfig {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias(SIGNING_ALIAS)) {
            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                SIGNING_ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
            )
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .build()
            generator.initialize(spec)
            generator.generateKeyPair()
        }
        val privateKey = store.getKey(SIGNING_ALIAS, null) as PrivateKey
        val certificate = store.getCertificate(SIGNING_ALIAS) as X509Certificate
        return ApkSigner.SignerConfig.Builder("GameTextLab", privateKey, listOf(certificate)).build()
    }
}
