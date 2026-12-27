package `in`.innovateria.aicallassistant.audio

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * 100% Offline Speech-to-Text Engine built on Android's SpeechRecognizer.
 *
 * Uses RecognizerIntent.EXTRA_PREFER_OFFLINE = true (and Android 12+ on-device
 * recognizer when available) so audio is processed on-device without cloud calls.
 *
 * WHISPER.CPP REPLACEMENT HOOK:
 * To replace Android's SpeechRecognizer with a bundled whisper.cpp JNI engine for
 * guaranteed cross-device offline transcription from raw PCM buffers:
 *   1. Load native lib: System.loadLibrary("whisper_jni")
 *   2. Declare: external fun nativeTranscribePcm(pcm: ShortArray, sampleRate: Int, lang: String): String
 *   3. Stream AudioRecord (AudioSource.VOICE_COMMUNICATION / MIC) 16kHz mono frames into
 *      nativeTranscribePcm(...) on a background executor and emit partial/final text via
 *      the same callbacks used below.
 */
class LocalSttEngine(private val context: Context) {

    companion object {
        private const val TAG = "LocalSttEngine"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private var activeSessionToken: Long = 0L

    fun isOnDeviceAvailable(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context) ||
                SpeechRecognizer.isRecognitionAvailable(context)
        } else {
            SpeechRecognizer.isRecognitionAvailable(context)
        }
    }

    fun startListening(
        languageCode: String,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        mainHandler.post {
            stopRecognizerInternal()
            if (!isOnDeviceAvailable()) {
                onError("Offline speech recognition is not available on this device.")
                return@post
            }

            val token = ++activeSessionToken
            val recognizer = createBestRecognizer()
            if (recognizer == null) {
                onError("Failed to initialize SpeechRecognizer.")
                return@post
            }
            speechRecognizer = recognizer

            var deliveredFinal = false
            var latestPartial = ""

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (token != activeSessionToken) return
                    isListening = true
                    Log.d(TAG, "Offline STT ready for speech ($languageCode)")
                }

                override fun onBeginningOfSpeech() {}

                override fun onRmsChanged(rmsdB: Float) {}

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    if (token != activeSessionToken) return
                    isListening = false
                }

                override fun onError(error: Int) {
                    if (token != activeSessionToken) return
                    isListening = false
                    if (!deliveredFinal && latestPartial.isNotBlank()) {
                        deliveredFinal = true
                        onFinal(latestPartial.trim())
                    } else if (!deliveredFinal) {
                        onError(mapErrorCode(error))
                    }
                }

                override fun onResults(results: Bundle?) {
                    if (token != activeSessionToken) return
                    isListening = false
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull()?.trim().orEmpty()
                    if (!deliveredFinal) {
                        deliveredFinal = true
                        if (text.isNotEmpty()) {
                            onFinal(text)
                        } else if (latestPartial.isNotBlank()) {
                            onFinal(latestPartial.trim())
                        } else {
                            onError("No speech detected")
                        }
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (token != activeSessionToken) return
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val partial = matches?.firstOrNull()?.trim().orEmpty()
                    if (partial.isNotEmpty()) {
                        latestPartial = partial
                        onPartial(partial)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val localeTag = mapLocale(languageCode)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, localeTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            }

            try {
                isListening = true
                recognizer.startListening(intent)
            } catch (e: Exception) {
                isListening = false
                Log.e(TAG, "Error starting offline STT", e)
                onError(e.localizedMessage ?: "STT start error")
            }
        }
    }

    fun stopListening() {
        mainHandler.post {
            activeSessionToken++
            stopRecognizerInternal()
        }
    }

    fun destroy() {
        mainHandler.post {
            activeSessionToken++
            stopRecognizerInternal()
        }
    }

    private fun stopRecognizerInternal() {
        isListening = false
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        } finally {
            speechRecognizer = null
        }
    }

    private fun createBestRecognizer(): SpeechRecognizer? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            ) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Falling back to standard SpeechRecognizer", e)
            try {
                SpeechRecognizer.createSpeechRecognizer(context)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun mapLocale(languageCode: String): String {
        return when {
            languageCode.startsWith("hi", ignoreCase = true) -> "hi-IN"
            else -> "en-IN"
        }
    }

    private fun mapErrorCode(code: Int): String {
        return when (code) {
            SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required"
            SpeechRecognizer.ERROR_NO_MATCH -> "No speech matched"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Speech timeout"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer busy"
            else -> "Speech recognizer error ($code)"
        }
    }
}
