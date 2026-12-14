package com.hongguo.download

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.hongguo.android.DramaCard
import com.hongguo.android.DramaDetail
import com.hongguo.android.Episode
import com.hongguo.android.HongguoApplication
import kotlinx.coroutines.flow.StateFlow

/**
 * UI state holder for offline drama downloads, gallery batch selection, and storage settings.
 */
internal class DownloadViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = (application as HongguoApplication).downloadRepository

    val state: StateFlow<DownloadUiState> = repository.state

    fun enqueueEpisodes(
        card: DramaCard,
        detail: DramaDetail,
        episodes: List<Episode>,
        quality: String = state.value.settings.defaultQuality,
        allowCellularOnce: Boolean = false,
    ) {
        repository.enqueueEpisodes(card, detail, episodes, quality, allowCellularOnce)
    }

    fun pauseEpisode(seriesId: String, episodeId: String) = repository.pauseEpisode(seriesId, episodeId)

    fun resumeEpisode(seriesId: String, episodeId: String) = repository.resumeEpisode(seriesId, episodeId)

    fun pauseAll() = repository.pauseAll()

    fun resumeAll() = repository.resumeAll()

    fun retryFailed(seriesId: String? = null) = repository.retryFailed(seriesId)

    fun pauseSeries(seriesId: String) = repository.pauseSeries(seriesId)

    fun resumeSeries(seriesId: String) = repository.resumeSeries(seriesId)

    fun allowCellularOnceAndResume() = repository.allowCellularOnceAndResume()

    fun cancelAndRemoveTask(seriesId: String, episodeId: String) =
        repository.cancelAndRemoveTask(seriesId, episodeId)

    fun clearQueue() = repository.clearQueue()

    fun deleteCompletedEpisodes(seriesId: String, episodeIds: Set<String>) =
        repository.deleteCompletedEpisodes(seriesId, episodeIds)

    fun deleteSeries(seriesId: String) = repository.deleteSeries(seriesId)

    fun updateSettings(transform: (DownloadSettings) -> DownloadSettings) = repository.updateSettings(transform)

    fun applyStorageLocation(
        mode: DownloadStorageMode,
        safTreeUri: String = "",
        safTreeLabel: String = "",
        migrateExisting: Boolean,
    ) = repository.applyStorageLocation(mode, safTreeUri, safTreeLabel, migrateExisting)

    fun previewSummary(mode: DownloadStorageMode): StorageRootSummary = repository.previewSummary(mode)

    fun reconcileMissingFiles() = repository.reconcileMissingFiles()

    /** Ask the repository for a measured size for a drama that has no completed episode yet. */
    fun requestSizeEstimate(seriesId: String, quality: String, episodes: List<Episode>) =
        repository.requestSizeEstimate(seriesId, quality, episodes)

    fun applyNomediaPolicy(enabled: Boolean) = repository.applyNomediaPolicy(enabled)

    fun refreshStorageSummary() = repository.refreshStorageSummary()

    fun consumeNotice() = repository.consumeNotice()

    fun showNotice(message: String) = repository.showNotice(message)

    fun dismissCellularConfirmation() = repository.dismissCellularConfirmation()

    fun allowCellularAndContinue() = repository.allowCellularAndContinue()

    fun queueWaitingWifiFromPrompt() = repository.queueWaitingWifiFromPrompt()

    fun dismissPermissionRequest() = repository.dismissPermissionRequest()

    fun retryPendingAfterPermissionGranted() = repository.retryPendingAfterPermissionGranted()

    fun fallbackPendingToAppExternal() = repository.fallbackPendingToAppExternal()

    fun applySafFallbackForPending(safTreeUri: String, safTreeLabel: String) =
        repository.applySafFallbackForPending(safTreeUri, safTreeLabel)
}
