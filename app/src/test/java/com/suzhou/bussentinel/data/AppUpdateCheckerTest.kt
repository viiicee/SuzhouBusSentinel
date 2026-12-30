package com.suzhou.bussentinel.data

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
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdateChecker.parseReleaseJson(sample)
        assertEquals("v1.13.0", parsed.tagName)
        assertEquals("1.13.0", parsed.versionName)
        assertEquals("SuzhouBusSentinel-1.13.0-release.apk", parsed.apkName)
        assertEquals("https://example.com/release.apk", parsed.apkDownloadUrl)
        assertEquals(4650000L, parsed.apkSizeBytes)
    }
}
