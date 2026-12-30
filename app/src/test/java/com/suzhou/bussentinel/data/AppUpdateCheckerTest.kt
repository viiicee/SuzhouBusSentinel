package com.suzhou.bussentinel.data

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class AppUpdateCheckerTest {
    @Test
    fun comparesSemanticVersionsWithPrefixAndDebugSuffix() {
        assertTrue(AppUpdateChecker.compareVersions("1.9.0", "v1.10.0") < 0)
        assertTrue(AppUpdateChecker.compareVersions("1.12.0-debug", "v1.13.0") < 0)
        assertEquals(0, AppUpdateChecker.compareVersions("1.13.0-debug", "v1.13.0"))
        assertTrue(AppUpdateChecker.compareVersions("1.13.1", "v1.13.0") > 0)
    }

    @Test
    fun parsesGitHubReleaseAndPrefersReleaseApkAsset() {
        val sample = """
            {
              "tag_name": "v1.13.0",
              "name": "v1.13.0 深度体验升级",
              "body": "支持应用内更新与默认下车站",
              "html_url": "https://github.com/viiicee/SuzhouBusSentinel/releases/tag/v1.13.0",
              "assets": [
                {
                  "name": "SuzhouBusSentinel-1.13.0-debug.apk",
                  "size": 32000000,
                  "browser_download_url": "https://example.com/debug.apk"
                },
                {
                  "name": "SuzhouBusSentinel-1.13.0-release.apk",
                  "size": 4650000,
                  "browser_download_url": "https://example.com/release.apk"
                },
                {
                  "name": "SHA256SUMS-1.13.0.txt",
                  "size": 206,
                  "browser_download_url": "https://example.com/SHA256SUMS-1.13.0.txt"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdateChecker.parseReleaseJson(sample)
        assertEquals("v1.13.0", parsed.tagName)
        assertEquals("1.13.0", parsed.versionName)
        assertEquals("SuzhouBusSentinel-1.13.0-release.apk", parsed.apkName)
        assertEquals("https://example.com/release.apk", parsed.apkDownloadUrl)
        assertEquals("https://example.com/SHA256SUMS-1.13.0.txt", parsed.checksumUrl)
        assertEquals(4650000L, parsed.apkSizeBytes)
    }

    @Test
    fun parsesExpectedSha256AndHashesFilesAccurately() {
        val sums = """
            6bab2c0db578ee33d0dc146210dde852c30d902cb4b6c99cdaa1b58532748cb1  SuzhouBusSentinel-1.13.0-debug.apk
            67faff1a0afb087df333a9cee93701dae4792c6e179c830b69485216e7953ddb  SuzhouBusSentinel-1.13.0-release.apk
        """.trimIndent()
        assertEquals(
            "67faff1a0afb087df333a9cee93701dae4792c6e179c830b69485216e7953ddb",
            AppUpdateChecker.parseExpectedSha256(sums, "SuzhouBusSentinel-1.13.0-release.apk"),
        )
        assertNull(AppUpdateChecker.parseExpectedSha256(sums, "nonexistent.apk"))

        val temp = Files.createTempFile("sha_test", ".bin").toFile()
        try {
            temp.writeText("suzhou-bus-sentinel", Charsets.UTF_8)
            val hash = AppUpdateChecker.sha256Hex(temp)
            assertEquals(64, hash.length)
            assertEquals(hash, AppUpdateChecker.sha256Hex(temp))
        } finally {
            temp.delete()
        }
    }
}
