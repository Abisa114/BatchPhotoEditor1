package com.batchphoto.editor

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ResizeMode { FIXED_WIDTH, FIXED_HEIGHT }
enum class ScaleDirection { DOWNSCALE_ONLY, UPSCALE_ONLY, BOTH }
enum class SaveMode { CUSTOM_FOLDER, SAVE_IN_ORIGINAL_FOLDER, REPLACE_ORIGINAL }
enum class OutputFormat { JPEG_98, PNG_LOSSLESS }

enum class AspectPreset(val label: String, val ratio: Float?) {
    FREE("Свободно", null),
    RATIO_1_1("1:1", 1f),
    RATIO_4_3("4:3", 4f / 3f),
    RATIO_3_2("3:2", 3f / 2f),
    RATIO_16_9("16:9", 16f / 9f)
}

data class PhotoItem(
    val uri: Uri,
    val name: String,
    val cropRect: RectF = RectF(0f, 0f, 1f, 1f),
    val aspectPreset: AspectPreset = AspectPreset.FREE,
    val isPortraitAspect: Boolean = false
)

data class BatchSettings(
    val resizeMode: ResizeMode = ResizeMode.FIXED_WIDTH,
    val scaleDirection: ScaleDirection = ScaleDirection.DOWNSCALE_ONLY,
    val targetPixels: Int = 1000,
    val contrast: Float = 1.0f,
    val whiteBalance: Float = 0.0f,
    val redAdjust: Float = 0.0f,
    val blueAdjust: Float = 0.0f,
    val yellowAdjust: Float = 0.0f,
    val saveMode: SaveMode = SaveMode.CUSTOM_FOLDER,
    val outputFormat: OutputFormat = OutputFormat.JPEG_98,
    val customFolderUri: Uri? = null,
    val customFolderLabel: String = "Не выбрана (Pictures/BatchEditor)"
)

object ImageProcessor {
    fun getFileName(context: Context, uri: Uri): String {
        var result: String? = null
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) result = cursor.getString(idx)
                }
            }
        }
        return result ?: uri.lastPathSegment?.substringAfterLast('/') ?: "image_${System.currentTimeMillis()}.jpg"
    }

    fun loadOrientedBitmap(context: Context, uri: Uri, maxSide: Int? = null): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null

        var sampleSize = 1
        if (maxSide != null) {
            val longest = max(options.outWidth, options.outHeight)
            while (longest / sampleSize > maxSide * 2) sampleSize *= 2
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOptions)
        } ?: return null

        val orientation = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
        }
        return if (!matrix.isIdentity) {
            val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
            if (rotated != raw) raw.recycle()
            rotated
        } else raw
    }

    fun buildColorMatrix(settings: BatchSettings): ColorMatrix {
        val c = settings.contrast
        val translate = (-0.5f * c + 0.5f) * 255f
        val wb = settings.whiteBalance * 45f
        val rAdj = settings.redAdjust * 60f
        val bAdj = settings.blueAdjust * 60f
        val yAdj = settings.yellowAdjust * 50f

        val rOffset = translate + wb + rAdj + (yAdj * 0.65f)
        val gOffset = translate + (wb * 0.15f) + (yAdj * 0.65f)
        val bOffset = translate - wb + bAdj - (yAdj * 0.85f)

        return ColorMatrix(
            floatArrayOf(
                c, 0f, 0f, 0f, rOffset,
                0f, c, 0f, 0f, gOffset,
                0f, 0f, c, 0f, bOffset,
                0f, 0f, 0f, 1f, 0f
            )
        )
    }

    fun applyColorOnly(source: Bitmap, settings: BatchSettings): Bitmap {
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(buildColorMatrix(settings))
        }
        canvas.drawBitmap(source, 0f, 0f, paint)
        return output
    }

    // Многоступенчатое масштабирование без потери резкости и появления артефактов
    private fun highQualityResize(src: Bitmap, targetW: Int, targetH: Int): Bitmap {
        if (src.width == targetW && src.height == targetH) return src
        var current = src
        var curW = src.width
        var curH = src.height
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

        while (curW / 2 >= targetW && curH / 2 >= targetH) {
            val nextW = max(targetW, curW / 2)
            val nextH = max(targetH, curH / 2)
            val step = Bitmap.createBitmap(nextW, nextH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(step)
            canvas.drawBitmap(current, Rect(0, 0, curW, curH), RectF(0f, 0f, nextW.toFloat(), nextH.toFloat()), paint)
            if (current != src) current.recycle()
            current = step
            curW = nextW
            curH = nextH
        }

        if (curW != targetW || curH != targetH) {
            val finalBmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(finalBmp)
            canvas.drawBitmap(current, Rect(0, 0, curW, curH), RectF(0f, 0f, targetW.toFloat(), targetH.toFloat()), paint)
            if (current != src) current.recycle()
            current = finalBmp
        }
        return current
    }

    fun processFullPhoto(context: Context, item: PhotoItem, settings: BatchSettings): Bitmap? {
        val original = loadOrientedBitmap(context, item.uri, null) ?: return null
        val crop = item.cropRect
        val left = (crop.left.coerceIn(0f, 0.99f) * original.width).roundToInt()
        val top = (crop.top.coerceIn(0f, 0.99f) * original.height).roundToInt()
        val right = (crop.right.coerceIn(0.01f, 1f) * original.width).roundToInt().coerceAtLeast(left + 1)
        val bottom = (crop.bottom.coerceIn(0.01f, 1f) * original.height).roundToInt().coerceAtLeast(top + 1)

        val cropW = (right - left).coerceAtMost(original.width - left)
        val cropH = (bottom - top).coerceAtMost(original.height - top)

        val cropped = Bitmap.createBitmap(original, left, top, cropW, cropH)
        if (cropped != original) original.recycle()

        val targetPx = settings.targetPixels.coerceIn(32, 12000)
        val sourceRefDim = if (settings.resizeMode == ResizeMode.FIXED_WIDTH) cropW else cropH

        val shouldResize = when (settings.scaleDirection) {
            ScaleDirection.DOWNSCALE_ONLY -> sourceRefDim > targetPx
            ScaleDirection.UPSCALE_ONLY -> sourceRefDim < targetPx
            ScaleDirection.BOTH -> sourceRefDim != targetPx
        }

        val (outW, outH) = if (!shouldResize) {
            cropW to cropH
        } else {
            when (settings.resizeMode) {
                ResizeMode.FIXED_WIDTH -> targetPx to max(1, (cropH * (targetPx.toFloat() / cropW)).roundToInt())
                ResizeMode.FIXED_HEIGHT -> max(1, (cropW * (targetPx.toFloat() / cropH)).roundToInt()) to targetPx
            }
        }

        val resized = highQualityResize(cropped, outW, outH)
        if (resized != cropped) cropped.recycle()

        val colored = applyColorOnly(resized, settings)
        if (colored != resized) resized.recycle()
        return colored
    }

    fun saveProcessedBitmap(context: Context, bitmap: Bitmap, item: PhotoItem, settings: BatchSettings): Boolean {
        val baseName = item.name.substringBeforeLast('.')
        val isPng = settings.outputFormat == OutputFormat.PNG_LOSSLESS
        val ext = if (isPng) "png" else "jpg"
        val mime = if (isPng) "image/png" else "image/jpeg"
        val format = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        val quality = if (isPng) 100 else 98
        val editedName = "${baseName}_edited.$ext"

        return try {
            when (settings.saveMode) {
                SaveMode.REPLACE_ORIGINAL -> {
                    context.contentResolver.openOutputStream(item.uri, "wt")?.use { out ->
                        bitmap.compress(format, quality, out)
                    } != null
                }
                SaveMode.SAVE_IN_ORIGINAL_FOLDER -> {
                    val parentFolder = DocumentFile.fromSingleUri(context, item.uri)?.parentFile
                    if (parentFolder != null && parentFolder.canWrite()) {
                        val target = parentFolder.createFile(mime, editedName) ?: return false
                        context.contentResolver.openOutputStream(target.uri)?.use { out ->
                            bitmap.compress(format, quality, out)
                        } != null
                    } else {
                        val relPath = getOriginalRelativePath(context, item.uri) ?: "${Environment.DIRECTORY_PICTURES}/BatchEditor"
                        saveToMediaStore(context, bitmap, editedName, mime, format, quality, relPath)
                    }
                }
                SaveMode.CUSTOM_FOLDER -> {
                    val folderUri = settings.customFolderUri
                    if (folderUri != null) {
                        val tree = DocumentFile.fromTreeUri(context, folderUri) ?: return false
                        tree.findFile(editedName)?.delete()
                        val target = tree.createFile(mime, editedName) ?: return false
                        context.contentResolver.openOutputStream(target.uri)?.use { out ->
                            bitmap.compress(format, quality, out)
                        } != null
                    } else {
                        saveToMediaStore(context, bitmap, editedName, mime, format, quality, "${Environment.DIRECTORY_PICTURES}/BatchEditor")
                    }
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun getOriginalRelativePath(context: Context, uri: Uri): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return try {
            context.contentResolver.query(uri, arrayOf(MediaStore.Images.Media.RELATIVE_PATH), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) { null }
    }

    private fun saveToMediaStore(
        context: Context, bitmap: Bitmap, fileName: String,
        mime: String, format: Bitmap.CompressFormat, quality: Int, relativePath: String
    ): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        context.contentResolver.openOutputStream(uri)?.use { bitmap.compress(format, quality, it) } ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
        }
        return true
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) { BatchEditorScreen() }
            }
        }
    }
}

@Composable
fun InteractiveCropPreview(
    bitmap: Bitmap,
    cropRect: RectF,
    aspectRatio: Float?,
    onCropChanged: (RectF) -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier = modifier.background(Color(0xFF121417)), contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val maxW = with(density) { maxWidth.toPx() }
        val maxH = with(density) { maxHeight.toPx() }
        val scale = min(maxW / bitmap.width.toFloat(), maxH / bitmap.height.toFloat())
        val dispW = bitmap.width * scale
        val dispH = bitmap.height * scale
        var activeHandle by remember { mutableIntStateOf(-1) }

        Box(modifier = Modifier.size(with(density) { dispW.toDp() }, with(density) { dispH.toDp() })) {
            Image(bitmap = bitmap.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize())
            Canvas(
                modifier = Modifier.fillMaxSize().pointerInput(cropRect, aspectRatio, dispW, dispH) {
                    detectDragGestures(
                        onDragStart = { startOffset ->
                            val l = cropRect.left * dispW; val t = cropRect.top * dispH
                            val r = cropRect.right * dispW; val b = cropRect.bottom * dispH
                            val corners = listOf(Offset(l, t), Offset(r, t), Offset(l, b), Offset(r, b))
                            var found = -1
                            corners.forEachIndexed { idx, pt ->
                                if (hypot(startOffset.x - pt.x, startOffset.y - pt.y) <= 56f) found = idx
                            }
                            activeHandle = if (found != -1) found else if (startOffset.x in l..r && startOffset.y in t..b) 4 else -1
                        },
                        onDragEnd = { activeHandle = -1 },
                        onDragCancel = { activeHandle = -1 },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            if (activeHandle == -1) return@detectDragGestures
                            val dx = dragAmount.x / dispW; val dy = dragAmount.y / dispH
                            var l = cropRect.left; var t = cropRect.top; var r = cropRect.right; var b = cropRect.bottom
                            val minSize = 0.08f
                            val imgRatio = bitmap.width.toFloat() / bitmap.height.toFloat()

                            if (activeHandle == 4) {
                                val w = r - l; val h = b - t
                                l = (l + dx).coerceIn(0f, 1f - w); t = (t + dy).coerceIn(0f, 1f - h)
                                r = l + w; b = t + h
                            } else {
                                when (activeHandle) {
                                    0 -> { l = (l + dx).coerceIn(0f, r - minSize); t = (t + dy).coerceIn(0f, b - minSize) }
                                    1 -> { r = (r + dx).coerceIn(l + minSize, 1f); t = (t + dy).coerceIn(0f, b - minSize) }
                                    2 -> { l = (l + dx).coerceIn(0f, r - minSize); b = (b + dy).coerceIn(t + minSize, 1f) }
                                    3 -> { r = (r + dx).coerceIn(l + minSize, 1f); b = (b + dy).coerceIn(t + minSize, 1f) }
                                }
                                if (aspectRatio != null) {
                                    val normRatio = aspectRatio / imgRatio
                                    var targetH = (r - l) / normRatio
                                    if (activeHandle == 0 || activeHandle == 1) {
                                        if (b - targetH < 0f) {
                                            targetH = b
                                            val adjW = targetH * normRatio
                                            if (activeHandle == 0) l = r - adjW else r = l + adjW
                                        }
                                        t = b - targetH
                                    } else {
                                        if (t + targetH > 1f) {
                                            targetH = 1f - t
                                            val adjW = targetH * normRatio
                                            if (activeHandle == 2) l = r - adjW else r = l + adjW
                                        }
                                        b = t + targetH
                                    }
                                }
                            }
                            onCropChanged(RectF(l, t, r, b))
                        }
                    )
                }
            ) {
                val l = cropRect.left * size.width; val t = cropRect.top * size.height
                val r = cropRect.right * size.width; val b = cropRect.bottom * size.height
                val w = r - l; val h = b - t
                val dimColor = Color.Black.copy(alpha = 0.55f)
                drawRect(dimColor, Offset(0f, 0f), Size(size.width, t))
                drawRect(dimColor, Offset(0f, b), Size(size.width, size.height - b))
                drawRect(dimColor, Offset(0f, t), Size(l, h))
                drawRect(dimColor, Offset(r, t), Size(size.width - r, h))
                drawRect(Color(0xFF4FC3F7), Offset(l, t), Size(w, h), style = Stroke(3f))
                listOf(Offset(l, t), Offset(r, t), Offset(l, b), Offset(r, b)).forEach { c ->
                    drawCircle(Color(0xFF4FC3F7), 14f, c)
                    drawCircle(Color.White, 7f, c)
                }
            }
        }
    }
}

@Composable
fun BatchEditorScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var photos by remember { mutableStateOf<List<PhotoItem>>(emptyList()) }
    var currentIndex by remember { mutableIntStateOf(0) }
    var settings by remember { mutableStateOf(BatchSettings()) }
    var pixelInput by remember { mutableStateOf("1000") }
    var showSaveSettingsDialog by remember { mutableStateOf(false) }
    var isProcessing by remember { mutableStateOf(false) }
    var progressCurrent by remember { mutableIntStateOf(0) }
    var progressTotal by remember { mutableIntStateOf(0) }
    var basePreviewBitmap by remember { mutableStateOf<Bitmap?>(null) }

    val currentPhoto = photos.getOrNull(currentIndex)

    LaunchedEffect(currentPhoto?.uri) {
        basePreviewBitmap?.recycle()
        basePreviewBitmap = null
        if (currentPhoto != null) {
            basePreviewBitmap = withContext(Dispatchers.IO) {
                ImageProcessor.loadOrientedBitmap(context, currentPhoto.uri, 1080)
            }
        }
    }

    val filteredPreviewBitmap = remember(
        basePreviewBitmap, settings.contrast, settings.whiteBalance,
        settings.redAdjust, settings.blueAdjust, settings.yellowAdjust
    ) {
        basePreviewBitmap?.let { ImageProcessor.applyColorOnly(it, settings) }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                try {
                    context.contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                } catch (_: Exception) {}
            }
            photos = uris.map { PhotoItem(uri, ImageProcessor.getFileName(context, it)) }
            currentIndex = 0
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) {}
            val docName = DocumentFile.fromTreeUri(context, uri)?.name ?: "Выбранная папка"
            settings = settings.copy(saveMode = SaveMode.CUSTOM_FOLDER, customFolderUri = uri, customFolderLabel = docName)
        }
    }

    fun updateCurrentPhoto(transform: (PhotoItem) -> PhotoItem) {
        if (currentIndex in photos.indices) {
            photos = photos.toMutableList().also { it[currentIndex] = transform(it[currentIndex]) }
        }
    }

    fun applyAspectToCurrent(preset: AspectPreset, isPortrait: Boolean) {
        val bmp = basePreviewBitmap ?: return
        val targetRatio = preset.ratio?.let { if (isPortrait) 1f / it else it }
        if (targetRatio == null) {
            updateCurrentPhoto { it.copy(aspectPreset = preset, isPortraitAspect = isPortrait) }
            return
        }
        val normRatio = targetRatio / (bmp.width.toFloat() / bmp.height.toFloat())
        var w = 0.85f; var h = w / normRatio
        if (h > 0.85f) { h = 0.85f; w = h * normRatio }
        w = min(w, 1f); h = min(h, 1f)
        val l = (1f - w) / 2f; val t = (1f - h) / 2f
        updateCurrentPhoto { it.copy(cropRect = RectF(l, t, l + w, t + h), aspectPreset = preset, isPortraitAspect = isPortrait) }
    }

    Row(modifier = Modifier.fillMaxSize().background(Color(0xFF181A1F))) {
        Column(modifier = Modifier.weight(0.58f).fillMaxHeight().padding(12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { photoPickerLauncher.launch(arrayOf("image/*")) }, shape = RoundedCornerShape(10.dp)) {
                    Icon(Icons.Default.AddPhotoAlternate, null)
                    Spacer(Modifier.width(6.dp))
                    Text("Выбрать фото (${photos.size})")
                }
                if (photos.isNotEmpty()) {
                    OutlinedButton(onClick = { if (currentIndex > 0) currentIndex-- }, enabled = currentIndex > 0) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
                    }
                    Text("${currentIndex + 1} / ${photos.size}", fontWeight = FontWeight.Bold)
                    OutlinedButton(onClick = { if (currentIndex < photos.lastIndex) currentIndex++ }, enabled = currentIndex < photos.lastIndex) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, null)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = {
                        updateCurrentPhoto { it.copy(cropRect = RectF(0f, 0f, 1f, 1f), aspectPreset = AspectPreset.FREE, isPortraitAspect = false) }
                    }) {
                        Icon(Icons.Default.Refresh, null, modifier = Modifier.size(18.dp))
                        Text("Сброс рамки")
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Box(modifier = Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF101215)), contentAlignment = Alignment.Center) {
                if (currentPhoto == null) {
                    Text("Нажмите «Выбрать фото» для загрузки снимков", color = Color.Gray)
                } else if (filteredPreviewBitmap != null) {
                    val activeRatio = currentPhoto.aspectPreset.ratio?.let { if (currentPhoto.isPortraitAspect) 1f / it else it }
                    InteractiveCropPreview(
                        bitmap = filteredPreviewBitmap,
                        cropRect = currentPhoto.cropRect,
                        aspectRatio = activeRatio,
                        onCropChanged = { r -> updateCurrentPhoto { it.copy(cropRect = r) } },
                        modifier = Modifier.fillMaxSize()
                    )
                } else CircularProgressIndicator()
            }
            if (currentPhoto != null) {
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Формат:", fontSize = 13.sp, color = Color.LightGray)
                    AspectPreset.entries.forEach { preset ->
                        FilterChip(selected = currentPhoto.aspectPreset == preset, onClick = { applyAspectToCurrent(preset, currentPhoto.isPortraitAspect) }, label = { Text(preset.label, fontSize = 12.sp) })
                    }
                    if (currentPhoto.aspectPreset != AspectPreset.FREE && currentPhoto.aspectPreset != AspectPreset.RATIO_1_1) {
                        FilterChip(
                            selected = currentPhoto.isPortraitAspect,
                            onClick = { applyAspectToCurrent(currentPhoto.aspectPreset, !currentPhoto.isPortraitAspect) },
                            label = { Text(if (currentPhoto.isPortraitAspect) "Вертикаль" else "Горизонталь", fontSize = 12.sp) }
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(photos) { idx, item ->
                        val selected = idx == currentIndex
                        Box(
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (selected) Color(0xFF2B4C7E) else Color(0xFF252830))
                                .clickable { currentIndex = idx }.padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text("${idx + 1}. ${item.name}", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 140.dp))
                        }
                    }
                }
            }
        }

        Column(modifier = Modifier.weight(0.42f).fillMaxHeight().background(Color(0xFF20232A)).padding(14.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Пакетные параметры", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                IconButton(onClick = { showSaveSettingsDialog = true }) { Icon(Icons.Default.Settings, null) }
            }
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF282C34)), shape = RoundedCornerShape(12.dp)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Размер по пикселям (для всех)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = settings.resizeMode == ResizeMode.FIXED_WIDTH, onClick = { settings = settings.copy(resizeMode = ResizeMode.FIXED_WIDTH) }, label = { Text("Фикс. ширина") })
                        FilterChip(selected = settings.resizeMode == ResizeMode.FIXED_HEIGHT, onClick = { settings = settings.copy(resizeMode = ResizeMode.FIXED_HEIGHT) }, label = { Text("Фикс. высота") })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = settings.scaleDirection == ScaleDirection.DOWNSCALE_ONLY,
                            onClick = { settings = settings.copy(scaleDirection = ScaleDirection.DOWNSCALE_ONLY) },
                            label = { Text("Только уменьшать", fontSize = 11.sp) }
                        )
                        FilterChip(
                            selected = settings.scaleDirection == ScaleDirection.UPSCALE_ONLY,
                            onClick = { settings = settings.copy(scaleDirection = ScaleDirection.UPSCALE_ONLY) },
                            label = { Text("Только увеличивать", fontSize = 11.sp) }
                        )
                        FilterChip(
                            selected = settings.scaleDirection == ScaleDirection.BOTH,
                            onClick = { settings = settings.copy(scaleDirection = ScaleDirection.BOTH) },
                            label = { Text("Всегда", fontSize = 11.sp) }
                        )
                    }
                    OutlinedTextField(
                        value = pixelInput,
                        onValueChange = { raw ->
                            val clean = raw.filter { it.isDigit() }.take(5)
                            pixelInput = clean
                            clean.toIntOrNull()?.takeIf { it > 0 }?.let { settings = settings.copy(targetPixels = it) }
                        },
                        label = { Text(if (settings.resizeMode == ResizeMode.FIXED_WIDTH) "Ширина (px), высота — авто" else "Высота (px), ширина — авто") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF282C34)), shape = RoundedCornerShape(12.dp)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Пакетная цветокоррекция", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        TextButton(onClick = { settings = settings.copy(contrast = 1f, whiteBalance = 0f, redAdjust = 0f, blueAdjust = 0f, yellowAdjust = 0f) }) { Text("Сброс", fontSize = 12.sp) }
                    }
                    ColorSlider("Контраст", settings.contrast, 0.5f..1.8f, "${(settings.contrast * 100).roundToInt()}%") { settings = settings.copy(contrast = it) }
                    ColorSlider("Баланс белого", settings.whiteBalance, -1f..1f, "${(settings.whiteBalance * 100).roundToInt()}") { settings = settings.copy(whiteBalance = it) }
                    ColorSlider("Красный", settings.redAdjust, -1f..1f, "${(settings.redAdjust * 100).roundToInt()}") { settings = settings.copy(redAdjust = it) }
                    ColorSlider("Синий", settings.blueAdjust, -1f..1f, "${(settings.blueAdjust * 100).roundToInt()}") { settings = settings.copy(blueAdjust = it) }
                    ColorSlider("Жёлтый", settings.yellowAdjust, -1f..1f, "${(settings.yellowAdjust * 100).roundToInt()}") { settings = settings.copy(yellowAdjust = it) }
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF282C34)), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().clickable { showSaveSettingsDialog = true }) {
                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Сохранение и качество", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        val fmtText = if (settings.outputFormat == OutputFormat.PNG_LOSSLESS) "PNG без потерь" else "JPEG 98%"
                        Text(
                            when (settings.saveMode) {
                                SaveMode.CUSTOM_FOLDER -> "В папку: ${settings.customFolderLabel} ($fmtText)"
                                SaveMode.SAVE_IN_ORIGINAL_FOLDER -> "Копия в папке оригинала ($fmtText)"
                                SaveMode.REPLACE_ORIGINAL -> "Заменить оригиналы ($fmtText)"
                            },
                            fontSize = 12.sp, color = Color(0xFF81D4FA)
                        )
                    }
                    Icon(Icons.Default.FolderOpen, null, tint = Color(0xFF81D4FA))
                }
            }
            if (isProcessing) {
                LinearProgressIndicator(progress = { if (progressTotal > 0) progressCurrent.toFloat() / progressTotal else 0f }, modifier = Modifier.fillMaxWidth())
                Text("Обработано $progressCurrent из $progressTotal...", fontSize = 13.sp)
            } else {
                Button(
                    onClick = {
                        if (photos.isEmpty()) return@Button
                        scope.launch {
                            isProcessing = true; progressCurrent = 0; progressTotal = photos.size
                            var okCount = 0
                            withContext(Dispatchers.IO) {
                                photos.forEachIndexed { index, item ->
                                    ImageProcessor.processFullPhoto(context, item, settings)?.let { bmp ->
                                        if (ImageProcessor.saveProcessedBitmap(context, bmp, item, settings)) okCount++
                                        bmp.recycle()
                                    }
                                    withContext(Dispatchers.Main) { progressCurrent = index + 1 }
                                }
                            }
                            isProcessing = false
                            Toast.makeText(context, "Готово! Обработано: $okCount из ${photos.size}", Toast.LENGTH_LONG).show()
                        }
                    },
                    enabled = photos.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Применить ко всем (${photos.size})", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (showSaveSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSaveSettingsDialog = false },
            title = { Text("Настройки сохранения и качества") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Формат и качество:", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = settings.outputFormat == OutputFormat.JPEG_98,
                            onClick = { settings = settings.copy(outputFormat = OutputFormat.JPEG_98) },
                            label = { Text("JPEG 98% (макс. качество)") }
                        )
                        FilterChip(
                            selected = settings.outputFormat == OutputFormat.PNG_LOSSLESS,
                            onClick = { settings = settings.copy(outputFormat = OutputFormat.PNG_LOSSLESS) },
                            label = { Text("PNG (без сжатия)") }
                        )
                    }
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { settings = settings.copy(saveMode = SaveMode.CUSTOM_FOLDER) }) {
                        RadioButton(selected = settings.saveMode == SaveMode.CUSTOM_FOLDER, onClick = { settings = settings.copy(saveMode = SaveMode.CUSTOM_FOLDER) })
                        Column { Text("В выбранную папку"); Text(settings.customFolderLabel, fontSize = 12.sp, color = Color.Gray) }
                    }
                    OutlinedButton(onClick = { folderPickerLauncher.launch(null) }, modifier = Modifier.fillMaxWidth()) { Text("Выбрать папку на устройстве") }
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { settings = settings.copy(saveMode = SaveMode.SAVE_IN_ORIGINAL_FOLDER) }) {
                        RadioButton(selected = settings.saveMode == SaveMode.SAVE_IN_ORIGINAL_FOLDER, onClick = { settings = settings.copy(saveMode = SaveMode.SAVE_IN_ORIGINAL_FOLDER) })
                        Text("Сохранить в папке оригинала")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { settings = settings.copy(saveMode = SaveMode.REPLACE_ORIGINAL) }) {
                        RadioButton(selected = settings.saveMode == SaveMode.REPLACE_ORIGINAL, onClick = { settings = settings.copy(saveMode = SaveMode.REPLACE_ORIGINAL) })
                        Text("Заменить в папке оригинала")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSaveSettingsDialog = false }) { Text("Готово") } }
        )
    }
}

@Composable
private fun ColorSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    displayText: String,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 12.sp, color = Color.LightGray)
            Text(displayText, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF81D4FA))
        }
        Slider(value = value, onValueChange = onValueChange, valueRange = valueRange, modifier = Modifier.height(30.dp))
    }
}
