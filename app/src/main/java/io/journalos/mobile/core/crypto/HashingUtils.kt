package io.journalos.mobile.core.crypto

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

object HashingUtils {

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buffer = ByteArray(16 * 1024)
            var read: Int
            while (fis.read(buffer).also { read = it } != -1) {
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun buildEvidenceContentHash(
        collectorId: String,
        occurredAtIso: String?,
        canonicalPayloadJson: String,
    ): String {
        return sha256Hex("$collectorId|${occurredAtIso.orEmpty()}|$canonicalPayloadJson")
    }
}
