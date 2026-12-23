package com.energy.ledger.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.energy.ledger.BuildConfig
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

internal data class BackupCandidate(val name: String, val modified: Long, val uri: Uri)
internal data class RestoreOffer(val file: BackupCandidate, val contents: Backup)

internal const val LATEST = "latest_auto_backup.json"
private val archive = Regex("""auto_pre_update_v[0-9A-Za-z._-]+_[0-9]+\.json""")

internal fun backupOrder(files: List<BackupCandidate>) = files.filter {
    it.name == LATEST || archive.matches(it.name)
}.sortedWith(compareByDescending<BackupCandidate> { it.modified }
    .thenByDescending { it.name.substringAfterLast('_').substringBefore('.').toLongOrNull() ?: 0 })

/** Shared legacy storage has no owner information. Never overwrite a colliding archive. */
internal fun writePublicArchive(file: File, write: (OutputStream) -> Unit) {
    if (!file.createNewFile()) throw IOException("备份名称已存在，请重试")
    try {
        file.outputStream().use { output ->
            val buffered = output.buffered()
            write(buffered)
            buffered.flush()
            output.fd.sync()
        }
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

internal fun refreshPublicLatest(source: File, previousHash: String?): String? {
    val latest = File(source.parentFile, LATEST)
    val staging = File.createTempFile("energy_backup_", ".tmp", source.parentFile)
    try {
        source.inputStream().use { input -> staging.outputStream().use { input.copyTo(it) } }
        val hash = staging.inputStream().use { it.updateSha256() }
        if (latest.exists()) {
            if (previousHash == null || !latest.isFile ||
                latest.inputStream().use { it.updateSha256() } != previousHash) return null
            Files.move(staging.toPath(), latest.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } else {
            Files.move(staging.toPath(), latest.toPath())
        }
        return hash
    } finally {
        staging.delete()
    }
}

internal class UpdateBackupStore(private val app: Context) {
    private val resolver get() = app.contentResolver
    private val folder get() = Environment.DIRECTORY_DOWNLOADS + "/EnergyLedger/backups/"
    private val state get() = app.getSharedPreferences("recovery", Context.MODE_PRIVATE)
    private val legacyPermission get() = ContextCompat.checkSelfPermission(
        app, android.Manifest.permission.WRITE_EXTERNAL_STORAGE
    ) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun publicDirectory() = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "EnergyLedger/backups"
    )

    @RequiresApi(29)
    private fun latestOwnedDownload(): Uri? {
        val previous = state.getString("latest_backup_uri", null)?.let(Uri::parse)
            ?: downloads().firstOrNull { it.name == LATEST }?.uri ?: return null
        val columns = arrayOf(MediaColumns.OWNER_PACKAGE_NAME, MediaColumns.RELATIVE_PATH, MediaColumns.DISPLAY_NAME)
        return resolver.query(previous, columns, null, null, null)?.use { row ->
            previous.takeIf {
                row.moveToFirst() && row.getString(0) == app.packageName && row.getString(1) == folder &&
                    row.getString(2).orEmpty().matches(Regex("""latest_auto_backup(?: \(\d+\))?\.json"""))
            }
        }
    }

    private fun legacyCandidates(): List<File> = buildList {
        if (Build.VERSION.SDK_INT < 29 && legacyPermission) add(publicDirectory())
        // v2.7 and earlier on Android 8–9 used this private external directory.
        app.getExternalFilesDir(null)?.let { add(File(it, "backups")) }
    }

    @RequiresApi(29)
    private fun downloads(): List<BackupCandidate> {
        val store = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaColumns._ID, MediaColumns.DISPLAY_NAME, MediaColumns.DATE_MODIFIED)
        val where = "${MediaColumns.RELATIVE_PATH} = ? AND ${MediaColumns.IS_PENDING}=0"
        return resolver.query(store, projection, where, arrayOf(folder), null)?.use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(BackupCandidate(rows.getString(1), rows.getLong(2) * 1000,
                        ContentUris.withAppendedId(store, rows.getLong(0))))
                }
            }
        }.orEmpty()
    }

    suspend fun newest(): RestoreOffer? {
        val files = buildList {
            if (Build.VERSION.SDK_INT >= 29) addAll(runCatching { downloads() }.getOrDefault(emptyList()))
            for (directory in legacyCandidates()) {
                for (file in directory.listFiles().orEmpty()) {
                    if (file.isFile) add(BackupCandidate(file.name, file.lastModified(), Uri.fromFile(file)))
                }
            }
        }
        for (file in backupOrder(files)) {
            coroutineContext.ensureActive()
            try {
                val backup = resolver.openInputStream(file.uri)?.use(Backup::read) ?: continue
                return RestoreOffer(file, backup)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A damaged newest file must not hide older, valid snapshots.
            }
        }
        return null
    }

    fun save(backup: Backup): String {
        val name = "auto_pre_update_v${BuildConfig.VERSION_NAME}_${System.currentTimeMillis()}.json"
        if (Build.VERSION.SDK_INT >= 29) {
            // The timestamped archive is mandatory. A stale latest URI after reinstall
            // or an OEM restriction on listing Downloads must not block a fresh archive.
            writeDownload(name, backup)
            runCatching {
                val previous = runCatching { latestOwnedDownload() }.getOrNull()
                val uri = writeDownload(LATEST, backup, previous)
                state.edit().putString("latest_backup_uri", uri.toString()).apply()
            }
            return folder + name
        }
        check(legacyPermission) { "Android 8–9 保存更新前备份需要存储权限" }
        check(Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED) {
            "公共下载目录不可写，请检查存储空间"
        }
        val directory = publicDirectory()
        check(directory.isDirectory || directory.mkdirs()) { "无法创建 Download/EnergyLedger/backups" }
        val file = File(directory, name)
        writePublicArchive(file, backup::write)
        runCatching {
            val hash = refreshPublicLatest(file, state.getString("latest_backup_sha", null))
            state.edit().putString("latest_backup_sha", hash).apply()
        }
        return file.absolutePath
    }

    @RequiresApi(29)
    private fun writeDownload(name: String, backup: Backup, existing: Uri? = null): Uri {
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, name)
            put(MediaColumns.MIME_TYPE, "application/json")
            put(MediaColumns.RELATIVE_PATH, folder)
            put(MediaColumns.IS_PENDING, 1)
        }
        val uri = existing ?: resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("无法创建更新备份")
        try {
            val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("无法写入更新备份")
            output.buffered().use(backup::write)
            if (existing == null) {
                val done = ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }
                check(resolver.update(uri, done, null, null) == 1) { "无法在下载目录发布备份" }
            }
            return uri
        } catch (e: Exception) {
            if (existing == null) runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }
}
