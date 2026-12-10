package com.notebook.parchmentai.viewmodel

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.notebook.parchmentai.ml.DigitalInkHelper
import com.notebook.parchmentai.model.Stroke
import com.notebook.parchmentai.network.DeepSeekApiClient
import com.notebook.parchmentai.network.DeepSeekException
import com.notebook.parchmentai.network.ReplyFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class EntryItem(
    val id: Long,
    val question: String,
    val desiredY: Float,
    val language: AppLanguage,
    val answer: String = "",
    val replying: Boolean = false,
    val failure: ReplyFailure? = null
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
    MISSING, VERIFYING, VALID, INVALID, UNAVAILABLE
}

enum class InkModelStatus {
    CHECKING, DOWNLOADING, READY, FAILED
}

class ParchmentViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("parchment_prefs", Context.MODE_PRIVATE)
    private val inkHelper = DigitalInkHelper()
    private val deepSeekClient = DeepSeekApiClient()
    private val logTimings = application.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    private val _modelStatus = MutableStateFlow(InkModelStatus.CHECKING)
    val modelStatus: StateFlow<InkModelStatus> = _modelStatus.asStateFlow()

    private val _entries = MutableStateFlow<List<EntryItem>>(emptyList())
    val entries: StateFlow<List<EntryItem>> = _entries.asStateFlow()
    private var nextEntryId = 0L
    private val replyJobs = mutableMapOf<Long, Job>()

    private val _calligraphyStyle = MutableStateFlow(
        CalligraphyStyle.entries.getOrElse(prefs.getInt("calligraphy_style", 0)) {
            CalligraphyStyle.CURSIVE_FLOURISH
        }
    )
    val calligraphyStyle: StateFlow<CalligraphyStyle> = _calligraphyStyle.asStateFlow()

    private val _appLanguage = MutableStateFlow(
        AppLanguage.entries.find { it.code == prefs.getString("app_language", AppLanguage.ZH.code) }
            ?: AppLanguage.ZH
    )
    val appLanguage: StateFlow<AppLanguage> = _appLanguage.asStateFlow()

    private val _apiKeyInput = MutableStateFlow(prefs.getString("deepseek_api_key", "").orEmpty())
    val apiKeyInput: StateFlow<String> = _apiKeyInput.asStateFlow()

    private val _apiKeyStatus = MutableStateFlow(ApiKeyStatus.MISSING)
    val apiKeyStatus: StateFlow<ApiKeyStatus> = _apiKeyStatus.asStateFlow()

    private var modelJob: Job? = null
    private var verifyJob: Job? = null
    private var keyRevision = 0L
    private var hasWarmedUpNetwork = false

    init {
        loadLanguageModel()
        verifyAndSaveApiKey(_apiKeyInput.value)
    }

    fun loadLanguageModel() {
        modelJob?.cancel()
        val language = _appLanguage.value
        _modelStatus.value = InkModelStatus.CHECKING
        modelJob = viewModelScope.launch {
            _modelStatus.value = try {
                val ready = withTimeoutOrNull(60_000L) {
                    inkHelper.loadModel(language.mlKitTag) {
                        _modelStatus.value = InkModelStatus.DOWNLOADING
                    }
                    true
                }
                if (ready == true) InkModelStatus.READY else InkModelStatus.FAILED
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                InkModelStatus.FAILED
            }
        }
    }

    fun setAppLanguage(lang: AppLanguage) {
        if (_appLanguage.value == lang) return
        _appLanguage.value = lang
        prefs.edit().putString("app_language", lang.code).apply()
        loadLanguageModel()
    }

    fun setCalligraphyStyle(style: CalligraphyStyle) {
        _calligraphyStyle.value = style
        prefs.edit().putInt("calligraphy_style", style.ordinal).apply()
    }

    fun verifyAndSaveApiKey(rawKey: String) {
        val key = rawKey.trim()
        if (key != _apiKeyInput.value) {
            keyRevision++
            _apiKeyInput.value = key
            prefs.edit().putString("deepseek_api_key", key).apply()
        }

        verifyJob?.cancel()
        if (key.isBlank()) {
            _apiKeyStatus.value = ApiKeyStatus.MISSING
            return
        }
        _apiKeyStatus.value = ApiKeyStatus.VERIFYING
        verifyJob = viewModelScope.launch {
            _apiKeyStatus.value = when (deepSeekClient.verifyApiKey(key)) {
                null -> ApiKeyStatus.VALID
                ReplyFailure.AUTHENTICATION -> ApiKeyStatus.INVALID
                else -> ApiKeyStatus.UNAVAILABLE
            }
        }
    }

    fun onUserStartWriting() {
        if (!hasWarmedUpNetwork && _apiKeyStatus.value == ApiKeyStatus.VALID) {
            hasWarmedUpNetwork = true
            viewModelScope.launch { deepSeekClient.warmUpConnection() }
        }
    }

    suspend fun recognizeQuestion(strokes: List<Stroke>, language: AppLanguage): String? {
        if (_modelStatus.value != InkModelStatus.READY || _appLanguage.value != language) return null
        return try {
            withTimeoutOrNull(5_000L) {
                inkHelper.recognizeStrokes(language.mlKitTag, strokes)?.trim()?.takeIf { it.isNotEmpty() }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    fun submitQuestion(
        question: String,
        strokes: List<Stroke>,
        penUpAt: Long?,
        waitMillis: Long,
        recognizedAt: Long
    ) {
        val top = strokes.minOf { it.topY }
        val entry = EntryItem(
            id = nextEntryId++,
            question = question,
            desiredY = if (top.isFinite()) top.coerceAtLeast(48f) else 180f,
            language = _appLanguage.value
        )
        _entries.value = _entries.value + entry
        if (logTimings && penUpAt != null) {
            val elapsed = SystemClock.uptimeMillis() - penUpAt
            Log.d(
                "ParchmentLatency",
                "entry=${entry.id} language=${entry.language.code} pause_ms=$waitMillis " +
                    "pen_up_to_recognition_ms=${recognizedAt - penUpAt} pen_up_to_submit_ms=$elapsed"
            )
        }
        requestReply(entry, penUpAt)
    }

    fun retryReply(id: Long) {
        val entry = _entries.value.find { it.id == id } ?: return
        if (entry.failure != null) requestReply(entry, penUpAt = null)
    }

    private fun requestReply(entry: EntryItem, penUpAt: Long?) {
        val key = _apiKeyInput.value
        val keyStatus = _apiKeyStatus.value
        val failure = when {
            key.isBlank() -> ReplyFailure.MISSING_KEY
            keyStatus == ApiKeyStatus.INVALID -> ReplyFailure.AUTHENTICATION
            else -> null
        }
        if (failure != null) {
            updateEntry(entry.id) { it.copy(failure = failure) }
            return
        }

        val revision = keyRevision
        updateEntry(entry.id) { it.copy(replying = true, answer = "", failure = null) }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val requestStarted = SystemClock.uptimeMillis()
            val answer = StringBuilder()
            try {
                deepSeekClient.streamChat(key, entry.question, entry.language == AppLanguage.EN).collect { text ->
                    if (answer.isEmpty()) {
                        updateKeyStatus(revision, ApiKeyStatus.VALID)
                        if (logTimings && penUpAt != null) {
                            val now = SystemClock.uptimeMillis()
                            Log.d(
                                "ParchmentLatency",
                                "entry=${entry.id} request_to_first_text_ms=${now - requestStarted} " +
                                    "pen_up_to_first_text_ms=${now - penUpAt}"
                            )
                        }
                    }
                    answer.append(text)
                    updateEntry(entry.id) { it.copy(answer = answer.toString()) }
                }
                updateEntry(entry.id) {
                    it.copy(replying = false, failure = if (answer.isBlank()) ReplyFailure.INCOMPLETE else null)
                }
            } catch (error: DeepSeekException) {
                if (error.failure == ReplyFailure.AUTHENTICATION) {
                    updateKeyStatus(revision, ApiKeyStatus.INVALID)
                }
                updateEntry(entry.id) { it.copy(replying = false, failure = error.failure) }
            } finally {
                replyJobs.remove(entry.id)
            }
        }
        replyJobs[entry.id] = job
        job.start()
    }

    private fun updateKeyStatus(revision: Long, status: ApiKeyStatus) {
        if (revision != keyRevision) return
        verifyJob?.cancel()
        _apiKeyStatus.value = status
    }

    private inline fun updateEntry(id: Long, transform: (EntryItem) -> EntryItem) {
        _entries.value = _entries.value.map { if (it.id == id) transform(it) else it }
    }

    fun clearPage() {
        val pending = replyJobs.values.toList()
        replyJobs.clear()
        _entries.value = emptyList()
        pending.forEach { it.cancel() }
    }

    override fun onCleared() {
        super.onCleared()
        inkHelper.close()
    }
}
