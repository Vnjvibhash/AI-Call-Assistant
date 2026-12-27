package `in`.innovateria.aicallassistant.telecom

import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.VideoProfile
import android.util.Log
import `in`.innovateria.aicallassistant.services.CallMonitorService
import java.util.UUID

/**
 * Android InCallService implementation.
 *
 * NOTE ON ANDROID SYSTEM TELEPHONY ARCHITECTURE & FEASIBILITY:
 * InCallService is the official Android Telecom framework service for call handling.
 * To be bound by Android OS for incoming/outgoing cellular calls, the application
 * must be designated as the system's Default Phone / Dialer App.
 *
 * Once designated as Default Dialer, this service receives onCallAdded() and can:
 * - Answer incoming calls programmatically: call.answer(VideoProfile.STATE_AUDIO_ONLY)
 * - Disconnect/reject calls: call.disconnect() / call.reject()
 * - Hold/unhold calls: call.hold() / call.unhold()
 * - Monitor call states and duration
 */
class AiInCallService : InCallService() {

    companion object {
        private const val TAG = "AiInCallService"
        private var instance: AiInCallService? = null
        private val activeCalls = mutableMapOf<String, Call>()

        fun getInstance(): AiInCallService? = instance

        fun getActiveCall(callId: String): Call? = activeCalls[callId]

        fun getPrimaryCall(): Call? = activeCalls.values.firstOrNull()

        fun answerCall(callId: String?): Boolean {
            val call = if (callId != null) activeCalls[callId] else getPrimaryCall()
            return if (call != null) {
                try {
                    call.answer(VideoProfile.STATE_AUDIO_ONLY)
                    Log.d(TAG, "Call answered successfully: ${call.details.handle}")
                    true
                } catch (e: Exception) {
                    Log.e(TAG, "Error answering call", e)
                    false
                }
            } else {
                Log.w(TAG, "No active call found to answer")
                false
            }
        }

        fun disconnectCall(callId: String?): Boolean {
            val call = if (callId != null) activeCalls[callId] else getPrimaryCall()
            return if (call != null) {
                try {
                    call.disconnect()
                    Log.d(TAG, "Call disconnected")
                    true
                } catch (e: Exception) {
                    Log.e(TAG, "Error disconnecting call", e)
                    false
                }
            } else {
                false
            }
        }

        fun rejectCall(callId: String?): Boolean {
            val call = if (callId != null) activeCalls[callId] else getPrimaryCall()
            return if (call != null) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        call.reject(Call.REJECT_REASON_DECLINED)
                    } else {
                        @Suppress("DEPRECATION")
                        call.reject(false, null)
                    }
                    true
                } catch (e: Exception) {
                    Log.e(TAG, "Error rejecting call", e)
                    false
                }
            } else {
                false
            }
        }

        fun setSpeakerAudioRoute(speakerOn: Boolean): Boolean {
            val service = instance ?: return false
            return try {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    @Suppress("DEPRECATION")
                    val route = if (speakerOn) {
                        CallAudioState.ROUTE_SPEAKER
                    } else {
                        CallAudioState.ROUTE_WIRED_OR_EARPIECE
                    }
                    @Suppress("DEPRECATION")
                    service.setAudioRoute(route)
                    true
                } else {
                    false
                }
            } catch (e: Exception) {
                Log.w(TAG, "InCallService audio route change skipped", e)
                false
            }
        }
    }

    private val callCallbacks = mutableMapOf<Call, Call.Callback>()
    private val callIdentifiers = mutableMapOf<Call, String>()

    override fun onCreate() {
        super.onCreate()
        instance = this
        Log.i(TAG, "AiInCallService created and bound by Telecom subsystem")
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        activeCalls.clear()
        callCallbacks.clear()
        callIdentifiers.clear()
        Log.i(TAG, "AiInCallService destroyed")
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        val callId = UUID.randomUUID().toString()
        callIdentifiers[call] = callId
        activeCalls[callId] = call
        Log.i(TAG, "onCallAdded: callId=$callId, state=${call.state}")

        val callback = object : Call.Callback() {
            override fun onStateChanged(targetCall: Call, state: Int) {
                super.onStateChanged(targetCall, state)
                handleStateChange(targetCall, state)
            }

            override fun onDetailsChanged(targetCall: Call, details: Call.Details) {
                super.onDetailsChanged(targetCall, details)
                Log.d(TAG, "onDetailsChanged: ${details.handle}")
            }
        }

        callCallbacks[call] = callback
        call.registerCallback(callback)

        val handle = call.details.handle
        val phoneNumber = handle?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: "Unknown"
        val callerName = resolveCallerName(call)

        CallStateBroadcaster.emitIncomingCall(
            callId = callId,
            phoneNumber = phoneNumber,
            callerName = callerName,
            isScreened = false
        )

        CallMonitorService.updateCallStatus(
            context = applicationContext,
            title = "Incoming Call: $callerName",
            statusText = "$phoneNumber • AI Assistant Ready",
            isInCall = true,
            isRinging = call.state == Call.STATE_RINGING
        )
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        val callId = getCallIdentifier(call)
        activeCalls.remove(callId)
        callIdentifiers.remove(call)
        val callback = callCallbacks.remove(call)
        if (callback != null) {
            call.unregisterCallback(callback)
        }

        val duration = call.details.connectTimeMillis.let { connectTime ->
            if (connectTime > 0) (System.currentTimeMillis() - connectTime) / 1000 else 0L
        }

        CallStateBroadcaster.emitCallEnded(
            callId = callId,
            durationSeconds = duration,
            reason = "Call disconnected"
        )
        if (activeCalls.isEmpty()) {
            CallMonitorService.resetToStandbyOrStop(applicationContext)
        }
        Log.i(TAG, "onCallRemoved: callId=$callId, duration=${duration}s")
    }

    private fun handleStateChange(call: Call, state: Int) {
        val callId = getCallIdentifier(call)
        val stateName = when (state) {
            Call.STATE_RINGING -> "RINGING"
            Call.STATE_DIALING -> "DIALING"
            Call.STATE_ACTIVE -> "ACTIVE"
            Call.STATE_HOLDING -> "HOLDING"
            Call.STATE_DISCONNECTED -> "DISCONNECTED"
            Call.STATE_CONNECTING -> "CONNECTING"
            Call.STATE_SELECT_PHONE_ACCOUNT -> "SELECT_ACCOUNT"
            else -> "UNKNOWN"
        }

        Log.d(TAG, "Call $callId changed state to: $stateName")

        if (state == Call.STATE_ACTIVE) {
            CallStateBroadcaster.emitCallAnswered(callId, "AI_ASSISTANT")
        } else {
            CallStateBroadcaster.emitCallStateChanged(callId, stateName)
        }
    }

    private fun resolveCallerName(call: Call): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val contactName = call.details.contactDisplayName?.takeIf { it.isNotBlank() }
            if (contactName != null) return contactName
        }
        return call.details.callerDisplayName?.takeIf { it.isNotBlank() } ?: "Unknown Caller"
    }

    private fun getCallIdentifier(call: Call): String {
        return callIdentifiers[call] ?: UUID.randomUUID().toString()
    }
}
