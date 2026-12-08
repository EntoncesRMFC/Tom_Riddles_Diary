package com.notebook.parchmentai.ui

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.notebook.parchmentai.model.Stroke
import com.notebook.parchmentai.shader.INK_DISSOLVE_SHADER
import com.notebook.parchmentai.viewmodel.ApiKeyStatus
import com.notebook.parchmentai.viewmodel.AppLanguage
import com.notebook.parchmentai.viewmodel.CalligraphyStyle
import com.notebook.parchmentai.viewmodel.EntryItem
import com.notebook.parchmentai.viewmodel.ParchmentViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun ParchmentNotebookScreen(
    viewModel: ParchmentViewModel
) {
    val appLanguage by viewModel.appLanguage.collectAsState()
    val calligraphyStyle by viewModel.calligraphyStyle.collectAsState()
    val apiKeyInput by viewModel.apiKeyInput.collectAsState()
    val apiKeyStatus by viewModel.apiKeyStatus.collectAsState()

    var showSettingsPage by remember { mutableStateOf(false) }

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
            onOpenSettings = { showSettingsPage = true }
        )
    }
}

@Composable
private fun NotebookCanvasMainContent(
    viewModel: ParchmentViewModel,
    onOpenSettings: () -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val entries by viewModel.entries.collectAsState()
    val questionText by viewModel.currentQuestionText.collectAsState()
    val streamingAnswer by viewModel.currentStreamingAnswer.collectAsState()
    val streamingPos by viewModel.activeAnswerPosition.collectAsState()
    val calligraphyStyle by viewModel.calligraphyStyle.collectAsState()
    val appLanguage by viewModel.appLanguage.collectAsState()

    val isEn = (appLanguage == AppLanguage.EN)

    val strokes = remember { mutableStateListOf<Stroke>() }
    var fadingStrokes by remember { mutableStateOf(emptyList<Stroke>()) }
    var currentStroke by remember { mutableStateOf<Stroke?>(null, neverEqualPolicy()) }
    var debounceJob by remember { mutableStateOf<Job?>(null) }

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
        // 1. 智能防重叠回答排版层（在原有字迹上书写时自动顺延至旧回答下方，绝不覆盖）
        NonOverlappingAnswersLayer(
            entries = entries,
            activeQuestion = questionText,
            activeStreamingAnswer = streamingAnswer,
            activeDesiredY = streamingPos.y,
            textStyle = answerTextStyle
        )

        // 2. 手写输入与 AGSL 墨水溶解画布层
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            debounceJob?.cancel()
                            viewModel.onUserStartWriting()
                            val stroke = Stroke().apply {
                                addPoint(offset.x, offset.y)
                            }
                            currentStroke = stroke
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val stroke = currentStroke
                            if (stroke != null && stroke.addPoint(change.position.x, change.position.y)) {
                                currentStroke = stroke
                            }
                        },
                        onDragEnd = {
                            currentStroke?.let { strokes.add(it) }
                            currentStroke = null
                            val snapshot = strokes.toList()
                            viewModel.triggerSpeculativeRecognition(snapshot)

                            debounceJob = coroutineScope.launch {
                                delay(680.milliseconds)
                                if (snapshot.isNotEmpty()) {
                                    fadingStrokes = snapshot
                                    strokes.clear()
                                    viewModel.processFinishedStrokes(snapshot)
                                }
                            }
                        },
                        onDragCancel = {
                            currentStroke?.let { strokes.add(it) }
                            currentStroke = null
                        }
                    )
                }
        ) {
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
                        debounceJob?.cancel()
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
        drawPath(
            stroke.corePath, stroke.color,
            style = stroke.tipStyle
        )
    } else {
        for (segment in stroke.segments) {
            drawPath(segment.path, stroke.color, style = segment.style)
        }
    }
}

@Composable
private fun NonOverlappingAnswersLayer(
    entries: List<EntryItem>,
    activeQuestion: String,
    activeStreamingAnswer: String,
    activeDesiredY: Float,
    textStyle: TextStyle
) {
    val hasActiveStreaming = activeQuestion.isNotEmpty() || activeStreamingAnswer.isNotEmpty()
    val desiredYs = remember(entries, hasActiveStreaming, activeDesiredY) {
        buildList {
            for (item in entries) {
                add(item.desiredY)
            }
            if (hasActiveStreaming) {
                add(activeDesiredY)
            }
        }
    }

    Layout(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 42.dp, end = 28.dp),
        content = {
            for ((_, question, answer, _) in entries) {
                AnswerEntryBlock(
                    question = question,
                    answer = answer,
                    textStyle = textStyle
                )
            }
            if (hasActiveStreaming) {
                AnswerEntryBlock(
                    question = activeQuestion,
                    answer = activeStreamingAnswer,
                    textStyle = textStyle
                )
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
            placement.place(desiredYs[i].toInt(), placeables[i].height)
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
    question: String,
    answer: String,
    textStyle: TextStyle
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (question.isNotEmpty()) {
            Text(
                text = "Q: $question",
                fontSize = 13.sp,
                fontFamily = FontFamily.Serif,
                fontStyle = FontStyle.Italic,
                color = Color(0xFF795548).copy(alpha = 0.8f)
            )
            Spacer(modifier = Modifier.height(3.dp))
        }
        if (answer.isNotEmpty()) {
            Text(
                text = answer,
                style = textStyle
            )
        }
    }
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
                            "Switches both notebook interface language and offline ML Kit handwriting model."
                        } else {
                            "同时切换界面语言与底层离线手写识别模型（首次切换英文模型会自动静默下载）。"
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
                            "If the API key is empty or invalid, the notebook will always reply: '我胸中笔墨已尽'."
                        } else {
                            "保存时将自动检测密钥可用性。若未填写或密钥不可用，将一律回答：“我胸中笔墨已尽”。"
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
                                            "Invalid Key -> Replies '我胸中笔墨已尽'"
                                        } else {
                                            "密钥不可用（将回答“我胸中笔墨已尽”）"
                                        },
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFFC62828)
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
                                            "Not Set -> Replies '我胸中笔墨已尽'"
                                        } else {
                                            "未配置密钥（将回答“我胸中笔墨已尽”）"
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
