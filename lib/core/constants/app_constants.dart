class AppConstants {
  static const String appName = 'AI Call Assistant';
  static const String appTagline = 'Smart Personal AI Phone Assistant';
  static const String appVersion = '1.2.0';

  // State keys
  static const String keyGeminiApiKey = 'secure_gemini_api_key';
  static const String keyGeminiModel = 'gemini_model';
  static const String keyUserDisplayName = 'user_display_name';
  static const String keyDefaultPhoneCarrier = 'default_phone_carrier';
  static const String keyCallForwardingNumber = 'call_forwarding_number';
  static const String keyHasCompletedOnboarding = 'has_completed_onboarding';
  static const String keyBlockSpamEnabled = 'block_spam_enabled';
  static const String keyAutoAnswerDelaySeconds = 'auto_answer_delay_seconds';
  static const String keySimulationMode = 'simulation_mode';
  static const String keyDatabaseEncryptionKey = 'secure_db_encryption_key';

  // Default AI model
  static const String defaultGeminiModel = 'gemini-2.5-flash';
  static const String fallbackGeminiModel = 'gemini-flash-latest';

  // Languages
  static const String langAuto = 'auto';
  static const String langHindi = 'hi';
  static const String langEnglish = 'en';
  static const String langHinglish = 'hinglish';

  // AI Modes
  static const String modeLocal = 'local';
  static const String modeCloud = 'cloud';

  // Urgency / Priority
  static const String priorityUrgent = 'urgent';
  static const String priorityHigh = 'high';
  static const String priorityMedium = 'medium';
  static const String priorityLow = 'low';

  // Greetings
  static const String defaultEnglishGreeting =
      "Hello! I'm Vivek's personal AI assistant. He is currently unavailable. May I know who is calling and what the call is about?";

  static const String defaultHindiGreeting =
      "नमस्ते! विवेक अभी उपलब्ध नहीं हैं। कृपया बताइए, मैं आपकी क्या सहायता कर सकता हूँ?";

  static const String defaultHinglishGreeting =
      "Hello! Vivek abhi available nahi hain. Kya aap bata sakte hain ki aap kaun bol rahe hain aur kya kaam hai?";

  static String defaultGreetingFor(String language, String ownerName) {
    final name = ownerName.trim().isEmpty ? 'the owner' : ownerName.trim();
    switch (language) {
      case langHindi:
        return "नमस्ते! मैं $name का पर्सनल एआई असिस्टेंट हूँ। वे अभी उपलब्ध नहीं हैं। कृपया बताइए, मैं आपकी क्या सहायता कर सकता हूँ?";
      case langHinglish:
        return "Hello! Main $name ka personal AI assistant hoon. Woh abhi available nahi hain. Kya aap bata sakte hain ki aap kaun bol rahe hain aur kya kaam hai?";
      case langEnglish:
      default:
        return "Hello! I'm $name's personal AI assistant. They are currently unavailable. May I know who is calling and what the call is about?";
    }
  }

  // Default Dialing / Carrier GSM MMI Codes for Conditional Call Forwarding
  static const Map<String, Map<String, String>> carrierForwardingCodes = {
    'Airtel': {
      'whenBusy': '*67*',
      'whenUnanswered': '*61*',
      'whenUnreachable': '*62*',
      'deactivate': '##002#',
      'suffix': '#',
    },
    'Jio': {
      'whenBusy': '*405*',
      'whenUnanswered': '*409*',
      'whenUnreachable': '*410*',
      'deactivate': '*413',
      'suffix': '',
    },
    'Vi (Vodafone Idea)': {
      'whenBusy': '*67*',
      'whenUnanswered': '*61*',
      'whenUnreachable': '*62*',
      'deactivate': '##002#',
      'suffix': '#',
    },
    'BSNL': {
      'whenBusy': '*67*',
      'whenUnanswered': '*61*',
      'whenUnreachable': '*62*',
      'deactivate': '##002#',
      'suffix': '#',
    },
    'Standard GSM (AT&T / T-Mobile / Verizon)': {
      'whenBusy': '*67*',
      'whenUnanswered': '*61*',
      'whenUnreachable': '*62*',
      'deactivate': '##002#',
      'suffix': '#',
    },
  };
}
