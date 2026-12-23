package com.batchphoto.editor

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    BatchEditorScreen()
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
        basePreviewBitmap,
        settings.contrast,
        settings.whiteBalance,
        settings.redAdjust,
        settings.blueAdjust,
        settings.yellowAdjust
    ) {
        val base = basePreviewBitmap ?: return@remember null
        ImageProcessor.applyColorOnly(base, settings)
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                try {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                } catch (_: Exception) {
                }
            }
            val loaded = uris.map { uri ->
                PhotoItem(uri = uri, name = ImageProcessor.getFileName(context, uri))
            }
            photos = loaded
            currentIndex = 0
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            val docName = DocumentFile.fromTreeUri(context, uri)?.name ?: uri.lastPathSegment ?: "Выбранная папка"
            settings = settings.copy(
                saveMode = SaveMode.CUSTOM_FOLDER,
                customFolderUri = uri,
                customFolderLabel = docName
            )
        }
    }

    fun updateCurrentPhoto(transform: (PhotoItem) -> PhotoItem) {
        if (currentIndex in photos.indices) {
            photos = photos.toMutableList().also { list ->
                list[currentIndex] = transform(list[currentIndex])
            }
        }
    }

    fun applyAspectToCurrent(preset: AspectPreset, isPortrait: Boolean) {
        val item = currentPhoto ?: return
        val bmp = basePreviewBitmap ?: return
        val targetRatio = preset.ratio?.let { if (isPortrait) 1f / it else it }

        if (targetRatio == null) {
            updateCurrentPhoto {
                it.copy(aspectPreset = preset, isPortraitAspect = isPortrait)
            }
            return
        }

        val imgRatio = bmp.width.toFloat() / bmp.height.toFloat()
        val normRatio = targetRatio / imgRatio

        var w = 0.85f
        var h = w / normRatio
        if (h > 0.85f) {
            h = 0.85f
            w = h * normRatio
        }
        w = min(w, 1f)
        h = min(h, 1f)
        val l = (1f - w) / 2f
        val t = (1f - h) / 2f
        updateCurrentPhoto {
            it.copy(
                cropRect = RectF(l, t, l + w, t + h),
                aspectPreset = preset,
                isPortraitAspect = isPortrait
            )
        }
    }

    Row(modifier = Modifier.fillMaxSize().background(Color(0xFF181A1F))) {
        // ЛЕВАЯ ПАНЕЛЬ: Индивидуальная обрезка и предпросмотр
        Column(
            modifier = Modifier
                .weight(0.58f)
                .fillMaxHeight()
                .padding(12.dp)
        ) {
            // Верхняя панель выбора файлов
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { photoPickerLauncher.launch(arrayOf("image/*")) },
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Выбрать фото (${photos.size})")
                }

                if (photos.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { if (currentIndex > 0) currentIndex-- },
                        enabled = currentIndex > 0
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                    Text(
                        text = "${currentIndex + 1} / ${photos.size}",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    OutlinedButton(
                        onClick = { if (currentIndex < photos.lastIndex) currentIndex++ },
                        enabled = currentIndex < photos.lastIndex
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Вперёд")
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = {
                            updateCurrentPhoto {
                                it.copy(
                                    cropRect = RectF(0f, 0f, 1f, 1f),
                                    aspectPreset = AspectPreset.FREE,
                                    isPortraitAspect = false
                                )
                            }
                        }
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Сброс рамки")
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // Область превью с интерактивной рамкой
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF101215)),
                contentAlignment = Alignment.Center
            ) {
                if (currentPhoto == null) {
                    Text(
                        text = "Нажмите «Выбрать фото», чтобы загрузить снимки для пакетной обработки",
                        color = Color.Gray,
                        fontSize = 16.sp
                    )
                } else if (filteredPreviewBitmap != null) {
                    val activeRatio = currentPhoto.aspectPreset.ratio?.let {
                        if (currentPhoto.isPortraitAspect) 1f / it else it
                    }
                    InteractiveCropPreview(
                        bitmap = filteredPreviewBitmap,
                        cropRect = currentPhoto.cropRect,
                        aspectRatio = activeRatio,
                        onCropChanged = { newRect ->
                            updateCurrentPhoto { it.copy(cropRect = newRect) }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    CircularProgressIndicator()
                }
            }

            // Панель формата обрезки для ТЕКУЩЕГО фото
            if (currentPhoto != null) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Формат кадра:", fontSize = 13.sp, color = Color.LightGray)
                    AspectPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = currentPhoto.aspectPreset == preset,
                            onClick = { applyAspectToCurrent(preset, currentPhoto.isPortraitAspect) },
                            label = { Text(preset.label, fontSize = 12.sp) }
                        )
                    }
                    if (currentPhoto.aspectPreset != AspectPreset.FREE &&
                        currentPhoto.aspectPreset != AspectPreset.RATIO_1_1
                    ) {
                        FilterChip(
                            selected = currentPhoto.isPortraitAspect,
                            onClick = {
                                applyAspectToCurrent(
                                    currentPhoto.aspectPreset,
                                    !currentPhoto.isPortraitAspect
                                )
                            },
                            label = {
                                Text(
                                    if (currentPhoto.isPortraitAspect) "Вертикаль" else "Горизонталь",
                                    fontSize = 12.sp
                                )
                            }
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    itemsIndexed(photos) { idx, item ->
                        val selected = idx == currentIndex
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) Color(0xFF2B4C7E) else Color(0xFF252830))
                                .clickable { currentIndex = idx }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "${idx + 1}. ${item.name}",
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 140.dp),
                                color = if (selected) Color.White else Color.LightGray
                            )
                        }
                    }
                }
            }
        }

        // ПРАВАЯ ПАНЕЛЬ: Пакетные настройки (Пиксели + Цветокоррекция + Сохранение)
        Column(
            modifier = Modifier
                .weight(0.42f)
                .fillMaxHeight()
                .background(Color(0xFF20232A))
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Пакетные параметры", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                IconButton(onClick = { showSaveSettingsDialog = true }) {
                    Icon(Icons.Default.Settings, contentDescription = "Настройки сохранения")
                }
            }

            // Блок 1: Пакетное изменение размера по пикселям
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF282C34)),
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Размер по пикселям (для всех фото)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = settings.resizeMode == ResizeMode.FIXED_WIDTH,
                            onClick = { settings = settings.copy(resizeMode = ResizeMode.FIXED_WIDTH) },
                            label = { Text("Фикс. ширина") }
                        )
                        FilterChip(
                            selected = settings.resizeMode == ResizeMode.FIXED_HEIGHT,
                            onClick = { settings = settings.copy(resizeMode = ResizeMode.FIXED_HEIGHT) },
                            label = { Text("Фикс. высота") }
                        )
                    }
                    OutlinedTextField(
                        value = pixelInput,
                        onValueChange = { raw ->
                            val clean = raw.filter { it.isDigit() }.take(5)
                            pixelInput = clean
                            val parsed = clean.toIntOrNull()
                            if (parsed != null && parsed > 0) {
                                settings = settings.copy(targetPixels = parsed)
                            }
                        },
                        label = {
                            Text(
                                if (settings.resizeMode == ResizeMode.FIXED_WIDTH)
                                    "Ширина (px), высота — авто"
                                else
                                    "Высота (px), ширина — авто"
                            )
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Блок 2: Пакетная цветокоррекция
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF282C34)),
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Пакетная цветокоррекция", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        TextButton(onClick = {
                            settings = settings.copy(
                                contrast = 1.0f,
                                whiteBalance = 0f,
                                redAdjust = 0f,
                                blueAdjust = 0f,
                                yellowAdjust = 0f
                            )
                        }) {
                            Text("Сброс цвета", fontSize = 12.sp)
                        }
                    }

                    ColorSlider(
                        label = "Контраст",
                        value = settings.contrast,
                        valueRange = 0.5f..1.8f,
                        displayText = "${(settings.contrast * 100).roundToInt()}%",
                        onValueChange = { settings = settings.copy(contrast = it) }
                    )
                    ColorSlider(
                        label = "Баланс белого (тепло / холод)",
                        value = settings.whiteBalance,
                        valueRange = -1f..1f,
                        displayText = "${(settings.whiteBalance * 100).roundToInt()}",
                        onValueChange = { settings = settings.copy(whiteBalance = it) }
                    )
                    ColorSlider(
                        label = "Красный канал",
                        value = settings.redAdjust,
                        valueRange = -1f..1f,
                        displayText = "${(settings.redAdjust * 100).roundToInt()}",
                        onValueChange = { settings = settings.copy(redAdjust = it) }
                    )
                    ColorSlider(
                        label = "Синий канал",
                        value = settings.blueAdjust,
                        valueRange = -1f..1f,
                        displayText = "${(settings.blueAdjust * 100).roundToInt()}",
                        onValueChange = { settings = settings.copy(blueAdjust = it) }
                    )
                    ColorSlider(
                        label = "Жёлтый оттенок",
                        value = settings.yellowAdjust,
                        valueRange = -1f..1f,
                        displayText = "${(settings.yellowAdjust * 100).roundToInt()}",
                        onValueChange = { settings = settings.copy(yellowAdjust = it) }
                    )
                }
            }

            // Блок 3: Текущий режим сохранения (краткий статус + кнопка настроек)
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF282C34)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().clickable { showSaveSettingsDialog = true }
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Режим сохранения", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        val modeDesc = when (settings.saveMode) {
                            SaveMode.CUSTOM_FOLDER -> "В папку: ${settings.customFolderLabel}"
                            SaveMode.SAVE_IN_ORIGINAL_FOLDER -> "Сохранить копию в папке оригинала"
                            SaveMode.REPLACE_ORIGINAL -> "Заменить оригинальные файлы"
                        }
                        Text(modeDesc, fontSize = 12.sp, color = Color(0xFF81D4FA))
                    }
                    Icon(Icons.Default.FolderOpen, contentDescription = null, tint = Color(0xFF81D4FA))
                }
            }

            // Кнопка пакетного запуска
            if (isProcessing) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(
                        progress = { if (progressTotal > 0) progressCurrent.toFloat() / progressTotal else 0f },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Обработано $progressCurrent из $progressTotal...", fontSize = 13.sp)
                }
            } else {
                Button(
                    onClick = {
                        if (photos.isEmpty()) return@Button
                        scope.launch {
                            isProcessing = true
                            progressCurrent = 0
                            progressTotal = photos.size
                            var okCount = 0
                            withContext(Dispatchers.IO) {
                                photos.forEachIndexed { index, item ->
                                    val processed = ImageProcessor.processFullPhoto(context, item, settings)
                                    if (processed != null) {
                                        val saved = ImageProcessor.saveProcessedBitmap(context, processed, item, settings)
                                        if (saved) okCount++
                                        processed.recycle()
                                    }
                                    withContext(Dispatchers.Main) {
                                        progressCurrent = index + 1
                                    }
                                }
                            }
                            isProcessing = false
                            Toast.makeText(
                                context,
                                "Готово! Обработано: $okCount из ${photos.size}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    },
                    enabled = photos.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Применить ко всем (${photos.size})", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    // Диалог настроек сохранения
    if (showSaveSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSaveSettingsDialog = false },
            title = { Text("Настройки сохранения") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { settings = settings.copy(saveMode = SaveMode.CUSTOM_FOLDER) }
                    ) {
                        RadioButton(
                            selected = settings.saveMode == SaveMode.CUSTOM_FOLDER,
                            onClick = { settings = settings.copy(saveMode = SaveMode.CUSTOM_FOLDER) }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text("В выбранную папку", fontWeight = FontWeight.Medium)
                            Text(settings.customFolderLabel, fontSize = 12.sp, color = Color.Gray)
                        }
                    }

                    OutlinedButton(
                        onClick = { folderPickerLauncher.launch(null) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Выбрать папку на устройстве")
                    }

                    HorizontalDivider()

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { settings = settings.copy(saveMode = SaveMode.SAVE_IN_ORIGINAL_FOLDER) }
                    ) {
                        RadioButton(
                            selected = settings.saveMode == SaveMode.SAVE_IN_ORIGINAL_FOLDER,
                            onClick = { settings = settings.copy(saveMode = SaveMode.SAVE_IN_ORIGINAL_FOLDER) }
                        )
                        Column {
                            Text("Сохранить в папке оригинала", fontWeight = FontWeight.Medium)
                            Text("Создаст рядом файл с суффиксом _edited.jpg", fontSize = 12.sp, color = Color.Gray)
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { settings = settings.copy(saveMode = SaveMode.REPLACE_ORIGINAL) }
                    ) {
                        RadioButton(
                            selected = settings.saveMode == SaveMode.REPLACE_ORIGINAL,
                            onClick = { settings = settings.copy(saveMode = SaveMode.REPLACE_ORIGINAL) }
                        )
                        Column {
                            Text("Заменить в папке оригинала", fontWeight = FontWeight.Medium)
                            Text("Перезапишет исходные фотографии", fontSize = 12.sp, color = Color(0xFFFFAB91))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSaveSettingsDialog = false }) {
                    Text("Готово")
                }
            }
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, fontSize = 12.sp, color = Color.LightGray)
            Text(displayText, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF81D4FA))
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier.height(30.dp)
        )
    }
}
