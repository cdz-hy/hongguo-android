package com.hongguo.android

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hongguo.download.DownloadViewModel

/** Human readable name for a tree picked through the system folder picker. */
internal fun safTreeLabel(uri: Uri): String {
    val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull().orEmpty()
    val volume = docId.substringBefore(':', "")
    val path = docId.substringAfter(':', "")
    val root = if (volume.equals("primary", ignoreCase = true)) "内部存储" else volume.ifBlank { "外部存储" }
    return if (path.isBlank()) root else "$root / $path"
}

/** Launches the folder picker and keeps the granted tree readable/writable across restarts. */
@Composable
internal fun rememberSafFolderPicker(onPicked: (uri: String, label: String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            if (persistTreePermission(context, uri)) {
                onPicked(uri.toString(), safTreeLabel(uri))
            } else {
                android.widget.Toast.makeText(context, "无法获取该目录的持久读写权限，请重新选择其他目录", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
    return {
        runCatching { launcher.launch(null) }.onFailure {
            android.widget.Toast.makeText(context, "当前设备未提供系统文件夹选择器", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}

private fun persistTreePermission(context: Context, uri: Uri): Boolean = runCatching {
    context.contentResolver.takePersistableUriPermission(
        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
    )
    true
}.getOrDefault(false)

/** App-wide dialogs raised by the download queue: cellular confirmation and storage permission fallback. */
@Composable
internal fun DownloadHostDialogs(downloads: DownloadViewModel) {
    val state by downloads.state.collectAsStateWithLifecycle()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) downloads.retryPendingAfterPermissionGranted()
    }
    val pickFolder = rememberSafFolderPicker { uri, label -> downloads.applySafFallbackForPending(uri, label) }

    if (state.cellularConfirmationPending != null) {
        AlertDialog(
            onDismissRequest = downloads::dismissCellularConfirmation,
            title = { Text("当前未连接 Wi-Fi") },
            text = { Text("继续缓存将消耗移动流量。你也可以先加入队列，连上 Wi-Fi 后自动开始。") },
            confirmButton = { TextButton(onClick = downloads::allowCellularAndContinue) { Text("使用流量缓存") } },
            dismissButton = {
                Row2(
                    first = { TextButton(onClick = downloads::queueWaitingWifiFromPrompt) { Text("等待 Wi-Fi") } },
                    second = { TextButton(onClick = downloads::dismissCellularConfirmation) { Text("取消") } },
                )
            },
        )
    }
    if (state.permissionRequestPending != null) {
        AlertDialog(
            onDismissRequest = downloads::dismissPermissionRequest,
            title = { Text("需要存储权限") },
            text = { Text("保存到 Download/hongguo 需要存储权限。你可以授予权限，改用应用专属目录（无需权限），或选择一个自定义文件夹。") },
            confirmButton = {
                TextButton(onClick = { permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) }) { Text("授予权限") }
            },
            dismissButton = {
                Row2(
                    first = { TextButton(onClick = downloads::fallbackPendingToAppExternal) { Text("应用专属目录") } },
                    second = { TextButton(onClick = pickFolder) { Text("选择文件夹") } },
                )
            },
        )
    }
}

@Composable
private fun Row2(first: @Composable () -> Unit, second: @Composable () -> Unit) {
    androidx.compose.foundation.layout.Row {
        first()
        second()
    }
}
