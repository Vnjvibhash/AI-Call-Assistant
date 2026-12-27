package `in`.innovateria.aicallassistant.audio

import android.util.Log

/**
 * Local SIP / VoIP Audio Bridge Stub (e.g. PJSIP integration point).
 *
 * ARCHITECTURAL REALITY ON ANDROID 10+ (API 29+):
 * Standard third-party Android apps cannot directly read MediaRecorder.AudioSource.VOICE_CALL
 * or inject TTS PCM directly into the cellular baseband downlink stream without OEM system
 * signatures (android.permission.CAPTURE_AUDIO_OUTPUT).
 *
 * When Simulation Mode is OFF, production builds route forwarded or VoIP calls through a
 * local SIP/RTP endpoint (such as PJSIP via JNI). This stub implements the full session
 * lifecycle and PCM framing interface so PJSIP/WebRTC native audio tracks can be wired
 * cleanly without changing the rest of the pipeline.
 */
class LocalSipClientStub {

    companion object {
        private const val TAG = "LocalSipClientStub"
    }

    @Volatile
    var isSessionActive: Boolean = false
        private set

    @Volatile
    var activeCallId: String? = null
        private set

    @Volatile
    var framesReceived: Long = 0L
        private set

    @Volatile
    var framesSent: Long = 0L
        private set

    fun startSession(callId: String): Boolean {
        activeCallId = callId
        isSessionActive = true
        framesReceived = 0L
        framesSent = 0L
        Log.i(TAG, "Local SIP/RTP bridge session started for callId=$callId (PJSIP stub)")
        return true
    }

    fun feedIncomingPcm(pcm16kMono: ShortArray): Boolean {
        if (!isSessionActive || pcm16kMono.isEmpty()) return false
        framesReceived++
        // Hook for native PJSIP media port -> whisper.cpp / LocalSttEngine buffer.
        return true
    }

    fun sendOutgoingTtsPcm(pcm16kMono: ShortArray): Boolean {
        if (!isSessionActive || pcm16kMono.isEmpty()) return false
        framesSent++
        // Hook for LocalTtsEngine synthesized PCM -> PJSIP RTP TX port.
        return true
    }

    fun stopSession() {
        if (isSessionActive) {
            Log.i(
                TAG,
                "Stopping SIP/RTP session callId=$activeCallId (rx=$framesReceived, tx=$framesSent)"
            )
        }
        isSessionActive = false
        activeCallId = null
    }

    fun getStatus(): Map<String, Any?> {
        return mapOf(
            "sipStubActive" to isSessionActive,
            "activeCallId" to activeCallId,
            "rxFrames" to framesReceived,
            "txFrames" to framesSent
        )
    }
}
