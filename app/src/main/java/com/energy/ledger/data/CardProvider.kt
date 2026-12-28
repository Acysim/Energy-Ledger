package com.energy.ledger.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Read-only, per-URI grants for generated PNGs only. Never expose the update, avatar or backup paths. */
class CardProvider : ContentProvider() {
    companion object {
        private val filePattern = Regex("EnergyLedger_(day|week|badge|recipe)_[0-9]{8}_[0-9]{6}_[0-9]{3}\\.png")
        fun uri(context: Context, name: String): Uri {
            require(filePattern.matches(name))
            return Uri.Builder().scheme("content").authority(context.packageName + ".cards").appendPath(name).build()
        }
    }
    override fun onCreate() = true

    private fun file(uri: Uri): File {
        val app = requireNotNull(context)
        val name = uri.pathSegments.singleOrNull() ?: throw FileNotFoundException()
        if (uri.authority != app.packageName + ".cards" || !filePattern.matches(name)) throw FileNotFoundException()
        val root = File(app.cacheDir,"ledger-cards").canonicalFile
        val file = File(root,name).canonicalFile
        if (file.parentFile != root || !file.isFile) throw FileNotFoundException()
        return file
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read-only")
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun getType(uri: Uri) = "image/png"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
                       sortOrder: String?): Cursor {
        val f = file(uri)
        val allowed = listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val fields = projection?.filter { it in allowed } ?: allowed
        return MatrixCursor(fields.toTypedArray(),1).apply {
            addRow(fields.map { if (it == OpenableColumns.DISPLAY_NAME) f.name else f.length() })
        }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
