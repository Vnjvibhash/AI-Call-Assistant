package `in`.innovateria.aicallassistant.audio

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.util.Log

/**
 * Native Audio Routing Manager.
 *
 * CRITICAL ANDROID TELECOM & AUDIO REALITY:
 * Since Android 9/10 (API 28/29+), third-party non-OEM apps CANNOT directly tap into
 * cellular in-call two-way audio streams (MediaRecorder.AudioSource.VOICE_CALL) because
 * android.permission.CAPTURE_AUDIO_OUTPUT is a 'signature|privileged' permission reserved
 * strictly for pre-installed system apps / Telecom HAL.
 *
 * How this Offline Assistant Handles Audio Routing:
 * 1. Simulation Mode (simulationMode = true):
 *    Captures caller voice via device microphone (LocalSttEngine) and plays AI responses
 *    via device speaker/voice communication stream (LocalTtsEngine) for full offline testing.
 * 2. Local SIP / Telecom Mode (simulationMode = false):
 *    Sets MODE_IN_COMMUNICATION and delegates audio framing to LocalSipClientStub (PJSIP
 *    integration point) when operating with a local SIP trunk or forwarded VoIP channel.
 */
class AudioRoutingManager(private val context: Context) {

    companion object {
        private const val TAG = "AudioRoutingManager"
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val sipStub = LocalSipClientStub()

    @Volatile
    var simulationMode: Boolean = true
        private set

    fun setSimulationMode(enabled: Boolean) {
        simulationMode = enabled
        Log.i(TAG, "Simulation mode set to: $enabled")
    }

    fun getSipStub(): LocalSipClientStub = sipStub

    fun configureAudioForCall(callId: String): Boolean {
        return if (simulationMode) {
            setCallCommunicationMode()
            setSpeakerphoneOn(true)
        } else {
            setCallCommunicationMode()
            sipStub.startSession(callId)
        }
    }

    fun setSpeakerphoneOn(on: Boolean): Boolean {
        return try {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = on
            Log.d(TAG, "Speakerphone set to: $on")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set speakerphone", e)
            false
        }
    }

    @Suppress("DEPRECATION")
    fun isSpeakerphoneOn(): Boolean = audioManager.isSpeakerphoneOn

    fun setMicrophoneMute(muted: Boolean): Boolean {
        return try {
            audioManager.isMicrophoneMute = muted
            Log.d(TAG, "Microphone mute set to: $muted")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set microphone mute", e)
            false
        }
    }

    fun isMicrophoneMuted(): Boolean = audioManager.isMicrophoneMute

    fun setCallCommunicationMode(): Boolean {
        return try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            Log.d(TAG, "Audio mode set to MODE_IN_COMMUNICATION")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set communication mode", e)
            false
        }
    }

    fun resetAudioMode(): Boolean {
        sipStub.stopSession()
        return try {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = false
            audioManager.isMicrophoneMute = false
            audioManager.mode = AudioManager.MODE_NORMAL
            Log.d(TAG, "Audio mode reset to MODE_NORMAL")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to reset audio mode", e)
            false
        }
    }

    fun getAudioCapabilities(
        sttAvailable: Boolean = true,
        ttsOfflineAvailable: Boolean = true
    ): Map<String, Any> {
        return mapOf(
            "directCellularPcmCaptureSupported" to false, // Android OS security policy
            "simulationMode" to simulationMode,
            "onDeviceSttAvailable" to sttAvailable,
            "offlineTtsPackAvailable" to ttsOfflineAvailable,
            "sipBridgeStubReady" to true,
            "sipSessionActive" to sipStub.isSessionActive,
            "inCommunicationModeSupported" to true,
            "speakerphoneSupported" to true,
            "microphoneMuteSupported" to true,
            "androidVersion" to Build.VERSION.RELEASE,
            "sdkInt" to Build.VERSION.SDK_INT
        )
    }
}
