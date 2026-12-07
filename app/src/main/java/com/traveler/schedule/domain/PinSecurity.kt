package com.traveler.schedule.domain

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * 앱 잠금 PIN 저장·검증.
 *
 * - 새 형식: "v2:<반복횟수>:<salt(Base64)>:<hash(Base64)>" (PBKDF2-HMAC-SHA256)
 * - 이전 형식(V4.6.x 이하): salt 없는 SHA-256 16진 문자열. 검증에 성공하면 호출하는 쪽에서 새 형식으로 다시 저장합니다.
 * - 연속 실패 시 대기 시간을 늘려 무차별 대입을 막습니다.
 */
object PinSecurity {
    const val PIN_LENGTH = 4
    const val FREE_ATTEMPTS = 5
    private const val ITERATIONS = 20_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val PREFIX = "v2"
    private const val MAX_LOCKOUT_MS = 15 * 60_000L

    fun isValidPin(pin: String): Boolean = pin.length == PIN_LENGTH && pin.all { it in '0'..'9' }

    fun hash(pin: String, salt: ByteArray = randomSalt(), iterations: Int = ITERATIONS): String {
        val derived = pbkdf2(pin, salt, iterations)
        val encoder = Base64.getEncoder()
        return "$PREFIX:$iterations:${encoder.encodeToString(salt)}:${encoder.encodeToString(derived)}"
    }

    fun verify(pin: String, stored: String): Boolean {
        if (stored.isBlank()) return false
        if (!stored.startsWith("$PREFIX:")) {
            return constantTimeEquals(legacySha256(pin).toByteArray(), stored.lowercase().toByteArray())
        }
        val parts = stored.split(':')
        if (parts.size != 4) return false
        val iterations = parts[1].toIntOrNull() ?: return false
        val decoder = Base64.getDecoder()
        val salt = runCatching { decoder.decode(parts[2]) }.getOrNull() ?: return false
        val expected = runCatching { decoder.decode(parts[3]) }.getOrNull() ?: return false
        return constantTimeEquals(pbkdf2(pin, salt, iterations), expected)
    }

    fun isLegacy(stored: String): Boolean = stored.isNotBlank() && !stored.startsWith("$PREFIX:")

    /** 연속 실패 횟수에 따른 잠금 대기 시간(ms). 5회까지는 대기 없음, 이후 30초부터 두 배씩, 최대 15분. */
    fun lockoutMillis(failedAttempts: Int): Long {
        if (failedAttempts < FREE_ATTEMPTS) return 0L
        val step = (failedAttempts - FREE_ATTEMPTS).coerceAtMost(10)
        return (30_000L shl step).coerceAtMost(MAX_LOCKOUT_MS)
    }

    fun legacySha256(pin: String): String = MessageDigest.getInstance("SHA-256")
        .digest(pin.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun pbkdf2(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun randomSalt(): ByteArray = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)
}
