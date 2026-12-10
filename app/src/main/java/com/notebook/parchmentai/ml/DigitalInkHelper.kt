package com.notebook.parchmentai.ml

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizer
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.recognition.Ink
import com.notebook.parchmentai.model.Stroke
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.WeakHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Google ML Kit 离线手写数字墨水识别封装
 * 支持中 (zh-Hans) / 英 (en-US) 离线手写模型动态切换与实例缓存
 */
class DigitalInkHelper {

    private val recognizers = mutableMapOf<String, DigitalInkRecognizer>()
    // Snapshots contain only pen-up strokes. Reuse their ML Kit points on later pen lifts.
    private val encodedStrokes = WeakHashMap<Stroke, Ink.Stroke>()

    suspend fun loadModel(languageTag: String, onDownloading: () -> Unit) {
        if (languageTag in recognizers) return

        val identifier = requireNotNull(DigitalInkRecognitionModelIdentifier.fromLanguageTag(languageTag))
        val model = DigitalInkRecognitionModel.builder(identifier).build()
        val manager = RemoteModelManager.getInstance()
        if (!manager.isModelDownloaded(model).awaitResult()) {
            onDownloading()
            manager.download(model, DownloadConditions.Builder().build()).awaitResult()
        }
        recognizers[languageTag] = DigitalInkRecognition.getClient(
            DigitalInkRecognizerOptions.builder(model).build()
        )
    }

    suspend fun recognizeStrokes(languageTag: String, strokes: List<Stroke>): String? {
        val recognizer = recognizers[languageTag] ?: return null
        val ink = withContext(Dispatchers.Default) {
            val builder = Ink.builder()
            for (stroke in strokes) builder.addStroke(encodeFinishedStroke(stroke))
            builder.build()
        }
        return recognizer.recognize(ink).awaitResult().candidates.firstOrNull()?.text
    }

    private fun encodeFinishedStroke(stroke: Stroke): Ink.Stroke = synchronized(encodedStrokes) {
        encodedStrokes.getOrPut(stroke) {
            val builder = Ink.Stroke.builder()
            for ((x, y, timestamp) in stroke.points) {
                builder.addPoint(Ink.Point.create(x, y, timestamp))
            }
            builder.build()
        }
    }

    fun close() {
        for (r in recognizers.values) {
            r.close()
        }
        recognizers.clear()
    }
}

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        when {
            task.isSuccessful -> continuation.resume(task.result)
            else -> continuation.resumeWithException(task.exception ?: IllegalStateException("ML Kit task failed"))
        }
    }
}
