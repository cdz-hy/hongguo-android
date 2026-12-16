package com.hongguo.download

import android.Manifest
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream

internal data class ExportedOfflineFile(
    val storageMode: DownloadStorageMode,
    val fileUri: String,
    val filePath: String,
    val fileName: String,
    val fileSizeBytes: Long,
)

internal class StoragePermissionRequiredException(message: String) : IOException(message)
internal class SafTreeUnavailableException(message: String) : IOException(message)

internal class OfflineStorageBackend(context: Context) {
    private val app = context.applicationContext
    private val resolver: ContentResolver = app.contentResolver
    private val safLock = Any()

    private companion object {
        /** `MediaStore.MediaColumns.DATE_EXPIRES` (API 30) as a literal so API 29 compiles unchanged. */
        const val DATE_EXPIRES = "date_expires"
    }

    fun hasPublicDownloadsPermission(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(app, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED

    fun appOfflineRoot(): File {
        val external = app.getExternalFilesDir("offline_dramas")
        val root = external ?: File(app.filesDir, "offline_dramas")
        if (!root.exists()) root.mkdirs()
        return root
    }

    @Suppress("DEPRECATION")
    private fun legacyPublicHongguoRoot(): File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "hongguo")

    fun summary(settings: DownloadSettings): StorageRootSummary {
        return when (settings.storageMode) {
            DownloadStorageMode.PUBLIC_DOWNLOADS -> {
                val permissionNeeded = !hasPublicDownloadsPermission()
                val probe = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    app.getExternalFilesDir(null) ?: app.filesDir
                } else {
                    @Suppress("DEPRECATION")
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                }
                StorageRootSummary(
                    mode = DownloadStorageMode.PUBLIC_DOWNLOADS,
                    displayPath = "内部存储 / Download / hongguo",
                    availableBytes = availableBytes(probe),
                    writable = !permissionNeeded,
                    permissionRequired = permissionNeeded,
                )
            }
            DownloadStorageMode.APP_EXTERNAL -> {
                val root = appOfflineRoot()
                StorageRootSummary(
                    mode = DownloadStorageMode.APP_EXTERNAL,
                    displayPath = "应用专属离线目录 (Android/data/.../offline_dramas)",
                    availableBytes = availableBytes(root),
                    writable = root.isDirectory && root.canWrite(),
                    permissionRequired = false,
                )
            }
            DownloadStorageMode.SAF_TREE -> {
                val uri = settings.safTreeUri.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
                val writable = uri != null && hasPersistedSafAccess(uri)
                val probe = resolveSafStorageProbe(uri) ?: app.getExternalFilesDir(null) ?: app.filesDir
                StorageRootSummary(
                    mode = DownloadStorageMode.SAF_TREE,
                    displayPath = settings.safTreeLabel.ifBlank { "自定义目录 (未授权)" },
                    availableBytes = availableBytes(probe),
                    writable = writable,
                    permissionRequired = !writable,
                )
            }
        }
    }

    fun availableBytesFor(settings: DownloadSettings): Long = summary(settings).availableBytes

    fun ensureReadyForEnqueue(settings: DownloadSettings): StorageRootSummary {
        val info = summary(settings)
        if (settings.storageMode == DownloadStorageMode.PUBLIC_DOWNLOADS && info.permissionRequired) {
            throw StoragePermissionRequiredException("需要存储权限才能写入 Download/hongguo 文件夹")
        }
        if (settings.storageMode == DownloadStorageMode.SAF_TREE && !info.writable) {
            throw SafTreeUnavailableException("自定义缓存目录权限已失效，请重新选择目录")
        }
        return info
    }

    fun exportFile(
        sourceFile: File,
        folderName: String,
        fileName: String,
        settings: DownloadSettings,
        replaceRecord: EpisodeDownloadRecord? = null,
        isCancelled: () -> Boolean = { false },
    ): ExportedOfflineFile {
        if (!sourceFile.isFile || sourceFile.length() <= 0L) {
            throw IOException("待导出视频文件不存在")
        }
        val expectedBytes = sourceFile.length()
        return when (settings.storageMode) {
            DownloadStorageMode.PUBLIC_DOWNLOADS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    exportToMediaStoreDownloads(
                        sourceFile = sourceFile,
                        expectedBytes = expectedBytes,
                        folderName = folderName,
                        fileName = fileName,
                        hideFromGallery = settings.createNomedia,
                        replaceRecord = replaceRecord,
                        isCancelled = isCancelled,
                    )
                } else {
                    if (!hasPublicDownloadsPermission()) {
                        throw StoragePermissionRequiredException("未授予外部存储写入权限")
                    }
                    exportToDirectory(
                        root = legacyPublicHongguoRoot(),
                        mode = DownloadStorageMode.PUBLIC_DOWNLOADS,
                        sourceFile = sourceFile,
                        expectedBytes = expectedBytes,
                        folderName = folderName,
                        fileName = fileName,
                        createNomedia = settings.createNomedia,
                        scanPublic = !settings.createNomedia,
                        replaceRecord = replaceRecord,
                        isCancelled = isCancelled,
                    )
                }
            }
            DownloadStorageMode.APP_EXTERNAL -> {
                exportToDirectory(
                    root = appOfflineRoot(),
                    mode = DownloadStorageMode.APP_EXTERNAL,
                    sourceFile = sourceFile,
                    expectedBytes = expectedBytes,
                    folderName = folderName,
                    fileName = fileName,
                    createNomedia = settings.createNomedia,
                    scanPublic = false,
                    replaceRecord = replaceRecord,
                    isCancelled = isCancelled,
                )
            }
            DownloadStorageMode.SAF_TREE -> {
                exportToSafTree(
                    treeUriString = settings.safTreeUri,
                    sourceFile = sourceFile,
                    expectedBytes = expectedBytes,
                    folderName = folderName,
                    fileName = fileName,
                    createNomedia = settings.createNomedia,
                    replaceRecord = replaceRecord,
                    isCancelled = isCancelled,
                )
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun exportToMediaStoreDownloads(
        sourceFile: File,
        expectedBytes: Long,
        folderName: String,
        fileName: String,
        hideFromGallery: Boolean,
        replaceRecord: EpisodeDownloadRecord?,
        isCancelled: () -> Boolean,
    ): ExportedOfflineFile {
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/hongguo/$folderName/"
        // Remove any previous same-name entry (including IS_PENDING rows) after sourceFile is verified,
        // so MediaStore does not auto-rename the replacement to "第01集 (1).mp4".
        replaceRecord?.let { deleteRecordFile(it) }
        deleteMatchingMediaStoreRow(relativePath, fileName)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "video/mp4")
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("无法在 Download/hongguo 创建媒体文件")

        var committed = false
        try {
            resolver.openOutputStream(itemUri, "w")?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    copyWithCancel(input, out, isCancelled)
                }
                out.flush()
            } ?: throw IOException("无法打开 Download/hongguo 输出流")

            val commitValues = ContentValues().apply {
                // A row left pending is visible to this app only, which is how 隐藏出相册 works.
                put(MediaStore.Downloads.IS_PENDING, if (hideFromGallery) 1 else 0)
                if (hideFromGallery) put(DATE_EXPIRES, Long.MAX_VALUE)
            }
            resolver.update(itemUri, commitValues, null, null)
            committed = true
            val actualSize = queryContentSize(itemUri).takeIf { it > 0L } ?: expectedBytes
            return ExportedOfflineFile(
                storageMode = DownloadStorageMode.PUBLIC_DOWNLOADS,
                fileUri = itemUri.toString(),
                filePath = "",
                fileName = fileName,
                fileSizeBytes = actualSize,
            )
        } finally {
            if (!committed) {
                runCatching { resolver.delete(itemUri, null, null) }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun queryDownloadsIncludingPending(
        projection: Array<String>,
        selection: String,
        args: Array<String>,
    ) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val queryArgs = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, queryArgs, null)
    } else {
        @Suppress("DEPRECATION")
        val uri = MediaStore.setIncludePending(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
        resolver.query(uri, projection, selection, args, null)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun deleteMatchingMediaStoreRow(relativePath: String, displayName: String) {
        val projection = arrayOf(MediaStore.Downloads._ID)
        val selection = "${MediaStore.Downloads.RELATIVE_PATH} = ? AND ${MediaStore.Downloads.DISPLAY_NAME} = ?"
        val args = arrayOf(relativePath, displayName)
        runCatching {
            queryDownloadsIncludingPending(projection, selection, args)?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Downloads._ID)
                while (cursor.moveToNext()) {
                    if (idCol >= 0) {
                        val id = cursor.getLong(idCol)
                        val uri = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString())
                        runCatching { resolver.delete(uri, null, null) }
                    }
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    fun cleanupStalePendingDownloads(keepUris: Set<String> = emptySet()) {
        val projection = arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.RELATIVE_PATH)
        val selection = "${MediaStore.Downloads.IS_PENDING} = 1 AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("${Environment.DIRECTORY_DOWNLOADS}/hongguo/%")
        runCatching {
            queryDownloadsIncludingPending(projection, selection, args)?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Downloads._ID)
                while (cursor.moveToNext()) {
                    if (idCol >= 0) {
                        val id = cursor.getLong(idCol)
                        val uri = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString())
                        if (uri.toString() in keepUris) continue
                        runCatching { resolver.delete(uri, null, null) }
                    }
                }
            }
        }
    }

    private fun exportToDirectory(
        root: File,
        mode: DownloadStorageMode,
        sourceFile: File,
        expectedBytes: Long,
        folderName: String,
        fileName: String,
        createNomedia: Boolean,
        scanPublic: Boolean,
        replaceRecord: EpisodeDownloadRecord?,
        isCancelled: () -> Boolean,
    ): ExportedOfflineFile {
        val dir = File(root, folderName)
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("无法创建缓存目录：${dir.absolutePath}")
        }
        syncNomediaFile(dir, createNomedia)

        val target = File(dir, fileName)
        val temp = File(dir, ".$fileName.part")
        if (temp.exists()) temp.delete()

        var moved = false
        try {
            FileInputStream(sourceFile).use { input ->
                FileOutputStream(temp).use { out ->
                    copyWithCancel(input, out, isCancelled)
                    out.fd.sync()
                }
            }
            if (target.exists() && !target.delete()) {
                throw IOException("无法替换原有缓存文件")
            }
            if (!temp.renameTo(target)) {
                throw IOException("无法写入目标缓存文件")
            }
            moved = true
            replaceRecord?.takeIf { it.filePath != target.absolutePath }?.let { deleteRecordFile(it) }
            if (scanPublic) {
                runCatching {
                    MediaScannerConnection.scanFile(app, arrayOf(target.absolutePath), arrayOf("video/mp4"), null)
                }
            }
            return ExportedOfflineFile(
                storageMode = mode,
                fileUri = "",
                filePath = target.absolutePath,
                fileName = fileName,
                fileSizeBytes = target.length().takeIf { it > 0L } ?: expectedBytes,
            )
        } finally {
            if (!moved) runCatching { temp.delete() }
        }
    }

    private fun exportToSafTree(
        treeUriString: String,
        sourceFile: File,
        expectedBytes: Long,
        folderName: String,
        fileName: String,
        createNomedia: Boolean,
        replaceRecord: EpisodeDownloadRecord?,
        isCancelled: () -> Boolean,
    ): ExportedOfflineFile {
        val treeUri = treeUriString.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
            ?: throw SafTreeUnavailableException("自定义目录未设置")
        if (!hasPersistedSafAccess(treeUri)) {
            throw SafTreeUnavailableException("自定义目录访问权限已失效，请重新授权")
        }

        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        val dramaDirUri = synchronized(safLock) {
            val hongguoDirUri = ensureSafChildDirectory(treeUri, rootDocUri, "hongguo")
            val dir = ensureSafChildDirectory(treeUri, hongguoDirUri, folderName)
            syncSafNomedia(treeUri, dir, createNomedia)
            dir
        }

        // Delete any existing same-name SAF file after sourceFile is verified so DocumentsProvider does not create "(1)" duplicates.
        replaceRecord?.let { deleteRecordFile(it) }
        findSafChild(treeUri, dramaDirUri, fileName)?.let { existingUri ->
            runCatching { DocumentsContract.deleteDocument(resolver, existingUri) }
        }
        val createdUri = DocumentsContract.createDocument(resolver, dramaDirUri, "video/mp4", fileName)
            ?: throw IOException("无法在自定义目录创建视频文件")
        var completed = false
        try {
            resolver.openOutputStream(createdUri, "w")?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    copyWithCancel(input, out, isCancelled)
                }
                out.flush()
            } ?: throw IOException("无法写入自定义目录文件")
            completed = true
            val actualSize = queryContentSize(createdUri).takeIf { it > 0L } ?: expectedBytes
            return ExportedOfflineFile(
                storageMode = DownloadStorageMode.SAF_TREE,
                fileUri = createdUri.toString(),
                filePath = "",
                fileName = fileName,
                fileSizeBytes = actualSize,
            )
        } finally {
            if (!completed) runCatching { DocumentsContract.deleteDocument(resolver, createdUri) }
        }
    }

    fun isReadable(record: EpisodeDownloadRecord): Boolean {
        if (record.status != DownloadTaskStatus.COMPLETED) return false
        if (record.filePath.isNotBlank()) {
            val file = File(record.filePath)
            return file.isFile && file.canRead() && file.length() > 0L
        }
        val uriString = record.fileUri.takeIf { it.isNotBlank() } ?: return false
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        return runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { fd ->
                fd.length != 0L
            } ?: false
        }.getOrDefault(false)
    }

    fun deleteRecordFile(record: EpisodeDownloadRecord) {
        if (record.filePath.isNotBlank()) {
            val file = File(record.filePath)
            val parent = file.parentFile
            runCatching { file.delete() }
            cleanupEmptyFolder(parent)
        }
        if (record.fileUri.isNotBlank()) {
            val uri = runCatching { Uri.parse(record.fileUri) }.getOrNull() ?: return
            runCatching {
                if (DocumentsContract.isDocumentUri(app, uri)) {
                    DocumentsContract.deleteDocument(resolver, uri)
                } else {
                    resolver.delete(uri, null, null)
                }
            }
        }
    }

    fun migrateRecord(
        record: EpisodeDownloadRecord,
        targetSettings: DownloadSettings,
        isCancelled: () -> Boolean = { false },
    ): EpisodeDownloadRecord {
        if (!isReadable(record)) throw IOException("原缓存文件已缺失，无法迁移")
        val tempDir = File(app.cacheDir, "offline-dl-migrate").apply { mkdirs() }
        val tempFile = File.createTempFile("migrate-", ".mp4", tempDir)
        return try {
            openInputStream(record).use { input ->
                FileOutputStream(tempFile).use { out ->
                    copyWithCancel(input, out, isCancelled)
                    out.fd.sync()
                }
            }
            val exported = exportFile(
                sourceFile = tempFile,
                folderName = record.folderName.ifBlank { sanitizeFolderName(record.seriesId, record.seriesId) },
                fileName = record.fileName.ifBlank { formatEpisodeFileName(record.episodeIndex, record.episodeIndex) },
                settings = targetSettings,
                replaceRecord = null,
                isCancelled = isCancelled,
            )
            val sameTarget = (exported.filePath.isNotBlank() && exported.filePath == record.filePath) ||
                (exported.fileUri.isNotBlank() && exported.fileUri == record.fileUri)
            if (!sameTarget) {
                deleteRecordFile(record)
            }
            record.copy(
                storageMode = exported.storageMode,
                fileUri = exported.fileUri,
                filePath = exported.filePath,
                fileName = exported.fileName,
                fileSizeBytes = exported.fileSizeBytes,
                updatedAt = System.currentTimeMillis(),
            )
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    private fun openInputStream(record: EpisodeDownloadRecord): InputStream {
        if (record.filePath.isNotBlank()) {
            return FileInputStream(File(record.filePath))
        }
        val uri = Uri.parse(record.fileUri)
        return resolver.openInputStream(uri) ?: throw IOException("无法读取旧缓存文件")
    }

    private fun cleanupEmptyFolder(dir: File?) {
        if (dir == null || !dir.isDirectory) return
        val files = dir.listFiles() ?: return
        val onlyNomedia = files.isEmpty() || (files.size == 1 && files[0].name == ".nomedia")
        if (onlyNomedia) {
            files.forEach { runCatching { it.delete() } }
            runCatching { dir.delete() }
        }
    }

    private fun syncNomediaFile(dir: File, enabled: Boolean) {
        val nomedia = File(dir, ".nomedia")
        if (enabled) {
            if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
        } else if (nomedia.exists()) {
            runCatching { nomedia.delete() }
        }
    }

    /**
     * Applies the 隐藏出相册 switch to files that already exist, not only to future downloads.
     * MediaStore rows are marked pending to hide them (other apps cannot see pending rows) and made
     * visible again on request; other storage modes toggle a real `.nomedia` file per drama folder.
     */
    fun applyNomediaPolicy(
        settings: DownloadSettings,
        records: Collection<EpisodeDownloadRecord>,
        enabled: Boolean,
    ): Boolean {
        val modes = buildSet {
            add(settings.storageMode)
            records.forEach { add(it.storageMode) }
        }
        var allOk = true
        for (mode in modes) {
            val modeRecords = records.filter { it.storageMode == mode }
            val ok = when (mode) {
                DownloadStorageMode.PUBLIC_DOWNLOADS -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        modeRecords.filter { it.fileUri.startsWith("content://media") }
                            .map { setMediaStorePending(it.fileUri, enabled) }
                            .all { it }
                    } else {
                        if (!hasPublicDownloadsPermission()) {
                            mode != settings.storageMode
                        } else {
                            val root = legacyPublicHongguoRoot()
                            if (root.isDirectory) {
                                syncNomediaFile(root, enabled)
                                root.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
                                    syncNomediaFile(dir, enabled)
                                    if (!enabled) rescanDirectory(dir)
                                }
                            }
                            true
                        }
                    }
                }
                DownloadStorageMode.APP_EXTERNAL -> {
                    val root = appOfflineRoot()
                    syncNomediaFile(root, enabled)
                    root.listFiles()?.filter { it.isDirectory }?.forEach { syncNomediaFile(it, enabled) }
                    true
                }
                DownloadStorageMode.SAF_TREE -> {
                    val treeUri = settings.safTreeUri.takeIf { it.isNotBlank() }
                        ?.let { runCatching { Uri.parse(it) }.getOrNull() }
                    if (treeUri == null || !hasPersistedSafAccess(treeUri)) {
                        mode != settings.storageMode
                    } else {
                        synchronized(safLock) {
                            val rootDoc = DocumentsContract.buildDocumentUriUsingTree(
                                treeUri, DocumentsContract.getTreeDocumentId(treeUri),
                            )
                            val hongguoDir = findSafChild(
                                treeUri, rootDoc, "hongguo", DocumentsContract.Document.MIME_TYPE_DIR,
                            )
                            if (hongguoDir != null) {
                                modeRecords.map { it.folderName }.filter { it.isNotBlank() }.distinct().forEach { folder ->
                                    findSafChild(treeUri, hongguoDir, folder, DocumentsContract.Document.MIME_TYPE_DIR)
                                        ?.let { syncSafNomedia(treeUri, it, enabled) }
                                }
                            }
                        }
                        true
                    }
                }
            }
            if (!ok) allOk = false
        }
        return allOk
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun setMediaStorePending(uriString: String, pending: Boolean): Boolean {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, if (pending) 1 else 0)
            // Pending rows expire after a week unless refreshed; the cache must outlive that.
            if (pending) put(DATE_EXPIRES, Long.MAX_VALUE)
        }
        return runCatching { resolver.update(uri, values, null, null) > 0 }.getOrDefault(false)
    }

    /** Removes the `.nomedia` marker on API 26–28 and asks the scanner to list the files again. */
    private fun rescanDirectory(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile && it.name != ".nomedia" } ?: return
        if (files.isEmpty()) return
        runCatching {
            MediaScannerConnection.scanFile(
                app,
                files.map { it.absolutePath }.toTypedArray(),
                files.map { "video/mp4" }.toTypedArray(),
                null,
            )
        }
    }

    private fun hasPersistedSafAccess(uri: Uri): Boolean {
        val persisted = resolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
        if (!persisted) return false
        return runCatching {
            val docId = DocumentsContract.getTreeDocumentId(uri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(uri, docId)
            resolver.query(docUri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use {
                it.moveToFirst()
            } ?: false
        }.getOrDefault(false)
    }

    private fun ensureSafChildDirectory(treeUri: Uri, parentDocUri: Uri, name: String): Uri {
        findSafChild(treeUri, parentDocUri, name, mimeFilter = DocumentsContract.Document.MIME_TYPE_DIR)?.let { return it }
        return DocumentsContract.createDocument(
            resolver,
            parentDocUri,
            DocumentsContract.Document.MIME_TYPE_DIR,
            name,
        ) ?: throw IOException("无法在自定义目录创建子文件夹：$name")
    }

    private fun syncSafNomedia(treeUri: Uri, dramaDirUri: Uri, enabled: Boolean) {
        val existing = findSafChild(treeUri, dramaDirUri, ".nomedia")
        if (enabled) {
            if (existing == null) {
                runCatching {
                    DocumentsContract.createDocument(resolver, dramaDirUri, "application/octet-stream", ".nomedia")
                }
            }
        } else if (existing != null) {
            runCatching { DocumentsContract.deleteDocument(resolver, existing) }
        }
    }

    private fun findSafChild(
        treeUri: Uri,
        parentDocUri: Uri,
        displayName: String,
        mimeFilter: String? = null,
    ): Uri? {
        val parentDocId = DocumentsContract.getDocumentId(parentDocUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        return runCatching {
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext()) {
                    val name = if (nameCol >= 0) cursor.getString(nameCol) else null
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol) else null
                    if (displayName == name && (mimeFilter == null || mimeFilter == mime)) {
                        val childId = cursor.getString(idCol)
                        return@use DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun queryContentSize(uri: Uri): Long {
        runCatching {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val col = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if (col >= 0) return cursor.getLong(col)
                }
            }
        }
        return runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
        }.getOrDefault(0L)
    }

    private fun resolveSafStorageProbe(treeUri: Uri?): File? {
        if (treeUri == null) return null
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null
        val volume = docId.substringBefore(':', "")
        if (volume.isBlank() || volume.equals("primary", ignoreCase = true)) {
            return app.getExternalFilesDir(null)
        }
        return app.getExternalFilesDirs(null).filterNotNull().firstOrNull {
            it.absolutePath.contains("/$volume/", ignoreCase = true)
        }
    }

    private fun availableBytes(dir: File): Long = runCatching {
        StatFs(dir.absolutePath).availableBytes
    }.getOrDefault(-1L)

    private fun copyWithCancel(input: InputStream, output: OutputStream, isCancelled: () -> Boolean) {
        val buffer = ByteArray(65536)
        while (true) {
            if (Thread.currentThread().isInterrupted || isCancelled()) {
                throw InterruptedIOException("写入缓存已取消")
            }
            val n = input.read(buffer)
            if (n < 0) break
            if (n > 0) output.write(buffer, 0, n)
        }
    }
}
