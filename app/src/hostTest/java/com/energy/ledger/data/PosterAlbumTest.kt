package com.energy.ledger.data

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

/** Exercise the MediaStore commit/rollback protocol against a private album in the test sandbox. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PosterAlbumTest {
    private val app = RuntimeEnvironment.getApplication()
    private val sink = Album(File(app.cacheDir, "album-image.png"))
    private val card = badgeCard(2, LocalDate.of(2026, 12, 26))

    @Before fun install() {
        sink.attachInfo(app, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", sink)
    }

    @Test fun albumReceivesACompleteHighResolutionPngBeforePublication() = runBlocking {
        assertNull(writePoster(app, card, mask = true, toAlbum = true))
        assertEquals(listOf("pending", "write", "publish"), sink.actions)
        assertEquals("Pictures/EnergyLedger", sink.pending?.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
        assertEquals("image/png", sink.pending?.getAsString(MediaStore.MediaColumns.MIME_TYPE))
        assertTrue(sink.pending?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME)?.endsWith(".png") == true)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(sink.file.absolutePath, bounds)
        assertEquals(1440, bounds.outWidth)
        assertEquals(2160, bounds.outHeight)
    }

    @Test fun failedPublicationRemovesThePendingItem() = runBlocking {
        sink.refuseUpdate = true
        assertTrue(runCatching { writePoster(app, card, mask = false, toAlbum = true) }.isFailure)
        assertEquals(listOf("pending", "write", "delete"), sink.actions)
        assertFalse(sink.file.exists())
    }

    private class Album(val file: File) : ContentProvider() {
        var pending: ContentValues? = null
        var refuseUpdate = false
        val actions = mutableListOf<String>()
        private val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        private val item = Uri.withAppendedPath(collection, "9")

        override fun onCreate() = true
        override fun getType(uri: Uri) = "image/png"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           args: Array<out String>?, order: String?): Cursor? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            check(uri == collection && values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 1)
            pending = values
            actions += "pending"
            return item
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            check(uri == item && mode.startsWith("w"))
            actions += "write"
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_CREATE or
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
            check(uri == item && file.length() > 0 && values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 0)
            if (refuseUpdate) return 0
            actions += "publish"
            return 1
        }

        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
            check(uri == item)
            file.delete()
            actions += "delete"
            return 1
        }
    }
}
