package com.notebook.parchmentai.ui

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Create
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke as CanvasStroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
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
import com.notebook.parchmentai.viewmodel.AppState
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NotebookCanvasMainContent(
    viewModel: ParchmentViewModel,
    onOpenSettings: () -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val appState by viewModel.appState.collectAsState()
    val entries by viewModel.entries.collectAsState()
    val questionText by viewModel.currentQuestionText.collectAsState()
    val streamingAnswer by viewModel.currentStreamingAnswer.collectAsState()
    val streamingPos by viewModel.activeAnswerPosition.collectAsState()
    val calligraphyStyle by viewModel.calligraphyStyle.collectAsState()
    val appLanguage by viewModel.appLanguage.collectAsState()

    val isEn = (appLanguage == AppLanguage.EN)

    val strokes = remember { mutableListOf<Stroke>() }
    var currentStroke by remember { mutableStateOf<Stroke?>(null) }
    var drawTick by remember { mutableIntStateOf(0) }
    var debounceJob by remember { mutableStateOf<Job?>(null) }

    val dissolveAnim = remember { Animatable(0f) }

    // minSdk 已为 33 (Android 13)，直接构建 RuntimeShader 无需冗余版本判断
    val runtimeShader = remember { RuntimeShader(INK_DISSOLVE_SHADER) }

    val answerTextStyle = remember(calligraphyStyle) {
        buildCalligraphyTextStyle(calligraphyStyle)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Create, contentDescription = null, tint = Color(0xFF4A3520))
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    text = if (isEn) "Enchanted Parchment" else "魔法羊皮纸手札",
                                    fontFamily = FontFamily.Cursive,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 20.sp,
                                    color = Color(0xFF3E2723)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "v0.0.3",
                                    fontFamily = FontFamily.Serif,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF8D6E63)
                                )
                            }
                            Text(
                                text = if (isEn) {
                                    "Mode: English · ${calligraphyStyle.labelEn}"
                                } else {
                                    "模式：中文 · ${calligraphyStyle.labelZh}"
                                },
                                fontSize = 11.sp,
                                color = Color(0xFF6D4C41)
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = {
                        debounceJob?.cancel()
                        strokes.clear()
                        drawTick++
                        viewModel.clearPage()
                    }) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = if (isEn) "Clear Page" else "翻新页",
                            tint = Color(0xFF4E342E)
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = if (isEn) "Settings" else "设置",
                            tint = Color(0xFF4E342E)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFFE3CFA8)
                )
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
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
            HistoricalEntriesLayer(
                entries = entries,
                textStyle = answerTextStyle
            )

            StreamingAnswerLayer(
                question = questionText,
                streamingAnswer = streamingAnswer,
                position = streamingPos,
                textStyle = answerTextStyle
            )

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (dissolveAnim.value > 0f) {
                            runtimeShader.setFloatUniform("progress", dissolveAnim.value)
                            runtimeShader.setFloatUniform("resolution", size.width, size.height)
                            renderEffect = RenderEffect.createRuntimeShaderEffect(
                                runtimeShader,
                                "compositedContent"
                            ).asComposeRenderEffect()
                        }
                    }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { offset ->
                                debounceJob?.cancel()
                                viewModel.onUserStartWriting()
                                val stroke = Stroke().apply {
                                    addPoint(offset.x, offset.y)
                                }
                                currentStroke = stroke
                                strokes.add(stroke)
                                drawTick++
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val added = currentStroke?.addPoint(change.position.x, change.position.y) ?: false
                                if (added) {
                                    drawTick++
                                }
                            },
                            onDragEnd = {
                                currentStroke = null
                                val snapshot = strokes.toList()
                                viewModel.triggerSpeculativeRecognition(snapshot)

                                debounceJob = coroutineScope.launch {
                                    delay(680.milliseconds)
                                    val captured = strokes.toList()
                                    if (captured.isNotEmpty()) {
                                        viewModel.processFinishedStrokes(captured)
                                        launch {
                                            dissolveAnim.animateTo(
                                                targetValue = 1f,
                                                animationSpec = tween(durationMillis = 550, easing = FastOutSlowInEasing)
                                            )
                                            strokes.clear()
                                            dissolveAnim.snapTo(0f)
                                            drawTick++
                                        }
                                    }
                                }
                            }
                        )
                    }
            ) {
                val tick = drawTick
                if (tick >= 0) {
                    for (s in strokes) {
                        drawPath(
                            path = s.corePath,
                            color = s.color.copy(alpha = 0.18f),
                            style = CanvasStroke(
                                width = s.baseWidth * 1.45f,
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                        )
                        if (s.segments.isEmpty()) {
                            drawPath(
                                path = s.corePath,
                                color = s.color,
                                style = CanvasStroke(
                                    width = s.baseWidth * 0.7f,
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round
                                )
                            )
                        } else {
                            for ((segPath, segWidth) in s.segments) {
                                drawPath(
                                    path = segPath,
                                    color = s.color,
                                    style = CanvasStroke(
                                        width = segWidth,
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round
                                    )
                                )
                            }
                        }
                    }
                }
            }

            // 右下角测试版版本号水印
            Text(
                text = "Test Build v0.0.3",
                fontSize = 10.sp,
                fontFamily = FontFamily.Serif,
                color = Color(0xFF8D6E63).copy(alpha = 0.6f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 14.dp, bottom = 10.dp)
            )

            // 底部状态提示条
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp)
            ) {
                when (appState) {
                    is AppState.ModelLoading -> Text(
                        if (isEn) "✦ Preparing offline handwriting model... ✦" else "✦ 正在准备离线手写墨水引擎... ✦",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Serif,
                        color = Color(0xFF6D4C41)
                    )
                    is AppState.Recognizing -> Text(
                        if (isEn) "✦ Ink absorbing into parchment... ✦" else "✦ 墨迹渗入羊皮纸中... ✦",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Serif,
                        color = Color(0xFF5D4037)
                    )
                    is AppState.DeepSeekQuerying -> Text(
                        if (isEn) "✦ Calligraphy surfacing on parchment... ✦" else "✦ 羊皮纸正在浮现花体字迹... ✦",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Serif,
                        color = Color(0xFF4E342E)
                    )
                    else -> {}
                }
            }
        }
    }
}

/**
 * 独立羊皮纸风格设置页面 (v0.0.3)
 */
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
                        text = if (isEn) "Notebook Settings (v0.0.3)" else "手札设置 (v0.0.3)",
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
            // 卡片 1：中英文切换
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
                            "同时切换手札界面语言与底层离线手写识别模型（首次切换英文模型会自动静默下载）。"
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

            // 卡片 2：花体字迹风格选项
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFF6EBD4)),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = if (isEn) "2. Calligraphy & Ink Typography" else "2. 花体字迹风格选项",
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

            // 卡片 3：DeepSeek API 密钥配置与可用性检测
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
                            "保存时将自动检测密钥可用性。若未填写或密钥不可用，手札将一律回答：“我胸中笔墨已尽”。"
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
                                        text = if (isEn) "Key Valid (Ink Ready)" else "密钥可用（笔墨充沛）",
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

@Composable
private fun HistoricalEntriesLayer(
    entries: List<EntryItem>,
    textStyle: TextStyle
) {
    val density = LocalDensity.current
    for ((_, question, answer, position) in entries) {
        val yDp = with(density) { position.y.toDp() }
        Column(
            modifier = Modifier
                .offset(x = 42.dp, y = yDp)
                .padding(end = 28.dp)
        ) {
            Text(
                text = "❦ 「 $question 」",
                fontSize = 13.sp,
                fontFamily = FontFamily.Cursive,
                fontStyle = FontStyle.Italic,
                color = Color(0xFF795548).copy(alpha = 0.85f)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = answer,
                style = textStyle
            )
        }
    }
}

@Composable
private fun StreamingAnswerLayer(
    question: String,
    streamingAnswer: String,
    position: Offset,
    textStyle: TextStyle
) {
    val density = LocalDensity.current
    val yDp = with(density) { position.y.toDp() }

    AnimatedVisibility(
        visible = question.isNotEmpty() || streamingAnswer.isNotEmpty(),
        enter = fadeIn(animationSpec = tween(350))
    ) {
        Column(
            modifier = Modifier
                .offset(x = 42.dp, y = yDp)
                .padding(end = 28.dp)
        ) {
            if (question.isNotEmpty()) {
                Text(
                    text = "❦ 「 $question 」",
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Cursive,
                    fontStyle = FontStyle.Italic,
                    color = Color(0xFF795548).copy(alpha = 0.85f)
                )
                Spacer(modifier = Modifier.height(4.dp))
            }
            if (streamingAnswer.isNotEmpty()) {
                Text(
                    text = streamingAnswer,
                    style = textStyle
                )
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
