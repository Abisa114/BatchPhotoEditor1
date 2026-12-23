package com.batchphoto.editor

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import androidx.exifinterface.media.ExifInterface
import kotlin.math.max
import kotlin.math.roundToInt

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
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null

        var sampleSize = 1
        if (maxSide != null) {
            val longest = max(options.outWidth, options.outHeight)
            while (longest / sampleSize > maxSide * 2) {
                sampleSize *= 2
            }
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
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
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
        } else {
            raw
        }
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
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(buildColorMatrix(settings))
        }
        canvas.drawBitmap(source, 0f, 0f, paint)
        return output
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

        val targetPx = settings.targetPixels.coerceIn(32, 12000)
        val (outW, outH) = when (settings.resizeMode) {
            ResizeMode.FIXED_WIDTH -> {
                val ratio = targetPx.toFloat() / cropW.toFloat()
                targetPx to max(1, (cropH * ratio).roundToInt())
            }
            ResizeMode.FIXED_HEIGHT -> {
                val ratio = targetPx.toFloat() / cropH.toFloat()
                max(1, (cropW * ratio).roundToInt()) to targetPx
            }
        }

        val result = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(buildColorMatrix(settings))
        }
        val srcRect = Rect(left, top, left + cropW, top + cropH)
        val dstRect = RectF(0f, 0f, outW.toFloat(), outH.toFloat())
        canvas.drawBitmap(original, srcRect, dstRect, paint)
        original.recycle()
        return result
    }

    fun saveProcessedBitmap(
        context: Context,
        bitmap: Bitmap,
        item: PhotoItem,
        settings: BatchSettings
    ): Boolean {
        val baseName = item.name.substringBeforeLast('.')
        val editedName = "${baseName}_edited.jpg"

        return try {
            when (settings.saveMode) {
                SaveMode.REPLACE_ORIGINAL -> {
                    context.contentResolver.openOutputStream(item.uri, "wt")?.use { out ->
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 94, out)
                    } != null
                }

                SaveMode.SAVE_IN_ORIGINAL_FOLDER -> {
                    val parentFolder = DocumentFile.fromSingleUri(context, item.uri)?.parentFile
                    if (parentFolder != null && parentFolder.canWrite()) {
                        val target = parentFolder.createFile("image/jpeg", editedName) ?: return false
                        context.contentResolver.openOutputStream(target.uri)?.use { out ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 94, out)
                        } != null
                    } else {
                        val relPath = getOriginalRelativePath(context, item.uri) ?: "${Environment.DIRECTORY_PICTURES}/BatchEditor"
                        saveToMediaStore(context, bitmap, editedName, relPath)
                    }
                }

                SaveMode.CUSTOM_FOLDER -> {
                    val folderUri = settings.customFolderUri
                    if (folderUri != null) {
                        val tree = DocumentFile.fromTreeUri(context, folderUri) ?: return false
                        val existing = tree.findFile(editedName)
                        existing?.delete()
                        val target = tree.createFile("image/jpeg", editedName) ?: return false
                        context.contentResolver.openOutputStream(target.uri)?.use { out ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 94, out)
                        } != null
                    } else {
                        saveToMediaStore(context, bitmap, editedName, "${Environment.DIRECTORY_PICTURES}/BatchEditor")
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
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.Images.Media.RELATIVE_PATH),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun saveToMediaStore(
        context: Context,
        bitmap: Bitmap,
        fileName: String,
        relativePath: String
    ): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return false

        context.contentResolver.openOutputStream(uri)?.use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 94, out)
        } ?: return false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
        }
        return true
    }
}
