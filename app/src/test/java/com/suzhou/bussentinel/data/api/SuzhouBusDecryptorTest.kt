package com.suzhou.bussentinel.data.api

import org.junit.Assert.*
import org.junit.Test

class SuzhouBusDecryptorTest {
    // Fixed independent .NET AES-CBC test vector, not generated with the implementation under test.
    private val plain = """{"status":true,"msg":"成功","items":[{"stationName":"星海广场"}]}"""
    private val body = "cR7vJ/aoHWjF9vLpgVaAKRuleheghQuQQg55gdyZ+onbOXoqfKG82PQ5qcNxYPqD83hKsCe3LRc9AOA4+R/ZnqJV7PE+ZcA04Hp7D9eEgc8="
    private val iv = "AAECAwQFBgcICQoLDA0ODw=="

    @Test fun knownCiphertextIsByteExact() {
        val result = SuzhouBusDecryptor.decrypt("\n$body  ", iv, "QZx7s2R0", "1735437600")
        assertArrayEquals(plain.encodeToByteArray(), result.encodeToByteArray())
    }

    @Test fun missingResponseHeadersHaveActionableNames() {
        listOf("x-encryption-iv", "nonce", "timestamp").forEachIndexed { index, expected ->
            for (missing in listOf(null, "  ")) {
                val headers = mutableListOf<String?>(iv, "QZx7s2R0", "1735437600")
                headers[index] = missing
                val error = assertThrows(DecryptionHeaderMissingException::class.java) {
                    SuzhouBusDecryptor.decrypt(body, headers[0], headers[1], headers[2])
                }
                assertEquals(expected, error.header)
            }
        }
    }

    @Test fun rejectsNonBlockIv() {
        assertThrows(IllegalArgumentException::class.java) {
            SuzhouBusDecryptor.decrypt(body, "AQID", "a", "2")
        }
    }
}
