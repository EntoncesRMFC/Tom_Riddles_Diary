package com.notebook.parchmentai.ui

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.notebook.parchmentai.model.Stroke
import com.notebook.parchmentai.network.ReplyFailure
import com.notebook.parchmentai.shader.INK_DISSOLVE_SHADER
import com.notebook.parchmentai.viewmodel.ApiKeyStatus
import com.notebook.parchmentai.viewmodel.AppLanguage
import com.notebook.parchmentai.viewmodel.CalligraphyStyle
import com.notebook.parchmentai.viewmodel.EntryItem
import com.notebook.parchmentai.viewmodel.InkModelStatus
import com.notebook.parchmentai.viewmodel.ParchmentViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ParchmentNotebookScreen(
    viewModel: ParchmentViewModel
) {
    val appLanguage by viewModel.appLanguage.collectAsState()
    val calligraphyStyle by viewModel.calligraphyStyle.collectAsState()
    val apiKeyInput by viewModel.apiKeyInput.collectAsState()
    val apiKeyStatus by viewModel.apiKeyStatus.collectAsState()

    var showSettingsPage by remember { mutableStateOf(false) }
    val strokes = remember { mutableStateListOf<Stroke>() }

    if (showSettingsPage) {
        ParchmentSettingsScreen(
            appLanguage = appLanguage,
            calligraphyStyle = calligraphyStyle,
            savedApiKey = apiKeyInput,
            apiKeyStatus = apiKeyStatus,
            onLanguageSelected = { viewModel.setAppLanguage(it) },
            onStyleSelected = { viewModel.setCalligraphyStyle(it) },
            onVerifyAndSaveKey = { viewModel.verifyAndSaveApiKey(it) },
            onBack = { showSettingsPage = false }
        )
    } else {
        NotebookCanvasMainContent(
            viewModel = viewModel,
            strokes = strokes,
            apiKeyStatus = apiKeyStatus,
            onOpenSettings = { showSettingsPage = true }
        )
    }
}

@Composable
private fun NotebookCanvasMainContent(
    viewModel: ParchmentViewModel,
    strokes: SnapshotStateList<Stroke>,
    apiKeyStatus: ApiKeyStatus,
    onOpenSettings: () -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val entries by viewModel.entries.collectAsState()
    val modelStatus by viewModel.modelStatus.collectAsState()
    val calligraphyStyle by viewModel.calligraphyStyle.collectAsState()
    val appLanguage by viewModel.appLanguage.collectAsState()
    val isEn = appLanguage == AppLanguage.EN

    var fadingStrokes by remember { mutableStateOf(emptyList<Stroke>()) }
    var currentStroke by remember { mutableStateOf<Stroke?>(null, neverEqualPolicy()) }
    var recognitionJob by remember { mutableStateOf<Job?>(null) }
    var recognizing by remember { mutableStateOf(false) }
    var recognitionFailed by remember { mutableStateOf(false) }
    val timing = remember { HandwritingTiming() }

    fun stopRecognition() {
        recognitionJob?.cancel()
        recognitionJob = null
        recognizing = false
        recognitionFailed = false
    }

    fun submitInk(waitMillis: Long, penUpAt: Long? = null) {
        stopRecognition()
        if (strokes.isEmpty() || modelStatus != InkModelStatus.READY) return
        val snapshot = strokes.toList()
        val language = appLanguage
        recognitionJob = coroutineScope.launch {
            val recognition = async {
                delay(minOf(140L, waitMillis))
                val question = viewModel.recognizeQuestion(snapshot, language)
                question to SystemClock.uptimeMillis()
            }
            delay(waitMillis)
            recognizing = !recognition.isCompleted
            val (question, recognizedAt) = recognition.await()
            recognizing = false
            recognitionJob = null
            if (question == null) {
                recognitionFailed = true
            } else {
                fadingStrokes = snapshot
                strokes.clear()
                timing.reset()
                viewModel.submitQuestion(question, snapshot, penUpAt, waitMillis, recognizedAt)
            }
        }
    }

    val dissolveAnim = remember { Animatable(0f) }
    val runtimeShader = remember { RuntimeShader(INK_DISSOLVE_SHADER) }

    val answerTextStyle = remember(calligraphyStyle) {
        buildCalligraphyTextStyle(calligraphyStyle)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val bgBrush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFFF3E7CA),
                        Color(0xFFE6D4AE),
                        Color(0xFFD4BC91)
                    ),
                    radius = size.maxDimension * 0.75f
                )
                val lineStep = 44.dp.toPx()
                val marginX = 34.dp.toPx()
                val lineColor = Color(0xFFC4AC82).copy(alpha = 0.55f)
                val marginLineColor = Color(0xFFB77B68).copy(alpha = 0.35f)

                onDrawBehind {
                    drawRect(brush = bgBrush)
                    drawLine(
                        color = marginLineColor,
                        start = Offset(marginX, 0f),
                        end = Offset(marginX, size.height),
                        strokeWidth = 1.2.dp.toPx()
                    )
                    var y = lineStep
                    while (y < size.height) {
                        drawLine(
                            color = lineColor,
                            start = Offset(0f, y),
                            end = Offset(size.width, y),
                            strokeWidth = 1.dp.toPx()
                        )
                        y += lineStep
                    }
                }
            }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        stopRecognition()
                        timing.penDown(SystemClock.uptimeMillis())
                        down.consume()
                        viewModel.onUserStartWriting()
                        val stroke = Stroke().apply { addPoint(down.position.x, down.position.y) }
                        currentStroke = stroke
                        val finished = drag(down.id) { change ->
                            change.consume()
                            if (stroke.addPoint(change.position.x, change.position.y)) currentStroke = stroke
                        }
                        strokes.add(stroke)
                        currentStroke = null
                        if (finished) {
                            val penUpAt = SystemClock.uptimeMillis()
                            val waitMillis = timing.penUp(penUpAt, appLanguage == AppLanguage.EN)
                            submitInk(waitMillis, penUpAt)
                        }
                    }
                }
        ) {
            NonOverlappingAnswersLayer(
                entries = entries,
                isEn = isEn,
                apiKeyStatus = apiKeyStatus,
                textStyle = answerTextStyle,
                onRetryReply = viewModel::retryReply,
                onOpenSettings = onOpenSettings
            )

            if (fadingStrokes.isNotEmpty()) {
                LaunchedEffect(fadingStrokes) {
                    dissolveAnim.snapTo(0f)
                    dissolveAnim.animateTo(1f, tween(550, easing = FastOutSlowInEasing))
                    fadingStrokes = emptyList()
                }
                Canvas(Modifier.fillMaxSize().graphicsLayer {
                    if (dissolveAnim.value > 0f) {
                        runtimeShader.setFloatUniform("progress", dissolveAnim.value)
                        runtimeShader.setFloatUniform("resolution", size.width, size.height)
                        renderEffect = RenderEffect.createRuntimeShaderEffect(
                            runtimeShader, "compositedContent"
                        ).asComposeRenderEffect()
                    }
                }) {
                    for (stroke in fadingStrokes) drawInkStroke(stroke)
                }
            }

            // Keep completed ink in its own display list while the pen is moving.
            Canvas(Modifier.fillMaxSize().graphicsLayer()) {
                for (stroke in strokes) drawInkStroke(stroke)
            }
            Canvas(Modifier.fillMaxSize().graphicsLayer()) {
                currentStroke?.let { drawInkStroke(it) }
            }
        }

        val notice = when {
            modelStatus == InkModelStatus.CHECKING -> if (isEn) "Preparing handwriting recognition…" else "正在准备手写识别…"
            modelStatus == InkModelStatus.DOWNLOADING -> if (isEn) "Downloading handwriting model…" else "正在下载手写模型…"
            modelStatus == InkModelStatus.FAILED -> if (isEn) "Could not load the handwriting model. Check your connection." else "无法加载手写模型，请检查网络。"
            recognizing -> if (isEn) "Reading your handwriting…" else "正在识别笔迹…"
            recognitionFailed -> if (isEn) "No text recognized. Keep writing or retry." else "未能识别文字，可继续书写或重试。"
            strokes.isNotEmpty() && recognitionJob == null && currentStroke == null ->
                if (isEn) "Your handwriting is ready to be read." else "笔迹已保留，可以继续书写或识别。"
            else -> null
        }
        if (notice != null) {
            val busy = recognizing || modelStatus == InkModelStatus.CHECKING || modelStatus == InkModelStatus.DOWNLOADING
            Surface(
                color = Color(0xFFF3E7CA),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.align(Alignment.TopCenter).padding(12.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = Color(0xFF6D4C41), strokeWidth = 2.dp)
                    }
                    Text(
                        text = notice,
                        modifier = Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite },
                        color = Color(0xFF5D4037),
                        fontSize = 13.sp
                    )
                    if (modelStatus == InkModelStatus.FAILED) {
                        TextButton(onClick = viewModel::loadLanguageModel) { Text(if (isEn) "Retry" else "重试") }
                    } else if (!busy) {
                        TextButton(onClick = { submitInk(0L) }) { Text(if (isEn) "Recognize" else "识别") }
                    }
                }
            }
        }

        // 3. 屏幕右下角半透明悬浮控制按钮（清屏键 + 设置键 + 版本号暗印）
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 18.dp, bottom = 20.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 半透明清屏按钮
                Surface(
                    onClick = {
                        stopRecognition()
                        timing.reset()
                        strokes.clear()
                        currentStroke = null
                        fadingStrokes = emptyList()
                        viewModel.clearPage()
                    },
                    shape = CircleShape,
                    color = Color(0xFF5D4037).copy(alpha = 0.25f),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = if (isEn) "Clear Page" else "清屏",
                            tint = Color(0xFF3E2723).copy(alpha = 0.72f),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                // 半透明设置按钮
                Surface(
                    onClick = onOpenSettings,
                    shape = CircleShape,
                    color = Color(0xFF5D4037).copy(alpha = 0.25f),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = if (isEn) "Settings" else "设置",
                            tint = Color(0xFF3E2723).copy(alpha = 0.72f),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            Text(
                text = "v0.0.5",
                fontSize = 10.sp,
                fontFamily = FontFamily.Serif,
                color = Color(0xFF6D4C41).copy(alpha = 0.45f),
                modifier = Modifier.padding(end = 4.dp)
            )
        }
    }
}

private fun DrawScope.drawInkStroke(stroke: Stroke) {
    drawPath(
        stroke.corePath, stroke.color.copy(alpha = 0.18f),
        style = stroke.haloStyle
    )
    if (stroke.segments.isEmpty()) {
        val point = stroke.points.first()
        drawCircle(stroke.color, radius = stroke.tipStyle.width / 2f, center = Offset(point.x, point.y))
    } else {
        for (segment in stroke.segments) {
            drawPath(segment.path, stroke.color, style = segment.style)
        }
    }
}

@Composable
private fun NonOverlappingAnswersLayer(
    entries: List<EntryItem>,
    isEn: Boolean,
    apiKeyStatus: ApiKeyStatus,
    textStyle: TextStyle,
    onRetryReply: (Long) -> Unit,
    onOpenSettings: () -> Unit
) {
    Layout(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 42.dp, end = 28.dp),
        content = {
            for (entry in entries) {
                key(entry.id) {
                    val needsKey = (entry.failure == ReplyFailure.MISSING_KEY || entry.failure == ReplyFailure.AUTHENTICATION) &&
                        (apiKeyStatus == ApiKeyStatus.MISSING || apiKeyStatus == ApiKeyStatus.INVALID)
                    AnswerEntryBlock(
                        entry = entry,
                        isEn = isEn,
                        textStyle = textStyle,
                        needsKey = needsKey,
                        onRetry = if (needsKey) onOpenSettings else { { onRetryReply(entry.id) } }
                    )
                }
            }
        }
    ) { measurables, constraints ->
        val topMarginPx = 28.dp.roundToPx()
        val bottomMarginPx = 88.dp.roundToPx()
        val itemGapPx = 18.dp.roundToPx()

        val looseConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(looseConstraints) }

        val placement = AnswerPlacement(topMarginPx, itemGapPx)
        val resolvedTops = IntArray(placeables.size) { i ->
            placement.place(entries[i].desiredY.toInt(), placeables[i].height)
        }

        val availableHeight = (constraints.maxHeight - bottomMarginPx).coerceAtLeast(topMarginPx)
        val upwardShift = (placement.maxBottom - availableHeight).coerceAtLeast(0)

        layout(constraints.maxWidth, constraints.maxHeight) {
            for (i in placeables.indices) {
                val finalY = (resolvedTops[i] - upwardShift).coerceAtLeast(topMarginPx / 2)
                placeables[i].placeRelative(x = 0, y = finalY)
            }
        }
    }
}

@Composable
private fun AnswerEntryBlock(
    entry: EntryItem,
    isEn: Boolean,
    textStyle: TextStyle,
    needsKey: Boolean,
    onRetry: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Q: ${entry.question}",
            fontSize = 13.sp,
            fontFamily = FontFamily.Serif,
            fontStyle = FontStyle.Italic,
            color = Color(0xFF795548).copy(alpha = 0.8f)
        )
        Spacer(modifier = Modifier.height(3.dp))
        if (entry.answer.isNotEmpty()) {
            Text(text = entry.answer, style = textStyle)
        }
        if (entry.replying && entry.answer.isEmpty()) {
            Text(
                text = if (isEn) "Waiting for a reply…" else "正在等待回信…",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF795548)
            )
        }
        if (entry.failure != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.failure.message(isEn),
                    modifier = Modifier.weight(1f),
                    fontSize = 13.sp,
                    color = Color(0xFF795548)
                )
                TextButton(onClick = onRetry) {
                    Text(
                        if (needsKey) {
                            if (isEn) "Settings" else "设置"
                        } else {
                            if (isEn) "Retry" else "重试"
                        }
                    )
                }
            }
        }
    }
}

private fun ReplyFailure.message(isEn: Boolean): String = when (this) {
    ReplyFailure.MISSING_KEY -> if (isEn) "Add a DeepSeek API key to receive a reply." else "添加 DeepSeek API 密钥后即可接收回信。"
    ReplyFailure.AUTHENTICATION -> if (isEn) "DeepSeek rejected the API key." else "DeepSeek 密钥验证失败。"
    ReplyFailure.BALANCE -> if (isEn) "Your DeepSeek balance is too low." else "DeepSeek 余额不足。"
    ReplyFailure.RATE_LIMIT -> if (isEn) "DeepSeek rate limit reached. Try again shortly." else "请求过于频繁，请稍后重试。"
    ReplyFailure.TIMEOUT -> if (isEn) "The reply timed out." else "等待回信超时。"
    ReplyFailure.NETWORK -> if (isEn) "Could not connect to DeepSeek." else "无法连接 DeepSeek，请检查网络。"
    ReplyFailure.SERVICE -> if (isEn) "DeepSeek could not process the request." else "DeepSeek 暂时无法处理请求。"
    ReplyFailure.INCOMPLETE -> if (isEn) "The reply did not finish." else "回信未完整送达，请重试。"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ParchmentSettingsScreen(
    appLanguage: AppLanguage,
    calligraphyStyle: CalligraphyStyle,
    savedApiKey: String,
    apiKeyStatus: ApiKeyStatus,
    onLanguageSelected: (AppLanguage) -> Unit,
    onStyleSelected: (CalligraphyStyle) -> Unit,
    onVerifyAndSaveKey: (String) -> Unit,
    onBack: () -> Unit
) {
    val isEn = (appLanguage == AppLanguage.EN)
    var keyDraft by remember(savedApiKey) { mutableStateOf(savedApiKey) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = if (isEn) "Back" else "返回",
                            tint = Color(0xFF3E2723)
                        )
                    }
                },
                title = {
                    Text(
                        text = if (isEn) "Notebook Settings (v0.0.5)" else "笔记本设置 (v0.0.5)",
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 19.sp,
                        color = Color(0xFF3E2723)
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFFE3CFA8)
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFFEDE0C4))
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFF6EBD4)),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = if (isEn) "1. Language & Recognition Mode" else "1. 语言与手写识别切换",
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = Color(0xFF3E2723)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (isEn) {
                            "Changes the interface and handwriting language. The first use of each language requires a model download."
                        } else {
                            "同时切换界面和手写识别语言。首次使用该语言时需要下载模型。"
                        },
                        fontSize = 12.sp,
                        color = Color(0xFF6D4C41)
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    for (lang in AppLanguage.entries) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onLanguageSelected(lang) }
                                .padding(vertical = 6.dp)
                        ) {
                            RadioButton(
                                selected = (appLanguage == lang),
                                onClick = { onLanguageSelected(lang) },
                                colors = RadioButtonDefaults.colors(selectedColor = Color(0xFF5D4037))
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (isEn) lang.displayNameEn else lang.displayNameZh,
                                fontFamily = FontFamily.Serif,
                                fontSize = 15.sp,
                                color = Color(0xFF2B1B12)
                            )
                        }
                    }
                }
            }

            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFF6EBD4)),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = if (isEn) "2. Calligraphy & Ink Typography" else "2. 字迹风格选项",
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = Color(0xFF3E2723)
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    for (style in CalligraphyStyle.entries) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onStyleSelected(style) }
                                .padding(vertical = 6.dp)
                        ) {
                            RadioButton(
                                selected = (calligraphyStyle == style),
                                onClick = { onStyleSelected(style) },
                                colors = RadioButtonDefaults.colors(selectedColor = Color(0xFF5D4037))
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (isEn) style.labelEn else style.labelZh,
                                style = buildCalligraphyTextStyle(style).copy(fontSize = 16.sp)
                            )
                        }
                    }
                }
            }

            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFF6EBD4)),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = if (isEn) "3. DeepSeek API Key & Verification" else "3. DeepSeek API 密钥与可用性检测",
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = Color(0xFF3E2723)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (isEn) {
                            "Use your own DeepSeek API key to receive replies."
                        } else {
                            "填写自己的 DeepSeek API 密钥后即可接收回信。"
                        },
                        fontSize = 12.sp,
                        color = Color(0xFF6D4C41)
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        label = { Text(if (isEn) "DeepSeek API Key" else "输入 DeepSeek API 密钥") },
                        placeholder = { Text("sk-...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            when (apiKeyStatus) {
                                ApiKeyStatus.VALID -> {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = Color(0xFF2E7D32),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (isEn) "Key Valid (Ready)" else "密钥可用",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFF2E7D32)
                                    )
                                }
                                ApiKeyStatus.VERIFYING -> {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = Color(0xFF6D4C41)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = if (isEn) "Verifying key..." else "正在检测密钥可用性...",
                                        fontSize = 13.sp,
                                        color = Color(0xFF6D4C41)
                                    )
                                }
                                ApiKeyStatus.INVALID -> {
                                    Icon(
                                        Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = Color(0xFFC62828),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (isEn) {
                                            "Invalid API key"
                                        } else {
                                            "密钥无效"
                                        },
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFFC62828)
                                    )
                                }
                                ApiKeyStatus.UNAVAILABLE -> {
                                    Text(
                                        text = if (isEn) "Verification unavailable. Try again." else "暂时无法验证，请重试。",
                                        fontSize = 13.sp,
                                        color = Color(0xFF8D6E63)
                                    )
                                }
                                ApiKeyStatus.MISSING -> {
                                    Icon(
                                        Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = Color(0xFF8D6E63),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (isEn) {
                                            "API key not set"
                                        } else {
                                            "未配置密钥"
                                        },
                                        fontSize = 13.sp,
                                        color = Color(0xFF8D6E63)
                                    )
                                }
                            }
                        }

                        Button(
                            onClick = { onVerifyAndSaveKey(keyDraft) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF5D4037))
                        ) {
                            Text(
                                text = if (isEn) "Verify & Save" else "检测并保存",
                                color = Color(0xFFF6EBD4)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun buildCalligraphyTextStyle(style: CalligraphyStyle): TextStyle {
    val inkShadow = Shadow(
        color = Color(0x503E2723),
        offset = Offset(0.8f, 1.2f),
        blurRadius = 3.2f
    )

    return when (style) {
        CalligraphyStyle.CURSIVE_FLOURISH -> TextStyle(
            fontFamily = FontFamily.Cursive,
            fontStyle = FontStyle.Italic,
            fontWeight = FontWeight.Medium,
            fontSize = 20.sp,
            lineHeight = 31.sp,
            letterSpacing = 1.2.sp,
            color = Color(0xFF2B1B12),
            shadow = inkShadow,
            textGeometricTransform = TextGeometricTransform(
                scaleX = 1.03f,
                skewX = -0.16f
            )
        )
        CalligraphyStyle.VINTAGE_ITALIC -> TextStyle(
            fontFamily = FontFamily.Serif,
            fontStyle = FontStyle.Italic,
            fontWeight = FontWeight.Normal,
            fontSize = 19.sp,
            lineHeight = 30.sp,
            letterSpacing = 0.8.sp,
            color = Color(0xFF332218),
            shadow = inkShadow,
            textGeometricTransform = TextGeometricTransform(
                scaleX = 1.0f,
                skewX = -0.12f
            )
        )
        CalligraphyStyle.CLASSIC_QUILL -> TextStyle(
            fontFamily = FontFamily.Serif,
            fontStyle = FontStyle.Normal,
            fontWeight = FontWeight.Medium,
            fontSize = 18.sp,
            lineHeight = 29.sp,
            letterSpacing = 0.5.sp,
            color = Color(0xFF1F1610),
            shadow = inkShadow
        )
    }
}
