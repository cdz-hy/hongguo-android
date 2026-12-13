package com.hongguo.android

import org.junit.Assert.*
import org.junit.Test
import java.net.URI

class UpdateSourcesTest {
    private val apk = "https://github.com/cdz-hy/hongguo-android/releases/download/v0.10.0/hongguo-lite-v0.10.0.apk"
    private val manifest = "https://github.com/cdz-hy/hongguo-android/releases/latest/download/update.json"

    @Test fun canonicalReleaseUrlsAndBetaApiUrlAreBuiltSafely() {
        assertEquals(URI(apk), UpdateSources.checkedReleaseUri(apk))
        assertEquals(URI(manifest), UpdateSources.checkedReleaseUri(manifest))
        assertEquals(
            "https://api.github.com/repos/cdz-hy/hongguo-android/releases?per_page=10",
            UpdateSources.betaReleaseListUrl("cdz-hy/hongguo-android"),
        )
    }

    @Test fun canonicalReleaseUrlsAndSignedGithubAssetsAreAccepted() {
        for (url in listOf(
            apk,
            manifest,
            "https://release-assets.githubusercontent.com/asset/file?sig=public-test",
            "https://objects.githubusercontent.com/asset?download=1",
        )) {
            assertEquals(url, UpdateSources.checkedTransportUri(url).toString())
        }
    }

    @Test fun rejectsNonReleaseProxyAndArbitraryUrls() {
        for (url in listOf(
            "http://github.com/O/R/releases/latest/download/update.json",
            "https://example.com/a",
            "https://github.com/O/R/blob/main/update.json",
            "https://github.com/O/R/releases/download/v1/../a.apk",
            "https://github.com/O/R/releases/download/v1/a%2fb.apk",
            "$apk?secret=fixture",
            "$apk#part",
            "https://gh-proxy.com/$apk",
            "https://ghfast.top/$manifest",
            "https://gh.monlor.com/$manifest",
            "https://raw.githubusercontent.com/O/R/main/update.json",
            "http://release-assets.githubusercontent.com/a",
        )) {
            reject { UpdateSources.checkedTransportUri(url) }
        }
    }

    @Test fun redirectsOnlyTargetApprovedGithubAndAssetHosts() {
        val initial = URI(manifest)
        val tagged = "/cdz-hy/hongguo-android/releases/download/v0.10.0/update.json"
        assertEquals("https://github.com$tagged", UpdateSources.resolveRedirect(initial, tagged).toString())
        assertEquals(
            "https://release-assets.githubusercontent.com/asset/update.json?sig=ok",
            UpdateSources.resolveRedirect(initial, "https://release-assets.githubusercontent.com/asset/update.json?sig=ok").toString(),
        )
        reject { UpdateSources.resolveRedirect(initial, "//attacker.example/file.apk") }
        reject { UpdateSources.resolveRedirect(initial, "https://gh-proxy.com/$apk") }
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
