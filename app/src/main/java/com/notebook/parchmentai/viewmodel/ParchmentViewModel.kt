package com.notebook.parchmentai.viewmodel

import android.app.Application
import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.notebook.parchmentai.ml.DigitalInkHelper
import com.notebook.parchmentai.model.Stroke
import com.notebook.parchmentai.network.DeepSeekApiClient
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

const val OUT_OF_INK_MESSAGE = "我胸中笔墨已尽"

data class EntryItem(
    val id: Long = System.currentTimeMillis(),
    val question: String,
    val answer: String,
    val desiredY: Float
)

enum class AppLanguage(
    val code: String,
    val mlKitTag: String,
    val displayNameZh: String,
    val displayNameEn: String
) {
    ZH("zh", "zh-Hans", "中文 (手写识别 + 界面)", "Chinese (zh-Hans)"),
    EN("en", "en-US", "英文 (English 识别 + 界面)", "English (en-US)")
}

enum class CalligraphyStyle(
    val labelZh: String,
    val labelEn: String
) {
    CURSIVE_FLOURISH("飘逸花体 / 连笔行书", "Cursive Flourish"),
    VINTAGE_ITALIC("微倾斜体 / 钢笔手写", "Slanted Italic"),
    CLASSIC_QUILL("利落衬线 / 清晰笔记", "Clean Serif")
}

enum class ApiKeyStatus {
    MISSING,
    VERIFYING,
    VALID,
    INVALID
}

sealed class AppState {
    object Ready : AppState()
    object ModelLoading : AppState()
    object Recognizing : AppState()
    object DeepSeekQuerying : AppState()
}

class ParchmentViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("parchment_prefs", Context.MODE_PRIVATE)
    private val inkHelper = DigitalInkHelper()
    val deepSeekClient = DeepSeekApiClient()

    private val _appState = MutableStateFlow<AppState>(AppState.ModelLoading)
    val appState: StateFlow<AppState> = _appState.asStateFlow()

    private val _entries = MutableStateFlow<List<EntryItem>>(emptyList())
    val entries: StateFlow<List<EntryItem>> = _entries.asStateFlow()

    private val _currentQuestionText = MutableStateFlow("")
    val currentQuestionText: StateFlow<String> = _currentQuestionText.asStateFlow()

    private val _currentStreamingAnswer = MutableStateFlow("")
    val currentStreamingAnswer: StateFlow<String> = _currentStreamingAnswer.asStateFlow()

    private val _activeAnswerPosition = MutableStateFlow(Offset(56f, 180f))
    val activeAnswerPosition: StateFlow<Offset> = _activeAnswerPosition.asStateFlow()

    private val _calligraphyStyle = MutableStateFlow(CalligraphyStyle.CURSIVE_FLOURISH)
    val calligraphyStyle: StateFlow<CalligraphyStyle> = _calligraphyStyle.asStateFlow()

    private val _appLanguage = MutableStateFlow(AppLanguage.ZH)
    val appLanguage: StateFlow<AppLanguage> = _appLanguage.asStateFlow()

    private val _apiKeyInput = MutableStateFlow("")
    val apiKeyInput: StateFlow<String> = _apiKeyInput.asStateFlow()

    private val _apiKeyStatus = MutableStateFlow(ApiKeyStatus.MISSING)
    val apiKeyStatus: StateFlow<ApiKeyStatus> = _apiKeyStatus.asStateFlow()

    @Volatile
    private var preRecognizedCount = -1
    @Volatile
    private var preRecognizedText: String? = null
    private var preRecognizeJob: Job? = null
    private var hasWarmedUpNetwork = false

    init {
        val savedKey = prefs.getString("deepseek_api_key", "") ?: ""
        val savedLangCode = prefs.getString("app_language", AppLanguage.ZH.code) ?: AppLanguage.ZH.code
        val savedStyleOrdinal = prefs.getInt("calligraphy_style", 0)

        _apiKeyInput.value = savedKey
        deepSeekClient.updateApiKey(savedKey)

        val initialLang = AppLanguage.entries.find { it.code == savedLangCode } ?: AppLanguage.ZH
        _appLanguage.value = initialLang

        val styles = CalligraphyStyle.entries
        _calligraphyStyle.value = styles.getOrElse(savedStyleOrdinal) { CalligraphyStyle.CURSIVE_FLOURISH }

        loadLanguageModel(initialLang)

        if (savedKey.isBlank()) {
            _apiKeyStatus.value = ApiKeyStatus.MISSING
        } else {
            verifyAndSaveApiKey(savedKey)
        }
    }

    private fun loadLanguageModel(lang: AppLanguage) {
        _appState.value = AppState.ModelLoading
        inkHelper.switchLanguageModel(lang.mlKitTag) { _ ->
            _appState.value = AppState.Ready
        }
    }

    fun setAppLanguage(lang: AppLanguage) {
        if (_appLanguage.value == lang) return
        _appLanguage.value = lang
        prefs.edit().putString("app_language", lang.code).apply()
        preRecognizedCount = -1
        preRecognizedText = null
        loadLanguageModel(lang)
    }

    fun setCalligraphyStyle(style: CalligraphyStyle) {
        _calligraphyStyle.value = style
        prefs.edit().putInt("calligraphy_style", style.ordinal).apply()
    }

    fun verifyAndSaveApiKey(rawKey: String) {
        val cleanKey = rawKey.trim()
        _apiKeyInput.value = cleanKey
        deepSeekClient.updateApiKey(cleanKey)
        prefs.edit().putString("deepseek_api_key", cleanKey).apply()

        if (cleanKey.isBlank()) {
            _apiKeyStatus.value = ApiKeyStatus.MISSING
            return
        }

        _apiKeyStatus.value = ApiKeyStatus.VERIFYING
        viewModelScope.launch {
            val isValid = deepSeekClient.verifyApiKey(cleanKey)
            _apiKeyStatus.value = if (isValid) ApiKeyStatus.VALID else ApiKeyStatus.INVALID
        }
    }

    fun onUserStartWriting() {
        if (!hasWarmedUpNetwork && _apiKeyStatus.value == ApiKeyStatus.VALID) {
            hasWarmedUpNetwork = true
            viewModelScope.launch {
                deepSeekClient.warmUpConnection()
            }
        }
    }

    fun triggerSpeculativeRecognition(strokesSnapshot: List<Stroke>) {
        if (strokesSnapshot.isEmpty()) return
        val count = strokesSnapshot.size
        preRecognizeJob?.cancel()
        preRecognizeJob = viewModelScope.launch {
            val result = inkHelper.recognizeStrokes(strokesSnapshot)
            if (!result.isNullOrBlank()) {
                preRecognizedCount = count
                preRecognizedText = result
            }
        }
    }

    fun processFinishedStrokes(strokes: List<Stroke>) {
        if (strokes.isEmpty()) return

        val top = strokes.minOf { it.topY }
        val desiredTopY = if (top.isFinite()) top.coerceAtLeast(48f) else 180f
        _activeAnswerPosition.value = Offset(56f, desiredTopY)

        viewModelScope.launch {
            _appState.value = AppState.Recognizing

            preRecognizeJob?.join()
            val recognizedText = if (preRecognizedCount == strokes.size && !preRecognizedText.isNullOrBlank()) {
                preRecognizedText
            } else {
                inkHelper.recognizeStrokes(strokes)
            }

            preRecognizedCount = -1
            preRecognizedText = null

            val finalQuestion = recognizedText?.trim().orEmpty()
            if (finalQuestion.isEmpty()) {
                _appState.value = AppState.Ready
                return@launch
            }

            _currentQuestionText.value = finalQuestion

            val currentKey = deepSeekClient.getApiKey()
            if (currentKey.isBlank() || _apiKeyStatus.value == ApiKeyStatus.MISSING || _apiKeyStatus.value == ApiKeyStatus.INVALID) {
                commitEntry(finalQuestion, OUT_OF_INK_MESSAGE, desiredTopY)
                return@launch
            }

            if (_apiKeyStatus.value == ApiKeyStatus.VERIFYING) {
                val validNow = deepSeekClient.verifyApiKey(currentKey)
                _apiKeyStatus.value = if (validNow) ApiKeyStatus.VALID else ApiKeyStatus.INVALID
                if (!validNow) {
                    commitEntry(finalQuestion, OUT_OF_INK_MESSAGE, desiredTopY)
                    return@launch
                }
            }

            _appState.value = AppState.DeepSeekQuerying
            _currentStreamingAnswer.value = ""

            val sb = StringBuilder()
            var hasFailed = false

            deepSeekClient.streamChat(
                prompt = finalQuestion,
                isEnglishMode = (_appLanguage.value == AppLanguage.EN)
            ).catch {
                hasFailed = true
                _apiKeyStatus.value = ApiKeyStatus.INVALID
            }.collect { token ->
                sb.append(token)
                _currentStreamingAnswer.value = sb.toString()
            }

            val finalAnswer = if (hasFailed || sb.isBlank()) {
                OUT_OF_INK_MESSAGE
            } else {
                sb.toString()
            }

            commitEntry(finalQuestion, finalAnswer, desiredTopY)
        }
    }

    private fun commitEntry(question: String, answer: String, desiredY: Float) {
        _entries.value = _entries.value + EntryItem(
            question = question,
            answer = answer,
            desiredY = desiredY
        )
        _currentStreamingAnswer.value = ""
        _currentQuestionText.value = ""
        _appState.value = AppState.Ready
    }

    fun clearPage() {
        preRecognizeJob?.cancel()
        preRecognizedCount = -1
        preRecognizedText = null
        _entries.value = emptyList()
        _currentStreamingAnswer.value = ""
        _currentQuestionText.value = ""
        _appState.value = AppState.Ready
    }

    override fun onCleared() {
        super.onCleared()
        inkHelper.close()
    }
}
