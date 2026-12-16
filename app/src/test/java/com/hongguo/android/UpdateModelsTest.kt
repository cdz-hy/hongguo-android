package com.hongguo.android

import com.hongguo.api.util.Json
import org.junit.Assert.*
import org.junit.Test

class UpdateModelsTest {
    private val repository = "sample-owner/hongguo-android"
    private val hash = "aB".repeat(32)

    private fun asset(
        tag: String = "v0.10.1",
        name: String = "hongguo-lite-v0.10.1.apk",
        url: String = "https://github.com/$repository/releases/download/$tag/$name",
        size: Any? = 15_000_000,
        digest: Any? = "sha256:$hash",
        state: String = "uploaded",
    ): Map<String, Any?> = linkedMapOf(
        "name" to name,
        "state" to state,
        "size" to size,
        "browser_download_url" to url,
        "digest" to digest,
    )

    private fun release(
        tag: String = "v0.10.1",
        prerelease: Boolean = false,
        draft: Boolean = false,
        body: String? = "### 新增\n- 极简单文件更新",
        publishedAt: String = "2026-12-14T08:00:00Z",
        assets: List<Map<String, Any?>> = listOf(asset(tag = tag, name = "hongguo-lite-${tag.removePrefix("v")}.apk")),
    ): Map<String, Any?> = linkedMapOf(
        "tag_name" to tag,
        "prerelease" to prerelease,
        "draft" to draft,
        "body" to body,
        "published_at" to publishedAt,
        "assets" to assets,
    )

    @Test fun releaseVersionParsesAndOrdersStableAndPrereleaseCorrectly() {
        val versions = listOf(
            "v0.9.9",
            "0.10.0-alpha.1",
            "v0.10.0-beta.1",
            "v0.10.0-beta.2",
            "v0.10.0-beta.10",
            "v0.10.0-rc.1",
            "v0.10.0",
            "0.10.0.1",
            "v0.10.1-beta.1",
            "v0.10.1",
        ).map { requireNotNull(ReleaseVersion.parse(it)) }

        for (i in 0 until versions.lastIndex) {
            assertTrue("${versions[i].normalized} < ${versions[i + 1].normalized}", versions[i] < versions[i + 1])
        }
        assertEquals(0, ReleaseVersion.parse("v0.10.0")!!.compareTo(ReleaseVersion.parse("0.10.0.0")!!))
        assertFalse(ReleaseVersion.parse("v0.10.0")!!.isPrerelease)
        assertTrue(ReleaseVersion.parse("v0.10.1-beta.1")!!.isPrerelease)
        assertNull(ReleaseVersion.parse("invalid"))
        assertNull(ReleaseVersion.parse("v0.10.0-beta.0"))
        assertNull(ReleaseVersion.parse("v0.10.0+meta"))
    }

    @Test fun parsesStableAndBetaReleasesWithNativeSha256Digest() {
        val payload = Json.stringify(
            listOf(
                release(
                    tag = "v0.10.2-beta.1",
                    prerelease = true,
                    body = "Beta 测试版",
                    assets = listOf(asset(tag = "v0.10.2-beta.1", name = "hongguo-lite-v0.10.2-beta.1.apk")),
                ),
                release(
                    tag = "v0.10.1",
                    prerelease = false,
                    body = "正式版更新",
                    assets = listOf(asset(tag = "v0.10.1", name = "hongguo-lite-v0.10.1.apk")),
                ),
                release(
                    tag = "v0.10.3",
                    draft = true,
                    assets = listOf(asset(tag = "v0.10.3", name = "hongguo-lite-v0.10.3.apk")),
                ),
            ),
        )
        val catalog = GitHubReleaseCodec.parse(payload, repository)
        assertEquals("0.10.1", catalog.stable?.versionName)
        assertEquals(false, catalog.stable?.isBeta)
        assertEquals(hash.lowercase(), catalog.stable?.sha256)
        assertEquals("正式版更新", catalog.stable?.notes)

        assertEquals("0.10.2-beta.1", catalog.latestIncludingBeta?.versionName)
        assertEquals(true, catalog.latestIncludingBeta?.isBeta)
        assertEquals("Beta 测试版", catalog.latestIncludingBeta?.notes)
    }

    @Test fun prereleaseTagStillCountsAsBetaEvenIfPrereleaseFlagIsFalse() {
        val payload = Json.stringify(
            listOf(
                release(
                    tag = "v0.10.2-beta.1",
                    prerelease = false,
                    assets = listOf(asset(tag = "v0.10.2-beta.1", name = "hongguo-lite-v0.10.2-beta.1.apk")),
                ),
            ),
        )
        val catalog = GitHubReleaseCodec.parse(payload, repository)
        assertNull(catalog.stable)
        assertEquals("0.10.2-beta.1", catalog.latestIncludingBeta?.versionName)
        assertEquals(true, catalog.latestIncludingBeta?.isBeta)
    }

    @Test fun skipsAssetsWithoutValidNativeSha256OrFromForeignRepoOrMismatchedTag() {
        val badReleases = listOf(
            release(tag = "v0.10.5", assets = listOf(asset(tag = "v0.10.5", digest = null))),
            release(tag = "v0.10.4", assets = listOf(asset(tag = "v0.10.4", digest = "md5:${"a".repeat(32)}"))),
            release(tag = "v0.10.3", assets = listOf(asset(tag = "v0.10.3", digest = "sha256:${"z".repeat(64)}"))),
            release(tag = "v0.10.2", assets = listOf(asset(tag = "v0.10.2", url = "https://github.com/other/repo/releases/download/v0.10.2/a.apk"))),
            release(tag = "v0.10.1", assets = listOf(asset(tag = "v0.10.1", url = "https://github.com/$repository/releases/download/v0.9.0/a.apk"))),
            release(tag = "v0.10.0", assets = listOf(asset(tag = "v0.10.0", state = "starter"))),
            release(tag = "v0.9.9", assets = listOf(asset(tag = "v0.9.9", size = GitHubReleaseCodec.MAX_APK_BYTES + 1))),
        )
        val catalog = GitHubReleaseCodec.parse(Json.stringify(badReleases), repository)
        assertNull(catalog.stable)
        assertNull(catalog.latestIncludingBeta)
    }

    @Test fun prefersCanonicalReleaseApkAndIgnoresDebugOrUnsignedApks() {
        val tag = "v0.10.1"
        val payload = Json.stringify(
            listOf(
                release(
                    tag = tag,
                    assets = listOf(
                        asset(tag = tag, name = "hongguo-lite-v0.10.1-debug.apk"),
                        asset(tag = tag, name = "hongguo-lite-v0.10.1-release-unsigned.apk"),
                        asset(tag = tag, name = "hongguo-lite-v0.10.1.apk"),
                    ),
                ),
            ),
        )
        val catalog = GitHubReleaseCodec.parse(payload, repository)
        assertEquals("https://github.com/$repository/releases/download/$tag/hongguo-lite-v0.10.1.apk", catalog.stable?.apkUrl)
    }

    @Test fun rejectsInvalidRepositoryDepthAndOversizedPayload() {
        listOf("", "../repo", "/owner/repo", "owner/../repo", "owner/repo/extra", " owner/repo", "owner/repo?q=1").forEach {
            try {
                GitHubReleaseCodec.parse("[]", it)
                fail("Invalid repository must fail")
            } catch (error: IllegalArgumentException) {
                assertEquals("UPDATE_REPOSITORY_INVALID", error.message)
            }
        }
        try {
            GitHubReleaseCodec.parse("[".repeat(17) + "]".repeat(17), repository)
            fail("Deep nesting must fail")
        } catch (error: IllegalArgumentException) {
            assertEquals("UPDATE_RELEASES_TOO_DEEP", error.message)
        }
        try {
            GitHubReleaseCodec.parse(" ".repeat(GitHubReleaseCodec.MAX_RELEASES_BYTES + 1), repository)
            fail("Oversized payload must fail")
        } catch (error: IllegalArgumentException) {
            assertEquals("UPDATE_RELEASES_TOO_LARGE", error.message)
        }
    }

    @Test fun compactCacheRoundTripRevalidatesRepositoryAndSecurityBounds() {
        val payload = Json.stringify(
            listOf(
                release(tag = "v0.10.1", prerelease = false, assets = listOf(asset(tag = "v0.10.1", name = "hongguo-lite-v0.10.1.apk"))),
                release(tag = "v0.10.2-beta.1", prerelease = true, assets = listOf(asset(tag = "v0.10.2-beta.1", name = "hongguo-lite-v0.10.2-beta.1.apk"))),
            ),
        )
        val catalog = GitHubReleaseCodec.parse(payload, repository)
        val encoded = GitHubReleaseCodec.encodeCache(catalog)
        val decoded = GitHubReleaseCodec.decodeCache(encoded, repository)
        assertEquals(catalog, decoded)
        // Re-validating against a different repository rejects foreign cached URLs.
        assertNull(GitHubReleaseCodec.decodeCache(encoded, "other-owner/hongguo-android"))
    }

    @Test fun newerComparisonUsesVersionNameOrExplicitVersionCode() {
        val fromApi = AppUpdate(
            versionName = "0.10.1",
            apkUrl = "https://github.com/$repository/releases/download/v0.10.1/hongguo-lite-v0.10.1.apk",
            sha256 = hash.lowercase(),
            sizeBytes = 1000,
            notes = "",
        )
        assertTrue(fromApi.isNewerThan("0.10.0"))
        assertTrue(fromApi.isNewerThan("0.10.1-beta.2"))
        assertFalse(fromApi.isNewerThan("0.10.1"))
        assertFalse(fromApi.isNewerThan("0.10.2"))

        val withCode = fromApi.copy(versionCode = 59L)
        assertTrue(withCode.isNewerThan("9.9.9", installedVersionCode = 58L))
        assertFalse(withCode.isNewerThan("0.0.1", installedVersionCode = 59L))
    }

    @Test fun parsesGitHubAtomFeedAndExpandedAssetsWithNativeSha256() {
        val atom = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <updated>2026-12-14T08:00:00Z</updated>
                <link rel="alternate" type="text/html" href="https://github.com/$repository/releases/tag/v0.10.2-beta.1"/>
                <title>v0.10.2-beta.1</title>
                <content type="html">&lt;h3&gt;新增&lt;/h3&gt;&lt;ul&gt;&lt;li&gt;测试 &amp;amp; 校验&lt;/li&gt;&lt;/ul&gt;</content>
              </entry>
              <entry>
                <updated>2026-12-13T06:20:21Z</updated>
                <link rel="alternate" type="text/html" href="https://github.com/$repository/releases/tag/v0.10.1"/>
                <title>v0.10.1</title>
                <content type="html">&lt;h3&gt;修复&lt;/h3&gt;&lt;ul&gt;&lt;li&gt;正式版修复&lt;/li&gt;&lt;/ul&gt;</content>
              </entry>
              <entry>
                <updated>2026-12-14T09:00:00Z</updated>
                <link rel="alternate" type="text/html" href="https://github.com/other/repo/releases/tag/v9.9.9"/>
                <title>v9.9.9</title>
              </entry>
            </feed>
        """.trimIndent()
        val stubs = GitHubReleaseWebCodec.parseAtom(atom, repository)
        assertEquals(listOf("v0.10.2-beta.1", "v0.10.1"), stubs.map { it.tagName })
        assertTrue(stubs[0].isBeta)
        assertFalse(stubs[1].isBeta)
        assertEquals("### 新增\n- 测试 & 校验", stubs[0].notes)
        assertEquals("### 修复\n- 正式版修复", stubs[1].notes)

        val expandedHtml = """
            <ul>
              <li>
                <a href="/$repository/releases/download/v0.10.1/hongguo-lite-v0.10.1-source.zip">source</a>
                <span>sha256:${"1".repeat(64)}</span>
              </li>
              <li>
                <a href="/$repository/releases/download/v0.10.1/hongguo-lite-v0.10.1-debug.apk">debug</a>
                <span>sha256:${"2".repeat(64)}</span>
              </li>
              <li>
                <a href="/$repository/releases/download/v0.10.1/hongguo-lite-v0.10.1.apk">release</a>
                <span class="Truncate-text">sha256:$hash</span>
              </li>
              <li>
                <a href="/other/repo/releases/download/v0.10.1/evil.apk">evil</a>
                <span>sha256:${"3".repeat(64)}</span>
              </li>
            </ul>
        """.trimIndent()
        val asset = requireNotNull(GitHubReleaseWebCodec.parseExpandedAssets(expandedHtml, repository, "v0.10.1", "0.10.1"))
        assertEquals("hongguo-lite-v0.10.1.apk", asset.name)
        assertEquals("https://github.com/$repository/releases/download/v0.10.1/hongguo-lite-v0.10.1.apk", asset.url)
        assertEquals(hash.lowercase(), asset.sha256)

        // An APK item without GitHub's native sha256 digest must be rejected.
        val missingDigestHtml = """<ul><li><a href="/$repository/releases/download/v0.10.1/hongguo-lite-v0.10.1.apk">a</a></li></ul>"""
        assertNull(GitHubReleaseWebCodec.parseExpandedAssets(missingDigestHtml, repository, "v0.10.1", "0.10.1"))
    }
}
