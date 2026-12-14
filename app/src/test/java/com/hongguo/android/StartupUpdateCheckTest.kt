package com.hongguo.android

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException

/** Exercises UpdateViewModel with ETag caching, startup throttling, and Beta channel selection. */
@OptIn(ExperimentalCoroutinesApi::class)
class StartupUpdateCheckTest {
    private val main = StandardTestDispatcher()
    private val stores = mutableListOf<ViewModelStore>()
    private val installedName = "0.10.0"
    private val installedCode = 58L
    private val repo = "cdz-hy/hongguo-android"

    @Before fun useTestMain() { Dispatchers.setMain(main) }
    @After fun clearModels() {
        stores.forEach { it.clear() }
        Dispatchers.resetMain()
    }

    private class TestApplication : Application() {
        override fun getApplicationContext(): Context = this
    }

    private fun release(
        version: String = "0.10.1",
        beta: Boolean = false,
        sdk: Int? = null,
        code: Long? = null,
    ) = AppUpdate(
        versionName = version,
        apkUrl = "https://github.com/$repo/releases/download/v$version/hongguo-lite-v$version.apk",
        sha256 = "a".repeat(64),
        sizeBytes = 4096,
        notes = "合成更新说明",
        isBeta = beta,
        tagName = "v$version",
        versionCode = code,
        minSdk = sdk,
    )

    private fun outcome(
        stable: AppUpdate? = release(),
        beta: AppUpdate? = null,
        etag: String? = "W/\"etag-1\"",
    ): ReleaseCheckOutcome {
        val latest = listOfNotNull(stable, beta).maxByOrNull { ReleaseVersion.parse(it.versionName)!! }
        return ReleaseCheckOutcome(ReleaseCatalog(stable = stable, latestIncludingBeta = latest), etag = etag)
    }

    private fun provider(
        preferences: SharedPreferences,
        autoCheckCooldownMs: Long = UpdateViewModel.AUTO_CHECK_COOLDOWN_MS,
        nowMillis: () -> Long = { 1_000_000_000L },
        check: suspend (String?, ReleaseCatalog?) -> ReleaseCheckOutcome,
    ): ViewModelProvider {
        val store = ViewModelStore().also(stores::add)
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                UpdateViewModel(
                    application = TestApplication(),
                    preferences = preferences,
                    checkReleases = check,
                    installedVersionName = installedName,
                    installedVersionCode = installedCode,
                    deviceSdk = 36,
                    repository = repo,
                    autoCheckCooldownMs = autoCheckCooldownMs,
                    nowMillis = nowMillis,
                ) as T
        }
        return ViewModelProvider(store, factory)
    }

    private fun model(
        preferences: SharedPreferences = MemoryPreferences(),
        autoCheckCooldownMs: Long = UpdateViewModel.AUTO_CHECK_COOLDOWN_MS,
        nowMillis: () -> Long = { 1_000_000_000L },
        check: suspend (String?, ReleaseCatalog?) -> ReleaseCheckOutcome,
    ): UpdateViewModel = provider(preferences, autoCheckCooldownMs, nowMillis, check)[UpdateViewModel::class.java]

    @Test fun coldStartCooldownThrottlesRepeatedAutoChecksWhileManualAlwaysChecksWithEtag() = runTest {
        val preferences = MemoryPreferences()
        var now = 10_000_000_000L
        var calls = 0
        val receivedEtags = mutableListOf<String?>()
        val first = model(preferences, nowMillis = { now }) { etag, _ ->
            calls++
            receivedEtags += etag
            outcome(stable = release(installedName), etag = "W/\"v1\"")
        }
        runCurrent()
        assertEquals(1, calls)
        assertEquals(listOf<String?>(null), receivedEtags)
        assertFalse(first.state.value.visible)

        // Second cold start 1 hour later is throttled by the 6-hour cooldown.
        now += 60 * 60 * 1000L
        val throttled = model(preferences, nowMillis = { now }) { _, _ ->
            calls++
            outcome(stable = release("0.10.1"), etag = "W/\"v2\"")
        }
        runCurrent()
        assertEquals(1, calls)
        assertFalse(throttled.state.value.checking)

        // Manual check bypasses cooldown and passes the persisted ETag & cached catalog.
        var cachedPassed: ReleaseCatalog? = null
        val manualModel = model(preferences, nowMillis = { now }) { etag, cached ->
            calls++
            receivedEtags += etag
            cachedPassed = cached
            outcome(stable = release("0.10.1"), etag = "W/\"v2\"")
        }
        manualModel.checkForUpdates()
        runCurrent()
        assertEquals(2, calls)
        assertEquals("W/\"v1\"", receivedEtags.last())
        assertEquals(installedName, cachedPassed?.stable?.versionName)
        assertTrue(manualModel.state.value.visible)
        assertEquals("0.10.1", manualModel.state.value.update?.versionName)

        // Cold start after cooldown expires automatically checks again with the new ETag.
        now += UpdateViewModel.AUTO_CHECK_COOLDOWN_MS + 1L
        val afterCooldown = model(preferences, nowMillis = { now }) { etag, _ ->
            calls++
            receivedEtags += etag
            outcome(stable = release("0.10.2"), etag = "W/\"v3\"")
        }
        runCurrent()
        assertEquals(3, calls)
        assertEquals("W/\"v2\"", receivedEtags.last())
        assertTrue(afterCooldown.state.value.visible)
        assertEquals("0.10.2", afterCooldown.state.value.update?.versionName)
    }

    @Test fun aRetainedModelAndForegroundCallbacksDoNotRepeatTheStartupRequest() = runTest {
        var calls = 0
        val provider = provider(MemoryPreferences()) { _, _ -> calls++; outcome(stable = release(installedName)) }
        val retained = provider[UpdateViewModel::class.java]
        runCurrent()
        repeat(3) {
            assertSame(retained, provider[UpdateViewModel::class.java])
            retained.onResume(Activity())
        }
        runCurrent()
        assertEquals(1, calls)
        assertFalse(retained.state.value.visible)
    }

    @Test fun anExplicitDisabledPreferenceBlocksOnlyAutomaticChecksAndPersistsAcrossColdStarts() = runTest {
        val preferences = MemoryPreferences()
        preferences.edit().putBoolean("automatic_checks", false).apply()
        var calls = 0
        val first = model(preferences) { _, _ -> calls++; outcome() }
        val second = model(preferences) { _, _ -> calls++; outcome() }
        runCurrent()
        assertEquals(0, calls)
        assertFalse(first.state.value.automaticChecksEnabled)
        assertFalse(second.state.value.checking)

        first.checkForUpdates()
        runCurrent()
        assertEquals(1, calls)
        assertTrue(first.state.value.visible)
        assertNotNull(first.state.value.update)
    }

    @Test fun manualTapsPromoteTheInFlightStartupCheckWithoutCancellationOrDuplicateRequests() = runTest {
        val response = CompletableDeferred<ReleaseCheckOutcome>()
        var calls = 0
        var cancellations = 0
        val model = model { _, _ ->
            calls++
            try { response.await() }
            catch (cancelled: CancellationException) { cancellations++; throw cancelled }
        }
        runCurrent()
        assertTrue(model.state.value.checking)
        assertFalse(model.state.value.visible)
        repeat(3) { model.checkForUpdates() }
        runCurrent()
        assertEquals(1, calls)
        assertEquals(0, cancellations)
        assertTrue(model.state.value.visible)

        response.complete(outcome(stable = release(installedName)))
        runCurrent()
        assertFalse(model.state.value.checking)
        assertTrue(model.state.value.visible)
        assertNull(model.state.value.update)
    }

    @Test fun rateLimitAndNetworkErrorsStayQuietInBackgroundAndShowClearlyOnManualCheck() = runTest {
        var calls = 0
        val model = model { _, _ -> calls++; throw IOException("UPDATE_CHECK_RATE_LIMITED") }
        runCurrent()
        assertEquals(1, calls)
        assertFalse(model.state.value.visible)
        assertTrue(model.state.value.error.orEmpty().contains("上限"))

        model.checkForUpdates()
        runCurrent()
        assertEquals(2, calls)
        assertTrue(model.state.value.visible)
        assertTrue(model.state.value.error.orEmpty().contains("上限"))
    }

    @Test fun disablingAutomaticChecksCancelsOnlyASilentRequestAndNotAManuallyPromotedOne() = runTest {
        val silentGate = CompletableDeferred<ReleaseCheckOutcome>()
        var cancellations = 0
        val silent = model { _, _ ->
            try { silentGate.await() }
            catch (cancelled: CancellationException) { cancellations++; throw cancelled }
        }
        runCurrent()
        silent.setAutomaticChecksEnabled(false)
        runCurrent()
        assertEquals(1, cancellations)
        assertFalse(silent.state.value.checking)

        val promotedGate = CompletableDeferred<ReleaseCheckOutcome>()
        val promoted = model { _, _ -> promotedGate.await() }
        runCurrent()
        promoted.checkForUpdates()
        promoted.setAutomaticChecksEnabled(false)
        promotedGate.complete(outcome())
        runCurrent()
        assertTrue(promoted.state.value.visible)
        assertEquals("0.10.1", promoted.state.value.update?.versionName)
    }

    @Test fun betaChannelRequiresOptInAndFallsBackToStableWhenIncompatibleOrOlder() = runTest {
        val preferences = MemoryPreferences()
        val stable = release("0.10.1", beta = false)
        val beta = release("0.10.2-beta.1", beta = true)

        val first = model(preferences, autoCheckCooldownMs = 0L) { _, _ -> outcome(stable = stable, beta = beta) }
        runCurrent()
        assertFalse(first.state.value.betaUpdatesEnabled)
        assertFalse(first.state.value.updateIsBeta)
        assertEquals("0.10.1", first.state.value.update?.versionName)

        first.setBetaUpdatesEnabled(true)
        first.checkForUpdates()
        runCurrent()
        assertTrue(first.state.value.updateIsBeta)
        assertEquals("0.10.2-beta.1", first.state.value.update?.versionName)

        first.setBetaUpdatesEnabled(false)
        assertFalse(first.state.value.visible)
        assertNull(first.state.value.update)

        // Incompatible Beta falls back to compatible Stable when opted in.
        val betaPrefs = MemoryPreferences().apply { edit().putBoolean("beta_updates", true).apply() }
        val fallback = model(betaPrefs, autoCheckCooldownMs = 0L) { _, _ ->
            outcome(stable = stable, beta = release("0.10.2-beta.1", beta = true, sdk = 99))
        }
        runCurrent()
        assertEquals("0.10.1", fallback.state.value.update?.versionName)
        assertFalse(fallback.state.value.updateIsBeta)

        // Older Beta is outranked by newer Stable even when Beta is enabled.
        val olderBeta = model(betaPrefs, autoCheckCooldownMs = 0L) { _, _ ->
            outcome(stable = release("0.10.2", beta = false), beta = release("0.10.2-beta.1", beta = true))
        }
        runCurrent()
        assertEquals("0.10.2", olderBeta.state.value.update?.versionName)
        assertFalse(olderBeta.state.value.updateIsBeta)
    }

    @Test fun optingOutDuringAManualCheckDiscardsALateBetaResult() = runTest {
        val preferences = MemoryPreferences().apply {
            edit().putBoolean("automatic_checks", false).putBoolean("beta_updates", true).apply()
        }
        val firstGate = CompletableDeferred<ReleaseCheckOutcome>()
        var calls = 0
        val model = model(preferences, autoCheckCooldownMs = 0L) { _, _ ->
            calls++
            if (calls == 1) withContext(NonCancellable) { firstGate.await() }
            else outcome(stable = release("0.10.1", beta = false), beta = release("0.10.2-beta.1", beta = true))
        }
        model.checkForUpdates()
        runCurrent()
        assertEquals(1, calls)
        assertTrue(model.state.value.checking)

        model.setBetaUpdatesEnabled(false)
        runCurrent()
        firstGate.complete(outcome(stable = release("0.10.1", beta = false), beta = release("0.10.2-beta.1", beta = true)))
        runCurrent()
        assertFalse(model.state.value.betaUpdatesEnabled)
        assertTrue(model.state.value.visible)
        assertEquals("0.10.1", model.state.value.update?.versionName)
        assertFalse(model.state.value.updateIsBeta)
    }

    @Test fun delayedAutomaticCheckWaitsUntilElapsedAndManualCheckRunsImmediately() = runTest {
        var calls = 0
        UpdateViewModel(
            application = TestApplication(),
            preferences = MemoryPreferences(),
            checkReleases = { _, _ -> calls++; outcome(stable = release(installedName)) },
            installedVersionName = installedName,
            installedVersionCode = installedCode,
            deviceSdk = 36,
            repository = repo,
            autoCheckDelayMs = UpdateViewModel.STARTUP_AUTO_CHECK_DELAY_MS,
            autoCheckCooldownMs = 0L,
        )
        runCurrent()
        assertEquals(0, calls)
        advanceTimeBy(UpdateViewModel.STARTUP_AUTO_CHECK_DELAY_MS - 1L)
        runCurrent()
        assertEquals(0, calls)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(1, calls)

        var manualCalls = 0
        val manualModel = UpdateViewModel(
            application = TestApplication(),
            preferences = MemoryPreferences(),
            checkReleases = { _, _ -> manualCalls++; outcome() },
            installedVersionName = installedName,
            installedVersionCode = installedCode,
            deviceSdk = 36,
            repository = repo,
            autoCheckDelayMs = UpdateViewModel.STARTUP_AUTO_CHECK_DELAY_MS,
            autoCheckCooldownMs = 0L,
        )
        runCurrent()
        assertEquals(0, manualCalls)
        manualModel.checkForUpdates()
        runCurrent()
        assertEquals(1, manualCalls)
        assertTrue(manualModel.state.value.visible)
        advanceTimeBy(UpdateViewModel.STARTUP_AUTO_CHECK_DELAY_MS + 100L)
        runCurrent()
        assertEquals(1, manualCalls)
    }

    /** In-memory Android preferences; no app settings, timestamps or files are changed. */
    private class MemoryPreferences : SharedPreferences {
        private val values = linkedMapOf<String, Any>()
        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (values[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val updates = linkedMapOf<String, Any?>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) updates[key] = value }
            override fun putStringSet(key: String?, value: MutableSet<String>?) = apply { if (key != null) updates[key] = value?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) updates[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) updates[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) updates[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) updates[key] = value }
            override fun remove(key: String?) = apply { if (key != null) updates[key] = null }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) values.clear()
                updates.forEach { (k, v) -> if (v == null) values.remove(k) else values[k] = v }
            }
        }
    }
}
