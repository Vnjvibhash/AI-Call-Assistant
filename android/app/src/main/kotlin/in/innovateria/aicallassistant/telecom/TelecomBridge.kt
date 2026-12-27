package `in`.innovateria.aicallassistant.telecom

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import `in`.innovateria.aicallassistant.ai.LocalAiEngine
import `in`.innovateria.aicallassistant.audio.AudioRoutingManager
import `in`.innovateria.aicallassistant.audio.LocalSttEngine
import `in`.innovateria.aicallassistant.audio.LocalTtsEngine
import `in`.innovateria.aicallassistant.permissions.PermissionManager
import `in`.innovateria.aicallassistant.services.CallMonitorService
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

class TelecomBridge(
    private val context: Context,
    private var activity: Activity?,
    messenger: BinaryMessenger
) : MethodChannel.MethodCallHandler {

    companion object {
        const val METHOD_CHANNEL_NAME = "in.innovateria.aicallassistant/telecom"
        const val EVENT_CHANNEL_NAME = "in.innovateria.aicallassistant/telecom_events"
    }

    private val methodChannel = MethodChannel(messenger, METHOD_CHANNEL_NAME)
    private val eventChannel = EventChannel(messenger, EVENT_CHANNEL_NAME)
    private val audioRoutingManager = AudioRoutingManager(context)
    private val permissionManager = PermissionManager(context)
    private val localAiEngine = LocalAiEngine()
    private val localSttEngine = LocalSttEngine(context)
    private val localTtsEngine = LocalTtsEngine(context)
    private val localCallPipeline = LocalCallPipeline(
        context = context,
        audioRoutingManager = audioRoutingManager,
        sttEngine = localSttEngine,
        ttsEngine = localTtsEngine,
        aiEngine = localAiEngine
    )

    private var pendingDialerResult: MethodChannel.Result? = null
    private var pendingScreeningResult: MethodChannel.Result? = null
    private var pendingBatteryResult: MethodChannel.Result? = null

    init {
        methodChannel.setMethodCallHandler(this)
        eventChannel.setStreamHandler(CallStateBroadcaster)
    }

    fun setActivity(act: Activity?) {
        this.activity = act
    }

    fun onActivityResult(requestCode: Int, resultCode: Int) {
        when (requestCode) {
            PermissionManager.REQUEST_CODE_DEFAULT_DIALER -> {
                pendingDialerResult?.success(
                    resultCode == Activity.RESULT_OK || permissionManager.isDefaultDialer()
                )
                pendingDialerResult = null
            }
            PermissionManager.REQUEST_CODE_CALL_SCREENING -> {
                pendingScreeningResult?.success(
                    resultCode == Activity.RESULT_OK || permissionManager.isCallScreeningRoleHeld()
                )
                pendingScreeningResult = null
            }
            PermissionManager.REQUEST_CODE_BATTERY_OPTIMIZATION -> {
                pendingBatteryResult?.success(
                    permissionManager.isIgnoringBatteryOptimizations()
                )
                pendingBatteryResult = null
            }
        }
    }

    fun teardown() {
        localCallPipeline.stopSession()
        localSttEngine.destroy()
        localTtsEngine.shutdown()
        pendingDialerResult?.success(false)
        pendingDialerResult = null
        pendingScreeningResult?.success(false)
        pendingScreeningResult = null
        pendingBatteryResult?.success(false)
        pendingBatteryResult = null
        methodChannel.setMethodCallHandler(null)
        eventChannel.setStreamHandler(null)
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "isDefaultDialer" -> {
                result.success(permissionManager.isDefaultDialer())
            }
            "requestDefaultDialer" -> {
                val act = activity
                if (act == null) {
                    result.error("NO_ACTIVITY", "Activity is not available to request default dialer", null)
                    return
                }
                if (permissionManager.isDefaultDialer()) {
                    result.success(true)
                    return
                }
                pendingDialerResult?.success(false)
                pendingDialerResult = result
                val launched = permissionManager.requestDefaultDialer(act)
                if (!launched) {
                    pendingDialerResult = null
                    result.success(permissionManager.isDefaultDialer())
                }
            }
            "isCallScreeningRoleHeld" -> {
                result.success(permissionManager.isCallScreeningRoleHeld())
            }
            "requestCallScreeningRole" -> {
                val act = activity
                if (act == null) {
                    result.error("NO_ACTIVITY", "Activity is not available to request call screening role", null)
                    return
                }
                if (permissionManager.isCallScreeningRoleHeld()) {
                    result.success(true)
                    return
                }
                pendingScreeningResult?.success(false)
                pendingScreeningResult = result
                val launched = permissionManager.requestCallScreeningRole(act)
                if (!launched) {
                    pendingScreeningResult = null
                    result.success(permissionManager.isCallScreeningRoleHeld())
                }
            }
            "isIgnoringBatteryOptimizations" -> {
                result.success(permissionManager.isIgnoringBatteryOptimizations())
            }
            "requestIgnoreBatteryOptimizations" -> {
                val act = activity
                if (act == null) {
                    result.error("NO_ACTIVITY", "Activity is not available to request battery optimization exemption", null)
                    return
                }
                if (permissionManager.isIgnoringBatteryOptimizations()) {
                    result.success(true)
                    return
                }
                pendingBatteryResult?.success(false)
                pendingBatteryResult = result
                val launched = permissionManager.requestIgnoreBatteryOptimizations(act)
                if (!launched) {
                    pendingBatteryResult = null
                    result.success(permissionManager.isIgnoringBatteryOptimizations())
                }
            }
            "getPermissionStatus" -> {
                result.success(permissionManager.getPermissionStatus())
            }
            "answerCall" -> {
                val callId = call.argument<String>("callId")
                val success = AiInCallService.answerCall(callId)
                if (success) {
                    audioRoutingManager.setCallCommunicationMode()
                }
                result.success(success)
            }
            "endCall" -> {
                val callId = call.argument<String>("callId")
                localCallPipeline.stopSession()
                val success = AiInCallService.disconnectCall(callId)
                audioRoutingManager.resetAudioMode()
                CallMonitorService.resetToStandbyOrStop(context)
                result.success(success)
            }
            "rejectCall" -> {
                val callId = call.argument<String>("callId")
                localCallPipeline.stopSession()
                val success = AiInCallService.rejectCall(callId)
                result.success(success)
            }
            "setSpeakerphone" -> {
                val enabled = call.argument<Boolean>("enabled") ?: false
                AiInCallService.setSpeakerAudioRoute(enabled)
                val success = audioRoutingManager.setSpeakerphoneOn(enabled)
                result.success(success)
            }
            "setMute" -> {
                val muted = call.argument<Boolean>("muted") ?: false
                val success = audioRoutingManager.setMicrophoneMute(muted)
                result.success(success)
            }
            "setSimulationMode" -> {
                val enabled = call.argument<Boolean>("enabled") ?: true
                audioRoutingManager.setSimulationMode(enabled)
                CallStateBroadcaster.emitSimulationModeChanged(enabled)
                result.success(true)
            }
            "getSimulationMode" -> {
                result.success(audioRoutingManager.simulationMode)
            }
            "getAudioRoutingCapabilities" -> {
                val caps = audioRoutingManager.getAudioCapabilities(
                    sttAvailable = localSttEngine.isOnDeviceAvailable(),
                    ttsOfflineAvailable = localTtsEngine.isOfflinePackAvailable("en")
                ).toMutableMap()
                caps["offlineHindiTtsAvailable"] = localTtsEngine.isOfflinePackAvailable("hi")
                caps["localAiBackend"] = localAiEngine.activeBackendName
                result.success(caps)
            }
            "startCallMonitorService" -> {
                result.success(CallMonitorService.startService(context))
            }
            "stopCallMonitorService" -> {
                CallMonitorService.stopService(context)
                result.success(true)
            }
            "setCallScreeningConfig" -> {
                val blockSpam = call.argument<Boolean>("blockSpamEnabled") ?: true
                val autoSilenceUnknown = call.argument<Boolean>("autoSilenceUnknown") ?: false
                AiCallScreeningService.blockSpamEnabled = blockSpam
                AiCallScreeningService.autoSilenceUnknown = autoSilenceUnknown
                result.success(true)
            }
            "startLocalCallPipeline" -> {
                val callId = call.argument<String>("callId") ?: ""
                val callerName = call.argument<String>("callerName") ?: "Incoming Caller"
                val language = call.argument<String>("language") ?: "en"
                val ownerName = call.argument<String>("ownerName") ?: "the owner"
                val greeting = call.argument<String>("greeting") ?: ""
                if (callId.isEmpty()) {
                    result.success(false)
                    return
                }
                localCallPipeline.startSession(
                    callId = callId,
                    callerName = callerName,
                    language = language,
                    ownerName = ownerName,
                    greetingText = greeting
                )
                result.success(true)
            }
            "stopLocalCallPipeline" -> {
                localCallPipeline.stopSession()
                result.success(true)
            }
            "startLocalListening" -> {
                localCallPipeline.startListening()
                result.success(true)
            }
            "stopLocalListening" -> {
                localCallPipeline.stopListening()
                result.success(true)
            }
            "submitSimulatedCallerSpeech" -> {
                val text = call.argument<String>("text") ?: ""
                localCallPipeline.submitCallerText(text)
                result.success(true)
            }
            "speakLocalText" -> {
                val text = call.argument<String>("text") ?: ""
                val language = call.argument<String>("language") ?: "en"
                localTtsEngine.speak(text, language) {
                    result.success(true)
                }
            }
            "stopLocalTts" -> {
                localTtsEngine.stop()
                result.success(true)
            }
            "processLocalAiMessage" -> {
                val text = call.argument<String>("text") ?: ""
                val callerName = call.argument<String>("callerName")
                val languageHint = call.argument<String>("languageHint")
                val ownerName = call.argument<String>("ownerName") ?: "the owner"
                val res = localAiEngine.processMessage(text, callerName, languageHint, ownerName)
                result.success(
                    mapOf(
                        "intent" to res.intent,
                        "urgency" to res.urgency,
                        "callbackRequired" to res.callbackRequired,
                        "suggestedResponse" to res.suggestedResponse,
                        "detectedLanguage" to res.detectedLanguage,
                        "shouldHangup" to res.shouldHangup
                    )
                )
            }
            "launchCallForwardingDialer" -> {
                val mmiCode = call.argument<String>("mmiCode")?.trim() ?: ""
                if (mmiCode.isEmpty()) {
                    result.success(false)
                    return
                }
                try {
                    // Encode only '#' as '%23' so '*' and '+' remain valid MMI dialer characters.
                    val encodedMmi = mmiCode.replace("#", "%23")
                    val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$encodedMmi")).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    if (intent.resolveActivity(context.packageManager) != null) {
                        context.startActivity(intent)
                        result.success(true)
                    } else {
                        result.success(false)
                    }
                } catch (e: Exception) {
                    result.error("DIALER_ERROR", e.localizedMessage, null)
                }
            }
            else -> result.notImplemented()
        }
    }
}
