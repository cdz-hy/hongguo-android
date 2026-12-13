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

/** Exercise the real update model with offline manifests and isolated preferences. */
@OptIn(ExperimentalCoroutinesApi::class)
class StartupUpdateCheckTest {
    private val main = StandardTestDispatcher()
    private val stores = mutableListOf<ViewModelStore>()
    private val installedVersion = 11L

    @Before fun useTestMain() { Dispatchers.setMain(main) }
    @After fun clearModels() {
        stores.forEach { it.clear() }
        Dispatchers.resetMain()
    }

    private class TestApplication : Application() {
        override fun getApplicationContext(): Context = this
    }

    private fun update(version: Long = 12L, sdk: Int = 26) = AppUpdate(
        version, "fixture-$version", "https://github.com/cdz-hy/hongguo-android/releases/download/vfixture/app.apk",
        "a".repeat(64), 4096, sdk, "合成更新说明",
    )

    private fun provider(
        preferences: SharedPreferences,
        checkBeta: suspend () -> AppUpdate? = { null },
        check: suspend () -> AppUpdate,
    ): ViewModelProvider {
        val store = ViewModelStore().also(stores::add)
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                UpdateViewModel(
                    TestApplication(),
                    preferences,
                    check,
                    installedVersion,
                    36,
                    checkBetaManifest = checkBeta,
                ) as T
        }
        return ViewModelProvider(store, factory)
    }

    private fun model(
        preferences: SharedPreferences = MemoryPreferences(),
        checkBeta: suspend () -> AppUpdate? = { null },
        check: suspend () -> AppUpdate,
    ): UpdateViewModel = provider(preferences, checkBeta, check)[UpdateViewModel::class.java]

    @Test fun everyColdStartCanFindAReleasePublishedAfterAnEarlierCheckOnTheSameDay() = runTest {
        val preferences = MemoryPreferences()
        preferences.edit().putLong("last_attempt", System.currentTimeMillis()).apply()
        var calls = 0
        val first = model(preferences) { calls++; update(installedVersion) }
        runCurrent()
        assertEquals(1, calls)
        assertTrue(first.state.value.automaticChecksEnabled)
        assertFalse(first.state.value.visible)

        val nextColdStart = model(preferences) { calls++; update() }
        runCurrent()
        assertEquals(2, calls)
        assertTrue(nextColdStart.state.value.visible)
        assertEquals(12L, nextColdStart.state.value.update!!.versionCode)
    }

    @Test fun aRetainedModelAndForegroundCallbacksDoNotRepeatTheStartupRequest() = runTest {
        var calls = 0
        val provider = provider(MemoryPreferences()) { calls++; update(installedVersion) }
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
        val first = model(preferences) { calls++; update() }
        val second = model(preferences) { calls++; update() }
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

    @Test fun enablingThePreferenceAppliesToTheNextColdStartWithoutCreatingAnExtraCurrentRequest() = runTest {
        val preferences = MemoryPreferences()
        preferences.edit().putBoolean("automatic_checks", false).apply()
        var calls = 0
        val first = model(preferences) { calls++; update(installedVersion) }
        first.setAutomaticChecksEnabled(true)
        runCurrent()
        assertEquals(0, calls)
        assertTrue(first.state.value.automaticChecksEnabled)

        model(preferences) { calls++; update() }
        runCurrent()
        assertEquals(1, calls)
    }

    @Test fun manualTapsPromoteTheInFlightStartupCheckWithoutCancellationOrDuplicateRequests() = runTest {
        val response = CompletableDeferred<AppUpdate>()
        var calls = 0
        var cancellations = 0
        val model = model {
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

        response.complete(update(installedVersion))
        runCurrent()
        assertFalse(model.state.value.checking)
        assertTrue(model.state.value.visible)
        assertNull(model.state.value.update)
    }

    @Test fun backgroundFailuresAndUnsupportedReleasesStayQuietButManualFailuresRemainVisible() = runTest {
        var calls = 0
        val failure = model { calls++; throw IOException("UPDATE_CHECK_NETWORK_FAILED") }
        runCurrent()
        assertEquals(1, calls)
        assertFalse(failure.state.value.visible)
        assertFalse(failure.state.value.checking)
        assertNotNull(failure.state.value.error)

        failure.checkForUpdates()
        runCurrent()
        assertEquals(2, calls)
        assertTrue(failure.state.value.visible)
        assertNotNull(failure.state.value.error)

        val unsupported = model { update(sdk = 99) }
        runCurrent()
        assertFalse(unsupported.state.value.visible)
        assertNull(unsupported.state.value.update)
    }

    @Test fun disablingAutomaticChecksCancelsOnlyASilentRequestAndManualCheckingStillWorks() = runTest {
        val firstResponse = CompletableDeferred<AppUpdate>()
        var calls = 0
        var cancellations = 0
        val model = model {
            calls++
            if (calls == 1) {
                try { firstResponse.await() }
                catch (cancelled: CancellationException) { cancellations++; throw cancelled }
            } else update()
        }
        runCurrent()
        model.setAutomaticChecksEnabled(false)
        runCurrent()
        assertEquals(1, cancellations)
        assertFalse(model.state.value.visible)
        assertFalse(model.state.value.checking)
        firstResponse.complete(update())
        runCurrent()
        assertNull(model.state.value.update)

        model.checkForUpdates()
        runCurrent()
        assertEquals(2, calls)
        assertTrue(model.state.value.visible)
        assertEquals(12L, model.state.value.update!!.versionCode)
    }

    @Test fun disablingTheAutomaticPreferenceDoesNotCancelARequestAlreadyPromotedByTheUser() = runTest {
        val response = CompletableDeferred<AppUpdate>()
        var calls = 0
        val model = model { calls++; response.await() }
        runCurrent()
        model.checkForUpdates()
        model.setAutomaticChecksEnabled(false)
        response.complete(update())
        runCurrent()
        assertEquals(1, calls)
        assertFalse(model.state.value.automaticChecksEnabled)
        assertTrue(model.state.value.visible)
        assertEquals(12L, model.state.value.update!!.versionCode)
    }

    @Test fun betaRequiresOptInForStartupAndManualChecksAndTheChoicePersists() = runTest {
        val preferences = MemoryPreferences()
        var betaCalls = 0
        val betaCheck: suspend () -> AppUpdate = {
            betaCalls++
            update(14)
        }
        val first = model(preferences, betaCheck) { update() }
        runCurrent()
        first.checkForUpdates()
        runCurrent()
        assertFalse(first.state.value.betaUpdatesEnabled)
        assertEquals(0, betaCalls)
        assertEquals(12L, first.state.value.update?.versionCode)

        first.setBetaUpdatesEnabled(true)
        first.checkForUpdates()
        runCurrent()
        assertEquals(1, betaCalls)
        assertTrue(first.state.value.updateIsBeta)
        assertEquals(14L, first.state.value.update?.versionCode)

        val restarted = model(preferences, betaCheck) { update() }
        runCurrent()
        assertTrue(restarted.state.value.betaUpdatesEnabled)
        assertEquals(2, betaCalls)
        assertEquals(14L, restarted.state.value.update?.versionCode)
        restarted.setBetaUpdatesEnabled(false)
        assertFalse(restarted.state.value.visible)
        assertNull(restarted.state.value.update)
        restarted.checkForUpdates()
        runCurrent()
        assertEquals(2, betaCalls)
        assertEquals(12L, restarted.state.value.update?.versionCode)
    }

    @Test fun optInStillOffersStableWhenBetaIsOlderTiedIncompatibleOrUnavailable() = runTest {
        val preferences = MemoryPreferences().apply { edit().putBoolean("beta_updates", true).apply() }
        val candidates = listOf(update(12), update(13), update(14, sdk = 99), null)
        for (candidate in candidates) {
            val model = model(preferences, checkBeta = { candidate }) { update(13) }
            runCurrent()
            assertEquals(13L, model.state.value.update?.versionCode)
            assertFalse(model.state.value.updateIsBeta)
        }

        val failure = model(preferences, checkBeta = { throw IOException("Beta unavailable") }) { update(13) }
        runCurrent()
        assertEquals(13L, failure.state.value.update?.versionCode)
        assertNull(failure.state.value.error)
    }

    @Test fun optingOutDuringAManualCheckDiscardsALateBetaResult() = runTest {
        val preferences = MemoryPreferences().apply {
            edit().putBoolean("automatic_checks", false).putBoolean("beta_updates", true).apply()
        }
        val delayedBeta = CompletableDeferred<AppUpdate>()
        var betaCalls = 0
        val model = model(preferences, checkBeta = {
            betaCalls++
            withContext(NonCancellable) { delayedBeta.await() }
        }) { update(13) }
        model.checkForUpdates()
        runCurrent()
        assertEquals(1, betaCalls)
        assertTrue(model.state.value.checking)

        model.setBetaUpdatesEnabled(false)
        runCurrent()
        delayedBeta.complete(update(14))
        runCurrent()
        assertFalse(model.state.value.betaUpdatesEnabled)
        assertTrue(model.state.value.visible)
        assertEquals(13L, model.state.value.update?.versionCode)
        assertFalse(model.state.value.updateIsBeta)
    }

    @Test fun delayedAutomaticCheckWaitsUntilElapsedAndManualCheckRunsImmediately() = runTest {
        var calls = 0
        UpdateViewModel(
            TestApplication(),
            MemoryPreferences(),
            { calls++; update(installedVersion) },
            installedVersion,
            36,
            autoCheckDelayMs = UpdateViewModel.STARTUP_AUTO_CHECK_DELAY_MS,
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
            TestApplication(),
            MemoryPreferences(),
            { manualCalls++; update() },
            installedVersion,
            36,
            autoCheckDelayMs = UpdateViewModel.STARTUP_AUTO_CHECK_DELAY_MS,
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
            private val pending = linkedMapOf<String, Any?>()
            private var clearFirst = false
            private fun put(key: String?, value: Any?): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun putString(key: String?, value: String?) = put(key, value)
            override fun putStringSet(key: String?, values: MutableSet<String>?) = put(key, values?.toSet())
            override fun putBoolean(key: String?, value: Boolean) = put(key, value)
            override fun putInt(key: String?, value: Int) = put(key, value)
            override fun putLong(key: String?, value: Long) = put(key, value)
            override fun putFloat(key: String?, value: Float) = put(key, value)
            override fun remove(key: String?) = put(key, null)
            override fun clear(): SharedPreferences.Editor = apply { clearFirst = true }
            override fun commit(): Boolean {
                if (clearFirst) values.clear()
                pending.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
                return true
            }
            override fun apply() { commit() }
        }
    }
}
