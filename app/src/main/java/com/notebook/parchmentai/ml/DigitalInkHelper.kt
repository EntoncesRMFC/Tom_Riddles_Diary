package com.notebook.parchmentai.ml

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.DigitalInkRecognizer
import com.google.mlkit.vision.digitalink.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.Ink
import com.notebook.parchmentai.model.Stroke
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Google ML Kit 离线手写数字墨水识别封装
 * 支持中 (zh-Hans) / 英 (en-US) 离线手写模型动态切换与实例缓存
 */
class DigitalInkHelper {

    private val recognizerCache = ConcurrentHashMap<String, DigitalInkRecognizer>()
    // Snapshots contain only pen-up strokes. Reuse their ML Kit points on later pen lifts.
    private val encodedStrokes = WeakHashMap<Stroke, Ink.Stroke>()

    @Volatile
    private var activeLanguageTag: String = "zh-Hans"

    @Volatile
    private var isModelReady = false

    fun switchLanguageModel(languageTag: String, onReady: (Boolean) -> Unit) {
        activeLanguageTag = languageTag
        if (recognizerCache.containsKey(languageTag)) {
            isModelReady = true
            onReady(true)
            return
        }

        isModelReady = false
        val modelIdentifier: DigitalInkRecognitionModelIdentifier? = try {
            DigitalInkRecognitionModelIdentifier.fromLanguageTag(languageTag)
        } catch (_: Exception) {
            null
        }

        if (modelIdentifier == null) {
            onReady(false)
            return
        }

        val model = DigitalInkRecognitionModel.builder(modelIdentifier).build()
        val remoteModelManager = RemoteModelManager.getInstance()

        remoteModelManager.isModelDownloaded(model)
            .addOnSuccessListener { downloaded ->
                if (downloaded) {
                    setupRecognizer(languageTag, model, onReady)
                } else {
                    val conditions = DownloadConditions.Builder().build()
                    remoteModelManager.download(model, conditions)
                        .addOnSuccessListener {
                            setupRecognizer(languageTag, model, onReady)
                        }
                        .addOnFailureListener {
                            onReady(false)
                        }
                }
            }
            .addOnFailureListener {
                onReady(false)
            }
    }

    private fun setupRecognizer(
        languageTag: String,
        model: DigitalInkRecognitionModel,
        onReady: (Boolean) -> Unit
    ) {
        val client = DigitalInkRecognition.getClient(
            DigitalInkRecognizerOptions.builder(model).build()
        )
        recognizerCache[languageTag] = client
        if (activeLanguageTag == languageTag) {
            isModelReady = true
        }
        val warmupInk = Ink.builder().addStroke(
            Ink.Stroke.builder().addPoint(Ink.Point.create(0f, 0f, 0L)).build()
        ).build()
        client.recognize(warmupInk).addOnCompleteListener {
            onReady(true)
        }
    }

    suspend fun recognizeStrokes(strokes: List<Stroke>): String? = withContext(Dispatchers.Default) {
        val currentRecognizer = recognizerCache[activeLanguageTag]
        if (!isModelReady || currentRecognizer == null || strokes.isEmpty()) {
            return@withContext null
        }

        val inkBuilder = Ink.builder()
        for (userStroke in strokes) {
            inkBuilder.addStroke(encodeFinishedStroke(userStroke))
        }
        val ink = inkBuilder.build()

        suspendCancellableCoroutine { cont ->
            currentRecognizer.recognize(ink)
                .addOnSuccessListener { result ->
                    if (cont.isActive) {
                        cont.resume(result.candidates.firstOrNull()?.text)
                    }
                }
                .addOnFailureListener {
                    if (cont.isActive) {
                        cont.resume(null)
                    }
                }
        }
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
        for (r in recognizerCache.values) {
            r.close()
        }
        recognizerCache.clear()
    }
}
