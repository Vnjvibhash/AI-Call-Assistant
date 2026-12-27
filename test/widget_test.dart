import 'dart:async';
import 'package:drift/native.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:aicallassistant/app/providers.dart';
import 'package:aicallassistant/core/constants/app_constants.dart';
import 'package:aicallassistant/core/constants/telecom_constants.dart';
import 'package:aicallassistant/core/database/app_database.dart';
import 'package:aicallassistant/core/services/gemini_ai_service.dart';
import 'package:aicallassistant/core/services/secure_storage_service.dart';
import 'package:aicallassistant/core/services/speech_service.dart';
import 'package:aicallassistant/core/services/telecom_bridge_service.dart';
import 'package:aicallassistant/core/services/tts_service.dart';
import 'package:aicallassistant/core/utils/date_formatter.dart';
import 'package:aicallassistant/core/utils/phone_utils.dart';
import 'package:aicallassistant/features/call_management/data/call_session_controller.dart';
import 'package:aicallassistant/shared/widgets/custom_button.dart';
import 'package:aicallassistant/shared/widgets/glass_card.dart';
import 'package:aicallassistant/shared/widgets/status_badge.dart';

class _FakeTtsService implements TextToSpeechService {
  final List<String> spokenTexts = [];

  @override
  Future<void> speak(String text, String language) async {
    spokenTexts.add(text);
  }

  @override
  Future<void> stop() async {}
}

class _FakeSpeechService extends SpeechService {
  @override
  Future<bool> initialize() async => true;

  @override
  Future<bool> startListening({
    required Function(String recognizedWords, bool isFinal) onResult,
    String languageCode = 'en_IN',
  }) async {
    return true;
  }

  @override
  Future<void> stopListening() async {}
}

class _FakeTelecomBridgeService extends TelecomBridgeService {
  final StreamController<Map<String, dynamic>> _controller =
      StreamController<Map<String, dynamic>>.broadcast();
  bool nativePipelineAvailable = false;
  bool lastSimulationMode = true;
  final List<String> submittedSpeeches = [];

  void emitEvent(String type, Map<String, dynamic> data) {
    _controller.add({'type': type, 'data': data});
  }

  @override
  Stream<Map<String, dynamic>> get callEvents => _controller.stream;

  @override
  Future<bool> answerCall({String? callId}) async => true;

  @override
  Future<bool> endCall({String? callId}) async => true;

  @override
  Future<bool> startCallMonitorService() async => true;

  @override
  Future<bool> stopCallMonitorService() async => true;

  @override
  Future<bool> setSimulationMode(bool enabled) async {
    lastSimulationMode = enabled;
    return true;
  }

  @override
  Future<bool> startLocalCallPipeline({
    required String callId,
    required String callerName,
    required String language,
    required String ownerName,
    required String greeting,
  }) async {
    return nativePipelineAvailable;
  }

  @override
  Future<bool> stopLocalCallPipeline() async => true;

  @override
  Future<bool> submitSimulatedCallerSpeech(String text) async {
    submittedSpeeches.add(text);
    return true;
  }

  @override
  Future<bool> setCallScreeningConfig({
    required bool blockSpamEnabled,
    required bool autoSilenceUnknown,
  }) async =>
      true;

  void dispose() {
    _controller.close();
  }
}

void main() {
  group('PhoneUtils Tests', () {
    test('formatPhoneNumber formats Indian numbers correctly', () {
      expect(PhoneUtils.formatPhoneNumber('9876543210'), '+91 98765 43210');
      expect(PhoneUtils.formatPhoneNumber('+919876543210'), '+91 98765 43210');
    });

    test('generateCallForwardingMmiCode generates correct MMI strings', () {
      final airtelBusy = PhoneUtils.generateCallForwardingMmiCode(
        carrier: 'Airtel',
        triggerType: 'whenBusy',
        assistantNumber: '+919999000111',
      );
      expect(airtelBusy, '*67*+919999000111#');

      final jioUnanswered = PhoneUtils.generateCallForwardingMmiCode(
        carrier: 'Jio',
        triggerType: 'whenUnanswered',
        assistantNumber: '+919999000111',
      );
      expect(jioUnanswered, '*409*+919999000111');
    });
  });

  group('DateFormatter Tests', () {
    test('formatDuration formats seconds into human readable text', () {
      expect(DateFormatter.formatDuration(0), '0s');
      expect(DateFormatter.formatDuration(45), '45s');
      expect(DateFormatter.formatDuration(125), '2m 05s');
      expect(DateFormatter.formatDuration(3600), '60m 00s');
    });
  });

  group('GeminiAiService Local Mode & Fallback Tests', () {
    test('local engine detects urgent Hindi intent', () async {
      final service = GeminiAiService(apiKey: null);
      final response = await service.generateCallTurn(
        userSpeech: 'नमस्ते, यह एक बहुत जरूरी आपातकाल है',
        history: [],
        ownerName: 'Vivek',
        preferredLanguage: 'hi',
      );

      expect(response.detectedLanguage, 'hi');
      expect(response.intent, 'URGENT_ALERT');
      expect(response.callbackRequired, true);
    });

    test('local engine detects English callback request', () async {
      final service = GeminiAiService(apiKey: null);
      final response = await service.generateCallTurn(
        userSpeech: 'Please ask Vivek to call me back',
        history: [],
        ownerName: 'Vivek',
        preferredLanguage: 'en',
      );

      expect(response.intent, 'CALLBACK_REQUEST');
      expect(response.callbackRequired, true);
    });

    test('useCloud=false enforces local mode even when API key is configured', () async {
      final service = GeminiAiService(apiKey: 'AIzaSyFakeKeyShouldNotBeCalled');
      final turn = await service.generateCallTurn(
        userSpeech: 'Please call me back regarding the project',
        history: [],
        ownerName: 'Ananya',
        preferredLanguage: 'en',
        useCloud: false,
      );

      expect(turn.intent, 'CALLBACK_REQUEST');
      expect(turn.text.contains('Ananya'), true);

      final summary = await service.generateSummary(
        callerName: 'Rohan',
        phoneNumber: '+919876543210',
        durationSeconds: 42,
        segments: const [],
        ownerName: 'Ananya',
        useCloud: false,
      );
      expect(summary.summary.contains('Rohan'), true);
    });
  });

  group('AppConstants & SecureStorageService Tests', () {
    test('defaultGreetingFor formats owner name dynamically', () {
      final en = AppConstants.defaultGreetingFor(AppConstants.langEnglish, 'Aarav');
      expect(en.contains('Aarav'), true);
      final hi = AppConstants.defaultGreetingFor(AppConstants.langHindi, 'Aarav');
      expect(hi.contains('Aarav'), true);
    });

    test('SecureStorageService persists settings and personalized greetings', () async {
      SharedPreferences.setMockInitialValues({});
      final prefs = await SharedPreferences.getInstance();
      final storage = SecureStorageService(const FlutterSecureStorage(), prefs);

      await storage.setUserDisplayName('Priya');
      await storage.setBlockSpamEnabled(false);
      await storage.setAutoAnswerDelaySeconds(4.0);
      await storage.setSimulationModeEnabled(false);

      expect(storage.getUserDisplayName(), 'Priya');
      expect(storage.isBlockSpamEnabled(), false);
      expect(storage.getAutoAnswerDelaySeconds(), 4.0);
      expect(storage.isSimulationModeEnabled(), false);
      expect(storage.getGreetingMessage(AppConstants.langEnglish).contains('Priya'), true);
    });
  });

  group('AppDatabase Tests', () {
    test('deleteCallRecord cascades across transcripts, summaries, and reminders', () async {
      final db = AppDatabase.forTesting(NativeDatabase.memory());
      addTearDown(db.close);

      const callId = 'call-cascade-1';
      await db.insertCall(
        CallRecordsCompanion.insert(
          id: callId,
          phoneNumber: '+919876543210',
          callerName: 'Test Caller',
          startTime: DateTime.now(),
        ),
      );
      await db.insertTranscriptSegment(
        TranscriptSegmentsCompanion.insert(
          id: 'seg-1',
          callId: callId,
          speaker: 'caller',
          textContent: 'Hello',
          timestamp: DateTime.now(),
          language: 'en',
        ),
      );
      await db.insertOrUpdateSummary(
        CallSummariesCompanion.insert(
          id: 'sum-1',
          callId: callId,
          summary: 'Quick test',
          intent: 'Inquiry',
        ),
      );
      await db.insertReminder(
        CallbackRemindersCompanion.insert(
          id: 'rem-1',
          callId: callId,
          callerName: 'Test Caller',
          phoneNumber: '+919876543210',
          reminderTime: DateTime.now().add(const Duration(hours: 1)),
        ),
      );

      final summaryMap = await db.getSummariesMapForCallIds([callId]);
      expect(summaryMap.containsKey(callId), true);

      await db.deleteCallRecord(callId);

      expect(await db.getCallById(callId), isNull);
      expect(await db.getTranscriptForCall(callId), isEmpty);
      expect(await db.getSummaryForCall(callId), isNull);
      expect(await db.getAllReminders(), isEmpty);
    });
  });

  group('CallSessionController Tests', () {
    test('deduplicates CallScreeningService and InCallService incoming call and persists missed status', () async {
      SharedPreferences.setMockInitialValues({'ai_mode': 'local'});
      final prefs = await SharedPreferences.getInstance();
      final storage = SecureStorageService(const FlutterSecureStorage(), prefs);
      final db = AppDatabase.forTesting(NativeDatabase.memory());
      final fakeTts = _FakeTtsService();
      final fakeSpeech = _FakeSpeechService();
      final fakeTelecom = _FakeTelecomBridgeService();

      final container = ProviderContainer(
        overrides: [
          secureStorageServiceProvider.overrideWithValue(storage),
          databaseProvider.overrideWithValue(db),
          ttsServiceProvider.overrideWithValue(fakeTts),
          speechServiceProvider.overrideWithValue(fakeSpeech),
          telecomBridgeServiceProvider.overrideWithValue(fakeTelecom),
        ],
      );
      addTearDown(() async {
        container.dispose();
        await db.close();
      });

      final controller = container.read(activeCallSessionProvider.notifier);

      // 1. Screening event arrives first
      controller.startIncomingCall(
        callId: 'screen_1',
        phoneNumber: '+919876543210',
        callerName: 'Unknown Caller',
        isScreened: true,
        autoAnswer: false,
      );
      expect(container.read(activeCallSessionProvider)?.callId, 'screen_1');
      expect(container.read(activeCallSessionProvider)?.isScreened, true);

      // 2. Authoritative InCallService event upgrades the same ringing call
      controller.startIncomingCall(
        callId: 'incall_uuid_1',
        phoneNumber: '+919876543210',
        callerName: 'Aarav Mehta',
        isScreened: false,
        autoAnswer: false,
      );
      expect(container.read(activeCallSessionProvider)?.callId, 'incall_uuid_1');
      expect(container.read(activeCallSessionProvider)?.callerName, 'Aarav Mehta');
      expect(container.read(activeCallSessionProvider)?.isScreened, false);

      // 3. Ending while still ringing saves status as missed (not answered_by_ai)
      await controller.endCurrentCall();
      final saved = await db.getCallById('incall_uuid_1');
      expect(saved, isNotNull);
      expect(saved!.status, TelecomConstants.statusMissed);
    });

    test('streams native offline pipeline transcript and state events into CallSessionModel', () async {
      SharedPreferences.setMockInitialValues({'ai_mode': 'local'});
      final prefs = await SharedPreferences.getInstance();
      final storage = SecureStorageService(const FlutterSecureStorage(), prefs);
      final db = AppDatabase.forTesting(NativeDatabase.memory());
      final fakeTts = _FakeTtsService();
      final fakeSpeech = _FakeSpeechService();
      final fakeTelecom = _FakeTelecomBridgeService()..nativePipelineAvailable = true;

      final container = ProviderContainer(
        overrides: [
          secureStorageServiceProvider.overrideWithValue(storage),
          databaseProvider.overrideWithValue(db),
          ttsServiceProvider.overrideWithValue(fakeTts),
          speechServiceProvider.overrideWithValue(fakeSpeech),
          telecomBridgeServiceProvider.overrideWithValue(fakeTelecom),
        ],
      );
      addTearDown(() async {
        fakeTelecom.dispose();
        container.dispose();
        await db.close();
      });

      final controller = container.read(activeCallSessionProvider.notifier);
      controller.startIncomingCall(
        callId: 'native_pipe_1',
        phoneNumber: '+919876543210',
        callerName: 'Vikram',
        autoAnswer: false,
      );
      await controller.answerWithAi();

      fakeTelecom.emitEvent(TelecomConstants.eventPipelineStateChanged, {
        'callId': 'native_pipe_1',
        'pipelineState': 'LISTENING',
      });
      fakeTelecom.emitEvent(TelecomConstants.eventTranscriptPartial, {
        'callId': 'native_pipe_1',
        'text': 'Please call me',
      });
      fakeTelecom.emitEvent(TelecomConstants.eventTranscriptSegment, {
        'callId': 'native_pipe_1',
        'speaker': 'caller',
        'text': 'Please call me back',
        'language': 'en',
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));

      final session = container.read(activeCallSessionProvider);
      expect(session, isNotNull);
      expect(session!.segments.length, 1);
      expect(session.segments.first.text, 'Please call me back');
      expect(fakeTts.spokenTexts, isEmpty); // Native Kotlin LocalTtsEngine handled speech

      await controller.endCurrentCall();
    });
  });

  group('Widget Tests', () {
    testWidgets('StatusBadge renders priority correctly', (tester) async {
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: StatusBadge.priority('urgent'),
          ),
        ),
      );

      expect(find.text('URGENT'), findsOneWidget);
    });

    testWidgets('CustomButton renders text and triggers callback', (tester) async {
      bool clicked = false;
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: CustomButton(
              text: 'Simulate Call',
              onPressed: () => clicked = true,
            ),
          ),
        ),
      );

      expect(find.text('Simulate Call'), findsOneWidget);
      await tester.tap(find.text('Simulate Call'));
      expect(clicked, true);
    });

    testWidgets('GlassCard renders child widget', (tester) async {
      await tester.pumpWidget(
        const MaterialApp(
          home: Scaffold(
            body: GlassCard(
              child: Text('Card Content'),
            ),
          ),
        ),
      );

      expect(find.text('Card Content'), findsOneWidget);
    });
  });
}
