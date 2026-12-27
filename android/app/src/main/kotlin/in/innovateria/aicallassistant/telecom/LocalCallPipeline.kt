package `in`.innovateria.aicallassistant.telecom

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import `in`.innovateria.aicallassistant.ai.LocalAiEngine
import `in`.innovateria.aicallassistant.audio.AudioRoutingManager
import `in`.innovateria.aicallassistant.audio.LocalSttEngine
import `in`.innovateria.aicallassistant.audio.LocalTtsEngine
import `in`.innovateria.aicallassistant.services.CallMonitorService

/**
 * 100% Offline Native Call Conversation Pipeline.
 *
 * Orchestrates:
 *   Greeting (LocalTtsEngine)
 *     -> Caller Audio Capture (LocalSttEngine in Simulation Mode or LocalSipClientStub)
 *     -> On-Device Reasoning (LocalAiEngine)
 *     -> Spoken Response (LocalTtsEngine)
 *     -> Real-time EventChannel transcript broadcast (CallStateBroadcaster)
 */
class LocalCallPipeline(
    private val context: Context,
    private val audioRoutingManager: AudioRoutingManager,
    private val sttEngine: LocalSttEngine,
    private val ttsEngine: LocalTtsEngine,
    private val aiEngine: LocalAiEngine
) {

    companion object {
        private const val TAG = "LocalCallPipeline"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val history = mutableListOf<Pair<String, String>>()

    @Volatile
    private var activeCallId: String? = null
    private var activeCallerName: String = "Caller"
    private var activeLanguage: String = "en"
    private var activeOwnerName: String = "the owner"
    private var sessionGeneration: Long = 0L

    fun isRunningFor(callId: String): Boolean = activeCallId == callId

    fun startSession(
        callId: String,
        callerName: String,
        language: String,
        ownerName: String,
        greetingText: String
    ) {
        stopSession()

        val generation = ++sessionGeneration
        activeCallId = callId
        activeCallerName = callerName
        activeLanguage = language
        activeOwnerName = ownerName
        history.clear()

        audioRoutingManager.configureAudioForCall(callId)
        CallMonitorService.updateCallStatus(
            context = context,
            title = "AI Call Active: $callerName",
            statusText = "Offline AI assistant speaking greeting...",
            isInCall = true,
            isRinging = false
        )

        val spokenGreeting = greetingText.ifBlank {
            "Hello! I am $ownerName's personal offline AI assistant. How can I help you?"
        }

        history.add("ai" to spokenGreeting)
        CallStateBroadcaster.emitTranscriptSegment(
            callId = callId,
            speaker = "ai",
            text = spokenGreeting,
            language = language
        )
        CallStateBroadcaster.emitPipelineState(callId, "SPEAKING")

        ttsEngine.speak(spokenGreeting, language) {
            if (generation != sessionGeneration || activeCallId != callId) return@speak
            if (audioRoutingManager.simulationMode) {
                startListeningTurn(generation, callId)
            } else {
                // In Local SIP stub mode, wait for incoming RTP/SIP frames or manual test input.
                CallStateBroadcaster.emitPipelineState(callId, "LISTENING")
            }
        }
    }

    fun startListening() {
        val callId = activeCallId ?: return
        startListeningTurn(sessionGeneration, callId)
    }

    fun stopListening() {
        sttEngine.stopListening()
        activeCallId?.let { CallStateBroadcaster.emitPipelineState(it, "IDLE") }
    }

    fun submitCallerText(text: String) {
        val callId = activeCallId ?: return
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        sttEngine.stopListening()
        handleCallerTurn(sessionGeneration, callId, trimmed)
    }

    fun stopSession() {
        sessionGeneration++
        val previousCallId = activeCallId
        activeCallId = null
        history.clear()

        sttEngine.stopListening()
        ttsEngine.stop()
        audioRoutingManager.resetAudioMode()

        if (previousCallId != null) {
            CallStateBroadcaster.emitPipelineState(previousCallId, "ENDED")
            Log.i(TAG, "Stopped offline pipeline for callId=$previousCallId")
        }
    }

    private fun startListeningTurn(generation: Long, callId: String) {
        if (generation != sessionGeneration || activeCallId != callId) return
        if (!audioRoutingManager.simulationMode) return

        CallMonitorService.updateCallStatus(
            context = context,
            title = "AI Call Active: $activeCallerName",
            statusText = "Listening offline ($activeLanguage)...",
            isInCall = true,
            isRinging = false
        )
        CallStateBroadcaster.emitPipelineState(callId, "LISTENING")

        sttEngine.startListening(
            languageCode = activeLanguage,
            onPartial = { partial ->
                if (generation != sessionGeneration || activeCallId != callId) return@startListening
                CallStateBroadcaster.emitTranscriptPartial(callId, partial, activeLanguage)
            },
            onFinal = { finalSpeech ->
                if (generation != sessionGeneration || activeCallId != callId) return@startListening
                handleCallerTurn(generation, callId, finalSpeech)
            },
            onError = { errorMsg ->
                if (generation != sessionGeneration || activeCallId != callId) return@startListening
                Log.w(TAG, "Offline STT turn ended: $errorMsg")
                CallStateBroadcaster.emitTranscriptPartial(callId, "", activeLanguage)
                CallStateBroadcaster.emitPipelineState(callId, "IDLE")
            }
        )
    }

    private fun handleCallerTurn(generation: Long, callId: String, callerSpeech: String) {
        if (generation != sessionGeneration || activeCallId != callId) return

        history.add("caller" to callerSpeech)
        CallStateBroadcaster.emitTranscriptPartial(callId, "", activeLanguage)
        CallStateBroadcaster.emitTranscriptSegment(
            callId = callId,
            speaker = "caller",
            text = callerSpeech,
            language = activeLanguage
        )
        CallStateBroadcaster.emitPipelineState(callId, "THINKING")

        val aiResult = aiEngine.processMessage(
            text = callerSpeech,
            callerName = activeCallerName,
            languageHint = activeLanguage,
            ownerName = activeOwnerName,
            history = history.toList()
        )

        history.add("ai" to aiResult.suggestedResponse)
        CallStateBroadcaster.emitTranscriptSegment(
            callId = callId,
            speaker = "ai",
            text = aiResult.suggestedResponse,
            language = aiResult.detectedLanguage,
            intent = aiResult.intent,
            callbackRequired = aiResult.callbackRequired
        )
        CallStateBroadcaster.emitPipelineState(callId, "SPEAKING")

        CallMonitorService.updateCallStatus(
            context = context,
            title = "AI Call Active: $activeCallerName",
            statusText = "AI responding (${aiResult.intent})...",
            isInCall = true,
            isRinging = false
        )

        ttsEngine.speak(aiResult.suggestedResponse, aiResult.detectedLanguage) {
            if (generation != sessionGeneration || activeCallId != callId) return@speak
            if (aiResult.shouldHangup) {
                mainHandler.postDelayed({
                    if (generation == sessionGeneration && activeCallId == callId) {
                        AiInCallService.disconnectCall(callId)
                        CallStateBroadcaster.emitCallEnded(callId, 0L, "AI completed call")
                        stopSession()
                    }
                }, 1200L)
            } else if (audioRoutingManager.simulationMode) {
                mainHandler.postDelayed({
                    startListeningTurn(generation, callId)
                }, 450L)
            } else {
                CallStateBroadcaster.emitPipelineState(callId, "LISTENING")
            }
        }
    }
}
