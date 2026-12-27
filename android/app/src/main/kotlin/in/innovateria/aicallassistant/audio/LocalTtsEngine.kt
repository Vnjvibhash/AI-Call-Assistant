package `in`.innovateria.aicallassistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 100% Offline Text-to-Speech Engine backed by Android's TextToSpeech service.
 *
 * Selects offline voice packs (where network connection is not required) when
 * installed for English (en-IN / en-US) and Hindi (hi-IN), and tracks exact
 * utterance completion via UtteranceProgressListener so the STT microphone is
 * only opened after the assistant finishes speaking.
 */
class LocalTtsEngine(private val context: Context) {

    companion object {
        private const val TAG = "LocalTtsEngine"
        private const val UTTERANCE_TIMEOUT_MS = 25000L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    @Volatile
    private var isInitialized = false
    @Volatile
    private var isInitializing = false

    private data class PendingUtterance(
        val text: String,
        val language: String,
        val onComplete: (() -> Unit)?
    )

    private var queuedUtterance: PendingUtterance? = null
    private val completionCallbacks = ConcurrentHashMap<String, () -> Unit>()
    private val timeoutRunnables = ConcurrentHashMap<String, Runnable>()

    init {
        ensureInitialized()
    }

    private fun ensureInitialized() {
        if (isInitialized || isInitializing) return
        isInitializing = true
        mainHandler.post {
            try {
                tts = TextToSpeech(context.applicationContext) { status ->
                    isInitializing = false
                    if (status == TextToSpeech.SUCCESS) {
                        configureTts()
                        isInitialized = true
                        queuedUtterance?.let { pending ->
                            queuedUtterance = null
                            speak(pending.text, pending.language, pending.onComplete)
                        }
                    } else {
                        Log.e(TAG, "TextToSpeech init failed with status=$status")
                        queuedUtterance?.onComplete?.invoke()
                        queuedUtterance = null
                    }
                }
            } catch (e: Exception) {
                isInitializing = false
                Log.e(TAG, "Exception initializing TextToSpeech", e)
            }
        }
    }

    private fun configureTts() {
        val engine = tts ?: return
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        engine.setSpeechRate(0.95f)
        engine.setPitch(1.0f)

        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}

            override fun onDone(utteranceId: String?) {
                completeUtterance(utteranceId)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                completeUtterance(utteranceId)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                completeUtterance(utteranceId)
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                completeUtterance(utteranceId)
            }
        })
    }

    fun isOfflinePackAvailable(language: String): Boolean {
        val engine = tts ?: return false
        if (!isInitialized) return false
        val targetLocale = mapLocale(language)
        return try {
            val voices = engine.voices ?: return engine.isLanguageAvailable(targetLocale) >= TextToSpeech.LANG_AVAILABLE
            voices.any { voice ->
                voice.locale.language == targetLocale.language && !voice.isNetworkConnectionRequired
            }
        } catch (_: Exception) {
            false
        }
    }

    fun speak(text: String, language: String, onComplete: (() -> Unit)? = null) {
        if (text.isBlank()) {
            mainHandler.post { onComplete?.invoke() }
            return
        }

        if (!isInitialized) {
            queuedUtterance = PendingUtterance(text, language, onComplete)
            ensureInitialized()
            return
        }

        val engine = tts
        if (engine == null) {
            mainHandler.post { onComplete?.invoke() }
            return
        }

        mainHandler.post {
            val locale = mapLocale(language)
            selectOfflineVoiceIfAvailable(engine, locale)

            val utteranceId = UUID.randomUUID().toString()
            if (onComplete != null) {
                completionCallbacks[utteranceId] = onComplete
                val timeout = Runnable { completeUtterance(utteranceId) }
                timeoutRunnables[utteranceId] = timeout
                mainHandler.postDelayed(timeout, UTTERANCE_TIMEOUT_MS)
            }

            val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (result == TextToSpeech.ERROR) {
                Log.e(TAG, "TTS speak failed for utterance $utteranceId")
                completeUtterance(utteranceId)
            }
        }
    }

    fun stop() {
        mainHandler.post {
            queuedUtterance = null
            timeoutRunnables.values.forEach { mainHandler.removeCallbacks(it) }
            timeoutRunnables.clear()
            completionCallbacks.clear()
            try {
                tts?.stop()
            } catch (_: Exception) {
            }
        }
    }

    fun shutdown() {
        mainHandler.post {
            stop()
            isInitialized = false
            isInitializing = false
            try {
                tts?.shutdown()
            } catch (_: Exception) {
            } finally {
                tts = null
            }
        }
    }

    private fun completeUtterance(utteranceId: String?) {
        if (utteranceId == null) return
        timeoutRunnables.remove(utteranceId)?.let { mainHandler.removeCallbacks(it) }
        val callback = completionCallbacks.remove(utteranceId) ?: return
        mainHandler.post { callback.invoke() }
    }

    private fun selectOfflineVoiceIfAvailable(engine: TextToSpeech, targetLocale: Locale) {
        try {
            val offlineVoice = engine.voices?.firstOrNull { voice ->
                voice.locale.language == targetLocale.language &&
                    voice.locale.country == targetLocale.country &&
                    !voice.isNetworkConnectionRequired
            } ?: engine.voices?.firstOrNull { voice ->
                voice.locale.language == targetLocale.language && !voice.isNetworkConnectionRequired
            }

            if (offlineVoice != null) {
                engine.voice = offlineVoice
            } else {
                engine.language = targetLocale
            }
        } catch (_: Exception) {
            engine.language = targetLocale
        }
    }

    private fun mapLocale(language: String): Locale {
        return when (language.lowercase(Locale.ROOT)) {
            "hi", "hindi", "hinglish" -> Locale("hi", "IN")
            else -> Locale("en", "IN")
        }
    }
}
