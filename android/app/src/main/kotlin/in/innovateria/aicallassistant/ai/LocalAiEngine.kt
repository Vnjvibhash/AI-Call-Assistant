package `in`.innovateria.aicallassistant.ai

import java.util.Locale

/**
 * Pluggable On-Device Inference Backend interface.
 *
 * Replace [RuleBasedLocalLlmBackend] with an [MlcLlmBackend] or [QwenCppBackend]
 * implementation (via JNI / llama.cpp / MLC Chat Android AAR) without changing
 * [LocalAiEngine], [LocalCallPipeline], or Flutter consumers.
 */
interface LocalLlmBackend {
    val backendName: String

    fun generateResponse(
        userText: String,
        history: List<Pair<String, String>>,
        callerName: String?,
        languageHint: String?,
        ownerName: String
    ): LocalAiEngine.IntentResult
}

/**
 * Native MLC LLM / qwen.cpp Integration Stub.
 *
 * Example JNI hook for local quantized Qwen / Llama inference:
 *   external fun nativeInitModel(modelPath: String, threads: Int): Boolean
 *   external fun nativeInferJson(prompt: String, maxTokens: Int): String
 */
class NativeLocalLlmStubBackend(
    private val fallback: LocalLlmBackend = RuleBasedLocalLlmBackend()
) : LocalLlmBackend {

    override val backendName: String = "qwen_cpp_stub_with_rule_fallback"

    var isModelLoaded: Boolean = false
        private set

    fun loadModel(@Suppress("UNUSED_PARAMETER") modelPath: String): Boolean {
        // Wire nativeInitModel(modelPath, threads = 4) here once GGUF/MLC weights are bundled.
        isModelLoaded = false
        return isModelLoaded
    }

    override fun generateResponse(
        userText: String,
        history: List<Pair<String, String>>,
        callerName: String?,
        languageHint: String?,
        ownerName: String
    ): LocalAiEngine.IntentResult {
        // When native GGUF/MLC runtime is loaded, run prompt -> JSON parse -> IntentResult here.
        return fallback.generateResponse(userText, history, callerName, languageHint, ownerName)
    }
}

/**
 * On-Device Rule & Intent Classifier (100% offline, zero latency).
 */
class RuleBasedLocalLlmBackend : LocalLlmBackend {

    override val backendName: String = "on_device_rule_classifier_v2"

    override fun generateResponse(
        userText: String,
        history: List<Pair<String, String>>,
        callerName: String?,
        languageHint: String?,
        ownerName: String
    ): LocalAiEngine.IntentResult {
        val lower = userText.lowercase(Locale.ROOT).trim()
        val resolvedOwner = ownerName.trim().ifEmpty { "the owner" }

        val isHindi = containsHindi(userText) || languageHint == "hi"
        val isHinglish = !isHindi && (
            languageHint == "hinglish" ||
                lower.contains("hai") ||
                lower.contains("karo") ||
                lower.contains("bol") ||
                lower.contains("bhai") ||
                lower.contains("kya") ||
                lower.contains("aap") ||
                lower.contains("bata")
            )
        val detectedLang = if (isHindi) "hi" else if (isHinglish) "hinglish" else "en"

        // Urgency Detection
        val isUrgent = lower.contains("urgent") ||
            lower.contains("emergency") ||
            lower.contains("immediately") ||
            lower.contains("asap") ||
            lower.contains("जरूरी") ||
            lower.contains("आपातकाल") ||
            lower.contains("तुरंत")

        val urgency = when {
            isUrgent -> "urgent"
            lower.contains("important") || lower.contains("महत्वपूर्ण") -> "high"
            lower.contains("offer") || lower.contains("credit card") || lower.contains("loan") -> "low"
            else -> "medium"
        }

        // Callback Detection
        val callbackRequested = lower.contains("call me back") ||
            lower.contains("call back") ||
            lower.contains("callback") ||
            lower.contains("please call") ||
            lower.contains("कॉल बैक") ||
            lower.contains("वापस कॉल") ||
            lower.contains("बात करनी है")

        // Hangup / Wrap-up Detection
        val wantsToEnd = lower.contains("bye") ||
            lower.contains("goodbye") ||
            lower.contains("thank you") ||
            lower.contains("thanks") ||
            lower.contains("that's all") ||
            lower.contains("धन्यवाद") ||
            lower.contains("अलविदा") ||
            lower.contains("shukriya")

        val intent: String
        val response: String
        var shouldHangup = false
        var needsCallback = callbackRequested || isUrgent

        when {
            wantsToEnd -> {
                intent = "CALL_WRAPUP"
                shouldHangup = true
                response = when {
                    isHindi -> "बात करने के लिए धन्यवाद। मैं $resolvedOwner को आपका संदेश दे दूँगा। नमस्ते!"
                    isHinglish -> "Baat karne ke liye shukriya. Main $resolvedOwner ko aapka message de doonga. Bye!"
                    else -> "Thank you for calling. I will pass your message to $resolvedOwner. Goodbye!"
                }
            }
            lower.contains("credit card") || lower.contains("loan") || lower.contains("insurance") || lower.contains("offer") -> {
                intent = "SPAM_TELEMARKETING"
                needsCallback = false
                shouldHangup = true
                response = when {
                    isHindi -> "क्षमा कीजिए, $resolvedOwner को अभी किसी प्रमोशनल कॉल में रुचि नहीं है। धन्यवाद।"
                    isHinglish -> "Sorry, $resolvedOwner ko abhi promotional offers mein interest nahi hai. Thank you."
                    else -> "Thank you, but $resolvedOwner is not interested in promotional offers right now. Goodbye."
                }
            }
            isUrgent -> {
                intent = "URGENT_ALERT"
                needsCallback = true
                response = when {
                    isHindi -> "मैंने आपकी बात की गंभीरता नोट कर ली है। मैं तुरंत $resolvedOwner को अलर्ट भेज रहा हूँ।"
                    isHinglish -> "Maine isse urgent mark kar diya hai aur $resolvedOwner ko turant alert bhej raha hoon."
                    else -> "I have marked this as urgent and am alerting $resolvedOwner immediately. Please share any key details."
                }
            }
            lower.contains("delivery") || lower.contains("package") || lower.contains("parcel") || lower.contains("courier") || lower.contains("डिलीवरी") -> {
                intent = "DELIVERY_COURIER"
                response = when {
                    isHindi -> "कृपया पैकेज गेट या रिसेप्शन पर छोड़ दें। मैं $resolvedOwner को अभी सूचित कर रहा हूँ।"
                    isHinglish -> "Please package gate ya reception par drop kar dijiye. Main $resolvedOwner ko bata raha hoon."
                    else -> "Please leave the delivery at the gate or reception, and I will notify $resolvedOwner right away."
                }
            }
            lower.contains("payment") || lower.contains("invoice") || lower.contains("bank") || lower.contains("पेमेंट") -> {
                intent = "PAYMENT_BILLING"
                needsCallback = true
                response = when {
                    isHindi -> "पेमेंट से जुड़ी जानकारी नोट कर ली गई है। $resolvedOwner जल्द ही आपसे संपर्क करेंगे।"
                    isHinglish -> "Payment ke regarding aapka message note kar liya hai. $resolvedOwner jaldi aapko call karenge."
                    else -> "I have noted your billing inquiry and flagged $resolvedOwner to follow up with you shortly."
                }
            }
            lower.contains("meeting") || lower.contains("appointment") || lower.contains("मीटिंग") -> {
                intent = "SCHEDULE_MEETING"
                needsCallback = true
                response = when {
                    isHindi -> "मैंने आपकी मीटिंग का अनुरोध नोट कर लिया है। क्या आप कोई पसंदीदा समय बताना चाहेंगे?"
                    isHinglish -> "Maine aapka meeting request note kar liya hai. Kya aap koi preferred time batana chahenge?"
                    else -> "I have noted your meeting request for $resolvedOwner. What time works best for you?"
                }
            }
            callbackRequested -> {
                intent = "CALLBACK_REQUEST"
                needsCallback = true
                response = when {
                    isHindi -> "ज़रूर, मैंने आपका कॉलबैक अनुरोध नोट कर लिया है। $resolvedOwner आपको जल्द ही कॉल करेंगे।"
                    isHinglish -> "Bilkul, maine aapka callback request note kar liya hai. $resolvedOwner aapko jaldi call karenge."
                    else -> "Certainly, I have recorded your callback request. $resolvedOwner will return your call shortly."
                }
            }
            lower.contains("project") || lower.contains("work") || lower.contains("काम") -> {
                intent = "PROJECT_DISCUSSION"
                needsCallback = true
                response = when {
                    isHindi -> "प्रोजेक्ट के संबंध में आपकी बात दर्ज कर ली गई है। क्या कोई विशेष समय है जब आप बात करना चाहते हैं?"
                    isHinglish -> "Project ke baare mein aapka message note kar liya hai. Kab tak callback chahiye?"
                    else -> "I have noted this regarding the project. Is there a preferred time today for $resolvedOwner to reach out?"
                }
            }
            lower.contains("who are you") || lower.contains("कौन हो") || lower.contains("आप कौन") -> {
                intent = "INQUIRE_IDENTITY"
                response = when {
                    isHindi -> "मैं $resolvedOwner का पर्सनल ऑफलाइन एआई फोन असिस्टेंट हूँ। कृपया बताएं मैं क्या संदेश दूँ?"
                    isHinglish -> "Main $resolvedOwner ka personal AI phone assistant hoon. Batayein main kya message note karoon?"
                    else -> "I am $resolvedOwner's personal offline AI phone assistant. May I take a message for them?"
                }
            }
            else -> {
                intent = "GENERAL_INQUIRY"
                response = when {
                    isHindi -> "धन्यवाद। मैंने आपका संदेश नोट कर लिया है और $resolvedOwner तक पहुँचा दूँगा।"
                    isHinglish -> "Thank you, maine aapka message note kar liya hai aur $resolvedOwner ko bata doonga."
                    else -> "Thank you. I have recorded your message and will pass it to $resolvedOwner."
                }
            }
        }

        return LocalAiEngine.IntentResult(
            intent = intent,
            urgency = urgency,
            callbackRequired = needsCallback,
            suggestedResponse = response,
            detectedLanguage = detectedLang,
            shouldHangup = shouldHangup
        )
    }

    private fun containsHindi(text: String): Boolean {
        for (char in text) {
            val block = Character.UnicodeBlock.of(char)
            if (block == Character.UnicodeBlock.DEVANAGARI) {
                return true
            }
        }
        return false
    }
}

/**
 * Facade for 100% On-Device AI Reasoning.
 */
class LocalAiEngine(
    private var backend: LocalLlmBackend = NativeLocalLlmStubBackend()
) {

    data class IntentResult(
        val intent: String,
        val urgency: String,
        val callbackRequired: Boolean,
        val suggestedResponse: String,
        val detectedLanguage: String,
        val shouldHangup: Boolean = false
    )

    val activeBackendName: String
        get() = backend.backendName

    fun setBackend(newBackend: LocalLlmBackend) {
        backend = newBackend
    }

    fun processMessage(
        text: String,
        callerName: String? = null,
        languageHint: String? = null,
        ownerName: String = "the owner",
        history: List<Pair<String, String>> = emptyList()
    ): IntentResult {
        return backend.generateResponse(
            userText = text,
            history = history,
            callerName = callerName,
            languageHint = languageHint,
            ownerName = ownerName
        )
    }
}
