package com.batchphoto.editor

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.min

@Composable
fun InteractiveCropPreview(
    bitmap: Bitmap,
    cropRect: RectF,
    aspectRatio: Float?,
    onCropChanged: (RectF) -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(
        modifier = modifier.background(Color(0xFF121417)),
        contentAlignment = Alignment.Center
    ) {
        val density = LocalDensity.current
        val maxW = with(density) { maxWidth.toPx() }
        val maxH = with(density) { maxHeight.toPx() }

        val scale = min(maxW / bitmap.width.toFloat(), maxH / bitmap.height.toFloat())
        val dispW = bitmap.width * scale
        val dispH = bitmap.height * scale
        val dispWDp = with(density) { dispW.toDp() }
        val dispHDp = with(density) { dispH.toDp() }

        var activeHandle by remember { mutableIntStateOf(-1) }

        Box(modifier = Modifier.size(dispWDp, dispHDp)) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize()
            )

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(cropRect, aspectRatio, dispW, dispH) {
                        detectDragGestures(
                            onDragStart = { startOffset ->
                                val l = cropRect.left * dispW
                                val t = cropRect.top * dispH
                                val r = cropRect.right * dispW
                                val b = cropRect.bottom * dispH
                                val threshold = 56f

                                val corners = listOf(
                                    Offset(l, t),
                                    Offset(r, t),
                                    Offset(l, b),
                                    Offset(r, b)
                                )
                                var found = -1
                                corners.forEachIndexed { idx, pt ->
                                    if (hypot(startOffset.x - pt.x, startOffset.y - pt.y) <= threshold) {
                                        found = idx
                                    }
                                }
                                activeHandle = if (found != -1) {
                                    found
                                } else if (startOffset.x in l..r && startOffset.y in t..b) {
                                    4
                                } else {
                                    -1
                                }
                            },
                            onDragEnd = { activeHandle = -1 },
                            onDragCancel = { activeHandle = -1 },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                if (activeHandle == -1) return@detectDragGestures

                                val dx = dragAmount.x / dispW
                                val dy = dragAmount.y / dispH
                                var l = cropRect.left
                                var t = cropRect.top
                                var r = cropRect.right
                                var b = cropRect.bottom
                                val minSize = 0.08f
                                val imgRatio = bitmap.width.toFloat() / bitmap.height.toFloat()

                                if (activeHandle == 4) {
                                    val w = r - l
                                    val h = b - t
                                    l = (l + dx).coerceIn(0f, 1f - w)
                                    t = (t + dy).coerceIn(0f, 1f - h)
                                    r = l + w
                                    b = t + h
                                } else {
                                    when (activeHandle) {
                                        0 -> {
                                            l = (l + dx).coerceIn(0f, r - minSize)
                                            t = (t + dy).coerceIn(0f, b - minSize)
                                        }
                                        1 -> {
                                            r = (r + dx).coerceIn(l + minSize, 1f)
                                            t = (t + dy).coerceIn(0f, b - minSize)
                                        }
                                        2 -> {
                                            l = (l + dx).coerceIn(0f, r - minSize)
                                            b = (b + dy).coerceIn(t + minSize, 1f)
                                        }
                                        3 -> {
                                            r = (r + dx).coerceIn(l + minSize, 1f)
                                            b = (b + dy).coerceIn(t + minSize, 1f)
                                        }
                                    }

                                    if (aspectRatio != null) {
                                        val normRatio = aspectRatio / imgRatio
                                        val currentW = r - l
                                        var targetH = currentW / normRatio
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
                val l = cropRect.left * size.width
                val t = cropRect.top * size.height
                val r = cropRect.right * size.width
                val b = cropRect.bottom * size.height
                val w = r - l
                val h = b - t

                val dimColor = Color.Black.copy(alpha = 0.55f)
                drawRect(dimColor, Offset(0f, 0f), Size(size.width, t))
                drawRect(dimColor, Offset(0f, b), Size(size.width, size.height - b))
                drawRect(dimColor, Offset(0f, t), Size(l, h))
                drawRect(dimColor, Offset(r, t), Size(size.width - r, h))

                drawRect(
                    color = Color(0xFF4FC3F7),
                    topLeft = Offset(l, t),
                    size = Size(w, h),
                    style = Stroke(width = 3f)
                )

                val gridColor = Color.White.copy(alpha = 0.35f)
                drawLine(gridColor, Offset(l + w / 3f, t), Offset(l + w / 3f, b), 1.5f)
                drawLine(gridColor, Offset(l + 2f * w / 3f, t), Offset(l + 2f * w / 3f, b), 1.5f)
                drawLine(gridColor, Offset(l, t + h / 3f), Offset(r, t + h / 3f), 1.5f)
                drawLine(gridColor, Offset(l, t + 2f * h / 3f), Offset(r, t + 2f * h / 3f), 1.5f)

                val handleRadius = 14f
                listOf(
                    Offset(l, t),
                    Offset(r, t),
                    Offset(l, b),
                    Offset(r, b)
                ).forEach { corner ->
                    drawCircle(Color(0xFF4FC3F7), radius = handleRadius, center = corner)
                    drawCircle(Color.White, radius = handleRadius * 0.55f, center = corner)
                }
            }
        }
    }
}
