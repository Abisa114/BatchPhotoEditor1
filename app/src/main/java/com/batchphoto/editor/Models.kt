package com.batchphoto.editor

import android.graphics.RectF
import android.net.Uri

enum class ResizeMode {
    FIXED_WIDTH,
    FIXED_HEIGHT
}

enum class SaveMode {
    CUSTOM_FOLDER,
    SAVE_IN_ORIGINAL_FOLDER,
    REPLACE_ORIGINAL
}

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
    val targetPixels: Int = 1000,
    val contrast: Float = 1.0f,
    val whiteBalance: Float = 0.0f,
    val redAdjust: Float = 0.0f,
    val blueAdjust: Float = 0.0f,
    val yellowAdjust: Float = 0.0f,
    val saveMode: SaveMode = SaveMode.CUSTOM_FOLDER,
    val customFolderUri: Uri? = null,
    val customFolderLabel: String = "Не выбрана (Pictures/BatchEditor)"
)
