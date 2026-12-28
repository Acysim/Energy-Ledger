package com.energy.ledger.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as BitmapCanvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import android.util.AtomicFile
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.GetContent
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

// Only the confirmed, compressed square survives the picker. Never keep a content URI in preferences.
internal object CompanionAvatar {
    private val current = MutableStateFlow<ImageBitmap?>(null)
    val image = current.asStateFlow()
    private val lock = Mutex()
    private const val SIZE = 512
    private fun photo(context: Context) = AtomicFile(File(context.filesDir, "companion_avatar.jpg"))
    private fun preferences(context: Context) = context.getSharedPreferences("companion_avatar", Context.MODE_PRIVATE)

    suspend fun exportJpeg(context: Context) = lock.withLock {
        val file = photo(context)
        if (file.baseFile.exists()) java.util.Base64.getEncoder().encodeToString(file.readFully()) else null
    }

    fun checkJpeg(encoded: String): ByteArray {
        val bytes = java.util.Base64.getDecoder().decode(encoded)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth == SIZE && bounds.outHeight == SIZE && bounds.outMimeType == "image/jpeg") {
            "备份头像格式无效"
        }
        requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "备份头像损坏" }.recycle()
        return bytes
    }

    suspend fun importJpeg(context: Context, bytes: ByteArray?, vector: Boolean) {
        lock.withLock {
            val file = photo(context)
            if (bytes == null) file.delete() else {
                val stream = file.startWrite()
                try {
                    stream.write(bytes)
                    file.finishWrite(stream)
                } catch (e: Exception) {
                    file.failWrite(stream)
                    throw e
                }
            }
            check(preferences(context).edit().putBoolean("use_vector", vector).commit())
        }
        load(context)
        com.energy.ledger.data.JournalRuntime.changed()
    }

    suspend fun load(context: Context) = withContext(Dispatchers.IO) {
        lock.withLock {
            val bitmap = runCatching { photo(context).openRead().use { BitmapFactory.decodeStream(it) } }.getOrNull()
            current.value = when {
                bitmap != null -> bitmap.asImageBitmap()
                preferences(context).getBoolean("use_vector", false) -> null
                else -> optionalMascot(context, SIZE)
            }
        }
    }

    suspend fun restore(context: Context) = withContext(Dispatchers.IO) {
        lock.withLock {
            // Keep the user's explicit vector choice even in builds containing optional artwork.
            check(preferences(context).edit().putBoolean("use_vector", true).commit())
            val file = photo(context)
            file.delete()
            check(!file.baseFile.exists())
            current.value = null
        }
        com.energy.ledger.data.JournalRuntime.changed()
    }

    suspend fun save(context: Context, source: Bitmap, crop: Rect) = withContext(Dispatchers.IO) {
        lock.withLock {
            val result = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
            BitmapCanvas(result).apply {
                drawColor(android.graphics.Color.WHITE)
                drawBitmap(source, crop, Rect(0, 0, SIZE, SIZE), Paint(Paint.FILTER_BITMAP_FLAG))
            }
            val file = photo(context)
            val stream = file.startWrite()
            try {
                check(result.compress(Bitmap.CompressFormat.JPEG, 88, stream))
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
            current.value = result.asImageBitmap()
        }
        com.energy.ledger.data.JournalRuntime.changed()
    }
}

private suspend fun decodeForCrop(context: Context, uri: Uri): Bitmap = withContext(Dispatchers.IO) {
    require(uri.scheme == "content")
    fun open() = requireNotNull(context.contentResolver.openInputStream(uri))
    val options = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
        inSampleSize = 1
    }
    open().use { BitmapFactory.decodeStream(it, null, options) }
    require(options.outWidth > 0 && options.outHeight > 0)
    val longest = maxOf(options.outWidth, options.outHeight)
    while (longest / options.inSampleSize > 1536) options.inSampleSize *= 2
    options.inJustDecodeBounds = false
    val bitmap = requireNotNull(open().use { BitmapFactory.decodeStream(it, null, options) })
    val orientation = runCatching {
        open().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val transform = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
        }
    }
    Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
}

@Composable
internal fun CompanionAvatarEditor(vm: LedgerViewModel) {
    val context = LocalContext.current.applicationContext
    var source by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun perform(failure: String, block: suspend () -> Unit) {
        busy = true
        vm.runAction {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { vm.notifyUser(failure) }
            finally { busy = false }
        }
    }
    val onPicked: (Uri?) -> Unit = { uri ->
        if (uri != null) perform("图片无法读取，请换一张本地图片。") {
            source = decodeForCrop(context, uri)
        }
    }
    val picker = rememberLauncherForActivityResult(PickVisualMedia(), onPicked)
    val gallery = rememberLauncherForActivityResult(GetContent(), onPicked)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Mascot(Modifier.size(62.dp))
        Column {
            OutlinedButton(enabled = !busy, onClick = {
                if (PickVisualMedia.isPhotoPickerAvailable(context)) {
                    try {
                        picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                        return@OutlinedButton
                    } catch (_: android.content.ActivityNotFoundException) {
                        // Some ROMs advertise a picker without an exported activity.
                    }
                }
                try {
                    gallery.launch("image/*")
                } catch (_: android.content.ActivityNotFoundException) {
                    vm.notifyUser("未找到可用的图片选择器。")
                }
            }) { Text(if (busy) "正在处理…" else "从相册选择") }
            TextButton(enabled = !busy, onClick = {
                perform("恢复头像失败，请重试。") {
                    CompanionAvatar.restore(context)
                    vm.notifyUser("已恢复星光头像")
                }
            }) { Text("恢复默认星光头像", color = Sub) }
        }
    }
    source?.let { bitmap ->
        CropAvatar(bitmap, busy, onCancel = { source = null }) { crop ->
            perform("头像保存失败，请检查剩余空间。") {
                CompanionAvatar.save(context, bitmap, crop)
                source = null
                vm.notifyUser("头像已保存到本机")
            }
        }
    }
}

@Composable
private fun CropAvatar(bitmap: Bitmap, busy: Boolean, onCancel: () -> Unit, onSave: (Rect) -> Unit) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    var x by remember(bitmap) { mutableFloatStateOf(.5f) }
    var y by remember(bitmap) { mutableFloatStateOf(.5f) }
    // One source rectangle drives both the circular preview and the final JPEG.
    val side = (min(bitmap.width, bitmap.height) / zoom).roundToInt().coerceAtLeast(1)
    val travelX = bitmap.width - side
    val travelY = bitmap.height - side
    val left = (travelX * x).roundToInt()
    val top = (travelY * y).roundToInt()
    AlertDialog(
        onDismissRequest = { if (!busy) onCancel() },
        title = { Text("调整头像") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Canvas(Modifier.widthIn(max = 216.dp).fillMaxWidth().aspectRatio(1f).clip(CircleShape)
                    .background(androidx.compose.ui.graphics.Color.White)
                    .pointerInput(bitmap, side, busy) {
                        if (!busy) detectDragGestures { change, delta ->
                            change.consume()
                            if (travelX > 0) x = (x - delta.x * side / size.width / travelX).coerceIn(0f, 1f)
                            if (travelY > 0) y = (y - delta.y * side / size.height / travelY).coerceIn(0f, 1f)
                        }
                    }) {
                    drawImage(image, srcOffset = IntOffset(left, top), srcSize = IntSize(side, side),
                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
                }
                Slider(value = zoom, onValueChange = { zoom = it }, valueRange = 1f..3f, enabled = !busy)
                Text("滑动缩放，拖动图片调整位置。", fontSize = 13.sp, color = Sub)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = { onSave(Rect(left, top, left + side, top + side)) }) {
                Text(if (busy) "保存中…" else "保存头像")
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onCancel) { Text("取消") } }
    )
}
