package com.vivid.core.remote

import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Opaque compare-and-set token for an exact snapshot, including private fields. */
object AgentRevision {
    private val key = SecretKeySpec(ByteArray(32).also(SecureRandom()::nextBytes), "HmacSHA256")

    fun of(resource: String, contents: String): String {
        val digest = Mac.getInstance(key.algorithm).apply {
            init(key)
            update(resource.toByteArray())
            update(0.toByte())
        }.doFinal(contents.toByteArray())
        return java.math.BigInteger(1, digest).toString(16).padStart(digest.size * 2, '0')
    }

    fun check(expected: String, actual: String) {
        if (expected != actual) throw AgentFailure("REVISION_CONFLICT")
    }
}
