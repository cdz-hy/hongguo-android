package com.hongguo.android

import org.junit.Assert.*
import org.junit.Test
import java.net.URI

class UpdateSourcesTest {
    private val apk = "https://github.com/cdz-hy/hongguo-android/releases/download/v0.10.0/hongguo-lite-v0.10.0.apk"

    @Test fun releasesApiAndCanonicalApkUrlsAreBuiltAndValidatedSafely() {
        assertEquals(
            URI("https://api.github.com/repos/cdz-hy/hongguo-android/releases?per_page=10"),
            UpdateSources.releasesApiUri("cdz-hy/hongguo-android"),
        )
        assertEquals(
            URI("https://github.com/cdz-hy/hongguo-android/releases.atom"),
            UpdateSources.releasesAtomUri("cdz-hy/hongguo-android"),
        )
        assertEquals(
            URI("https://github.com/cdz-hy/hongguo-android/releases/expanded_assets/v0.10.0"),
            UpdateSources.expandedAssetsUri("cdz-hy/hongguo-android", "v0.10.0"),
        )
        try {
            UpdateSources.expandedAssetsUri("cdz-hy/hongguo-android", "../evil")
            fail("Invalid tag must fail")
        } catch (expected: IllegalArgumentException) {
            assertEquals("UPDATE_TAG_INVALID", expected.message)
        }
        assertEquals(
            URI(apk),
            UpdateSources.checkedReleaseApkUri(apk, expectedRepository = "cdz-hy/hongguo-android", expectedTag = "v0.10.0"),
        )
        assertEquals(URI(apk), UpdateSources.checkedReleaseUri(apk))
    }

    @Test fun canonicalReleaseUrlsAndSignedGithubAssetsAreAccepted() {
        for (url in listOf(
            apk,
            "https://release-assets.githubusercontent.com/asset/file?sig=public-test",
            "https://objects.githubusercontent.com/asset?download=1",
        )) {
            assertEquals(url, UpdateSources.checkedTransportUri(url).toString())
        }
    }

    @Test fun rejectsNonReleaseProxyAndArbitraryUrls() {
        for (url in listOf(
            "http://github.com/O/R/releases/download/v1/a.apk",
            "https://example.com/a",
            "https://github.com/O/R/blob/main/a.apk",
            "https://github.com/O/R/releases/download/v1/../a.apk",
            "https://github.com/O/R/releases/download/v1/a%2fb.apk",
            "$apk?secret=fixture",
            "$apk#part",
            "https://gh-proxy.com/$apk",
            "https://ghfast.top/$apk",
            "https://gh.monlor.com/$apk",
            "https://raw.githubusercontent.com/O/R/main/a.apk",
            "http://release-assets.githubusercontent.com/a",
        )) {
            reject { UpdateSources.checkedTransportUri(url) }
        }
        try {
            UpdateSources.checkedReleaseApkUri("https://github.com/cdz-hy/hongguo-android/releases/download/v0.10.0/file.zip")
            fail("Non-APK release URL must fail")
        } catch (expected: IllegalArgumentException) {
            assertEquals("UPDATE_APK_URL_INVALID", expected.message)
        }
    }

    @Test fun redirectsOnlyTargetApprovedGithubAndAssetHosts() {
        val initial = URI(apk)
        val tagged = "/cdz-hy/hongguo-android/releases/download/v0.10.1/hongguo-lite-v0.10.1.apk"
        assertEquals("https://github.com$tagged", UpdateSources.resolveRedirect(initial, tagged).toString())
        assertEquals(
            "https://release-assets.githubusercontent.com/asset/app.apk?sig=ok",
            UpdateSources.resolveRedirect(initial, "https://release-assets.githubusercontent.com/asset/app.apk?sig=ok").toString(),
        )
        reject { UpdateSources.resolveRedirect(initial, "//attacker.example/file.apk") }
        reject { UpdateSources.resolveRedirect(initial, "https://gh-proxy.com/$apk") }
    }

    @Test fun sanitizesEtagHeadersAgainstControlCharactersAndOverflow() {
        assertEquals("W/\"abc-123\"", UpdateSources.sanitizeEtag("  W/\"abc-123\"  "))
        assertNull(UpdateSources.sanitizeEtag(null))
        assertNull(UpdateSources.sanitizeEtag("   "))
        assertNull(UpdateSources.sanitizeEtag("\"bad\r\nHeader: 1\""))
        assertNull(UpdateSources.sanitizeEtag("\"" + "a".repeat(300) + "\""))
    }

    private fun reject(action: () -> Unit) {
        try {
            action()
            fail("Unsafe update route accepted")
        } catch (expected: IllegalArgumentException) {
            assertEquals("UPDATE_SOURCE_URL_INVALID", expected.message)
        }
    }
}
