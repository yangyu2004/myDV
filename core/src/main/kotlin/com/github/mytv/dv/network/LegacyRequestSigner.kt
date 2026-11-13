package com.github.mytv.dv.network

import org.bouncycastle.crypto.digests.SM3Digest
import kotlin.random.Random

/**
 * Named port of o5/a and o5/b. This preserves the legacy protocol constants;
 * offline parity does not prove acceptance by the remote service.
 */
class LegacyRequestSigner(
    private val currentTimeMillis: () -> Long = System::currentTimeMillis,
    private val randomPrefix: () -> Int = { Random.nextInt(10_000) },
    private val randomDelay: () -> Int = { Random.nextInt(4, 9) },
) : RequestSigner {
    override fun sign(method: String, queryParameters: Map<String, String>): String {
        require(method == "GET" || method == "POST")
        val normalized = LinkedHashMap(queryParameters).apply {
            put("msToken", "")
            remove("a_bogus")
        }
        val queryDigest = doubleHash(DouyinRequestFactory.encodeParameters(normalized) + "cus")
        val methodDigest = doubleHash(method + "cus")
        // Generate prefix before sampling time, as in the legacy implementation.
        val prefix = createPrefix(2, 5, 40) + createPrefix(0, 0, 0) + createPrefix(0, 5, 0)
        val startedAt = currentTimeMillis()
        val finishedAt = startedAt + randomDelay()
        fun byteAt(value: Long, shift: Int) = ((value shr shift) and 255).toInt()
        fun ByteArray.unsigned(index: Int) = this[index].toInt() and 255
        val payload = listOf(
            44, byteAt(finishedAt, 24), 0, 0, 0, 0, 24, queryDigest.unsigned(21),
            methodDigest.unsigned(21), 0, 40, byteAt(finishedAt, 16), 0, 0, 0, 1, 0, 239,
            queryDigest.unsigned(22), methodDigest.unsigned(22), 49, byteAt(finishedAt, 8),
            0, 0, 0, 0, byteAt(finishedAt, 0), 0, 0, 14, byteAt(startedAt, 24), byteAt(startedAt, 16),
            0, byteAt(startedAt, 8), byteAt(startedAt, 0), 3, byteAt(finishedAt, 32), 1,
            byteAt(startedAt, 32), 1, BROWSER_FINGERPRINT.length, 0, 0, 0,
        )
        val checksum = payload.fold(0) { result, value -> result xor value }
        val message = (payload + BROWSER_FINGERPRINT.map(Char::code) + checksum).map(Int::toByte).toByteArray()
        return encodeSignature(prefix + encryptPayload(message))
    }

    private fun createPrefix(secondMask: Int, thirdMask: Int, fourthMask: Int): ByteArray {
        val randomValue = randomPrefix()
        require(randomValue in 0..9999)
        val upper = randomValue shr 8
        return byteArrayOf(
            ((randomValue and 170) or 1).toByte(), ((randomValue and 85) or secondMask).toByte(),
            ((upper and 170) or thirdMask).toByte(), ((upper and 85) or fourthMask).toByte(),
        )
    }

    private fun doubleHash(text: String): ByteArray = hash(hash(text.toByteArray(Charsets.UTF_8)))

    private fun hash(bytes: ByteArray): ByteArray {
        val digest = SM3Digest()
        digest.update(bytes, 0, bytes.size)
        return ByteArray(digest.digestSize).also { digest.doFinal(it, 0) }
    }

    private fun encryptPayload(bytes: ByteArray): ByteArray {
        val state = IntArray(256) { it }
        var cursor = 0
        for (index in state.indices) {
            cursor = (cursor + state[index] + 'y'.code) and 255
            val previous = state[index]
            state[index] = state[cursor]
            state[cursor] = previous
        }
        var index = 0
        cursor = 0
        return bytes.map { byte ->
            index = (index + 1) and 255
            cursor = (cursor + state[index]) and 255
            val previous = state[index]
            state[index] = state[cursor]
            state[cursor] = previous
            (state[(state[index] + state[cursor]) and 255] xor (byte.toInt() and 255)).toByte()
        }.toByteArray()
    }

    private fun encodeSignature(bytes: ByteArray): String = buildString {
        var index = 0
        while (index < bytes.size) {
            val remaining = bytes.size - index
            val bits = ((bytes[index].toInt() and 255) shl 16) or
                (if (remaining > 1) (bytes[index + 1].toInt() and 255) shl 8 else 0) or
                (if (remaining > 2) bytes[index + 2].toInt() and 255 else 0)
            append(ALPHABET[(bits ushr 18) and 63])
            append(ALPHABET[(bits ushr 12) and 63])
            if (remaining > 1) append(ALPHABET[(bits ushr 6) and 63])
            if (remaining > 2) append(ALPHABET[bits and 63])
            index += 3
        }
        while (length % 4 != 0) append('=')
    }

    private companion object {
        const val BROWSER_FINGERPRINT = "1536|742|1536|864|0|0|0|0|1536|864|1536|864|1536|742|24|24|MacIntel"
        const val ALPHABET = "Dkdpgh2ZmsQB80/MfvV36XI1R45-WUAlEixNLwoqYTOPuzKFjJnry79HbGcaStCe"
    }
}
