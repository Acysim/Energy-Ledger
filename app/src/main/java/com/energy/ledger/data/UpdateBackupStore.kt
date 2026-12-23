package com.energy.ledger.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.AtomicFile
import androidx.annotation.RequiresApi
import com.energy.ledger.BuildConfig
import java.io.File
import java.io.IOException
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

internal class UpdateBackupStore(private val app: Context) {
    private val resolver get() = app.contentResolver
    private val folder get() = Environment.DIRECTORY_DOWNLOADS + "/EnergyLedger/backups/"
    private fun legacyDirectory(): File {
        val root = requireNotNull(app.getExternalFilesDir(null)) { "应用外部存储不可用" }
        return File(root, "backups").also { check(it.isDirectory || it.mkdirs()) }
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
        val files = if (Build.VERSION.SDK_INT >= 29) downloads() else {
            legacyDirectory().listFiles().orEmpty().filter { it.isFile }.map {
                BackupCandidate(it.name, it.lastModified(), Uri.fromFile(it))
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
            val previous = downloads().firstOrNull { it.name == LATEST }
            writeDownload(name, backup)
            writeDownload(LATEST, backup, previous?.uri)
            return folder + name
        }
        val directory = legacyDirectory()
        for (filename in listOf(name, LATEST)) {
            val file = AtomicFile(File(directory, filename))
            val stream = file.startWrite()
            try {
                backup.write(stream)
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
        }
        return File(directory, name).absolutePath
    }

    @RequiresApi(29)
    private fun writeDownload(name: String, backup: Backup, existing: Uri? = null) {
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
                check(resolver.update(uri, done, null, null) == 1)
            }
        } catch (e: Exception) {
            if (existing == null) runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }
}
