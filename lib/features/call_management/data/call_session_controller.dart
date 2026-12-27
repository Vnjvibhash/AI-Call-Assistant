import 'dart:async';
import 'package:drift/drift.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:uuid/uuid.dart';
import '../../../app/providers.dart';
import '../../../core/constants/app_constants.dart';
import '../../../core/constants/telecom_constants.dart';
import '../../../core/database/app_database.dart';
import '../../../core/services/speech_service.dart';
import '../../../core/services/telecom_bridge_service.dart';
import '../../../core/services/tts_service.dart';
import '../domain/call_session_model.dart';

class CallSessionController extends StateNotifier<CallSessionModel?> {
  final Ref _ref;
  final TelecomBridgeService _telecom;
  final TextToSpeechService _tts;
  final SpeechService _speech;
  final AppDatabase _db;

  StreamSubscription<Map<String, dynamic>>? _telecomSub;
  StreamSubscription<bool>? _speechStateSub;
  Timer? _autoAnswerTimer;
  Timer? _durationTimer;
  Timer? _streamingTimer;
  Timer? _streamingCommitTimer;
  Timer? _hangupTimer;
  Timer? _listenResumeTimer;
  Timer? _dismissTimer;
  bool _isDisposed = false;
  bool _isEndingCall = false;
  bool _usingNativeLocalPipeline = false;
  final _uuid = const Uuid();

  CallSessionController(
    this._ref,
    this._telecom,
    this._tts,
    this._speech,
    this._db,
  ) : super(null) {
    _listenToNativeEvents();
    _listenToSpeechState();
  }

  void _listenToSpeechState() {
    _speechStateSub = _speech.onListeningStateChanged.listen((isListening) {
      if (_isDisposed || state == null) return;
      if (!isListening &&
          state!.isListeningToCaller &&
          !(_streamingTimer?.isActive ?? false) &&
          !(_streamingCommitTimer?.isActive ?? false)) {
        final pendingWords = state!.currentSpokenWords.trim();
        state = state!.copyWith(isListeningToCaller: false, currentSpokenWords: '');
        if (pendingWords.isNotEmpty) {
          _processCallerSpeech(pendingWords);
        }
      }
    });
  }

  void _listenToNativeEvents() {
    _telecomSub = _telecom.callEvents.listen((event) {
      if (_isDisposed) return;
      final type = event['type'] as String?;
      final data = Map<String, dynamic>.from(event['data'] ?? {});

      if (type == TelecomConstants.eventIncomingCall) {
        final callId = data['callId']?.toString() ?? _uuid.v4();
        final phoneNumber = data['phoneNumber']?.toString() ?? 'Unknown';
        final callerName = data['callerName']?.toString() ?? 'Incoming Caller';
        final isScreened = data['isScreened'] == true;

        startIncomingCall(
          callId: callId,
          phoneNumber: phoneNumber,
          callerName: callerName,
          isScreened: isScreened,
        );
      } else if (type == TelecomConstants.eventCallAnswered) {
        if (state != null && state!.callState != TelecomConstants.stateActive) {
          onCallConnected();
        }
      } else if (type == TelecomConstants.eventCallEnded) {
        if (state != null && !_isEndingCall) {
          endCurrentCall();
        }
      } else if (type == TelecomConstants.eventTranscriptPartial) {
        if (!_usingNativeLocalPipeline || state == null) return;
        final eventCallId = data['callId']?.toString();
        if (eventCallId != state!.callId) return;
        final partial = data['text']?.toString() ?? '';
        state = state!.copyWith(
          currentSpokenWords: partial,
          isListeningToCaller: true,
          isAiThinking: false,
          isAiSpeaking: false,
        );
      } else if (type == TelecomConstants.eventTranscriptSegment) {
        if (!_usingNativeLocalPipeline || state == null) return;
        final eventCallId = data['callId']?.toString();
        if (eventCallId != state!.callId) return;
        final speaker = data['speaker']?.toString() ?? 'ai';
        final text = data['text']?.toString() ?? '';
        final lang = data['language']?.toString() ?? 'en';
        if (text.isNotEmpty) {
          _addSegment(speaker: speaker, text: text, language: lang);
        }
      } else if (type == TelecomConstants.eventPipelineStateChanged) {
        if (!_usingNativeLocalPipeline || state == null) return;
        final eventCallId = data['callId']?.toString();
        if (eventCallId != state!.callId) return;
        final pipelineState = data['pipelineState']?.toString() ?? 'IDLE';
        switch (pipelineState) {
          case 'LISTENING':
            state = state!.copyWith(
              isListeningToCaller: true,
              isAiThinking: false,
              isAiSpeaking: false,
            );
            break;
          case 'THINKING':
            state = state!.copyWith(
              isListeningToCaller: false,
              currentSpokenWords: '',
              isAiThinking: true,
              isAiSpeaking: false,
            );
            break;
          case 'SPEAKING':
            state = state!.copyWith(
              isListeningToCaller: false,
              currentSpokenWords: '',
              isAiThinking: false,
              isAiSpeaking: true,
            );
            break;
          case 'IDLE':
          case 'ENDED':
          default:
            state = state!.copyWith(
              isListeningToCaller: false,
              isAiThinking: false,
              isAiSpeaking: false,
            );
            break;
        }
      }
    });
  }

  void _cancelTimers() {
    _autoAnswerTimer?.cancel();
    _autoAnswerTimer = null;
    _durationTimer?.cancel();
    _durationTimer = null;
    _streamingTimer?.cancel();
    _streamingTimer = null;
    _streamingCommitTimer?.cancel();
    _streamingCommitTimer = null;
    _hangupTimer?.cancel();
    _hangupTimer = null;
    _listenResumeTimer?.cancel();
    _listenResumeTimer = null;
    _dismissTimer?.cancel();
    _dismissTimer = null;
  }

  /// Start incoming call session
  void startIncomingCall({
    required String callId,
    required String phoneNumber,
    required String callerName,
    bool isScreened = false,
    bool autoAnswer = true,
  }) {
    if (_isDisposed) return;
    final settings = _ref.read(assistantSettingsProvider);

    // Avoid clobbering an active conversation with a background screening ping.
    if (state != null && state!.callState == TelecomConstants.stateActive && isScreened) {
      return;
    }

    // Upgrade screened ringing state when InCallService attaches the authoritative callId.
    if (state != null &&
        state!.callState == TelecomConstants.stateRinging &&
        state!.isScreened &&
        state!.phoneNumber == phoneNumber) {
      if (isScreened) return;
      state = state!.copyWith(
        callId: callId,
        callerName: callerName == 'Unknown Caller' ? state!.callerName : callerName,
        isScreened: false,
      );
      _scheduleAutoAnswer(settings, autoAnswer);
      return;
    }

    _cancelTimers();
    _isEndingCall = false;
    _usingNativeLocalPipeline = false;

    state = CallSessionModel(
      callId: callId,
      callerName: callerName,
      phoneNumber: phoneNumber,
      startTime: DateTime.now(),
      callState: TelecomConstants.stateRinging,
      isScreened: isScreened,
      handlingMode: settings.aiMode,
      segments: [],
    );

    // Only auto-answer authoritative InCallService / Simulator sessions (not screening-only).
    if (!isScreened) {
      _scheduleAutoAnswer(settings, autoAnswer);
    }
  }

  void _scheduleAutoAnswer(AssistantSettingsState settings, bool autoAnswer) {
    _autoAnswerTimer?.cancel();
    if (!settings.isEnabled || !autoAnswer) return;

    final delayMs = (settings.autoAnswerDelaySeconds * 1000).round().clamp(500, 10000);
    _autoAnswerTimer = Timer(Duration(milliseconds: delayMs), () {
      if (_isDisposed || state == null) return;
      if (state!.callState == TelecomConstants.stateRinging) {
        answerWithAi();
      }
    });
  }

  /// Answer incoming call via AI
  Future<void> answerWithAi() async {
    if (_isDisposed || state == null) return;

    // Answer native call via Telecom bridge (no-op for simulator IDs)
    await _telecom.answerCall(callId: state!.callId);

    if (_isDisposed || state == null) return;
    if (state!.callState != TelecomConstants.stateActive) {
      onCallConnected();
    }
  }

  /// When call is picked up
  void onCallConnected() {
    if (_isDisposed || state == null) return;
    _autoAnswerTimer?.cancel();

    state = state!.copyWith(
      callState: TelecomConstants.stateActive,
      isAiHandling: true,
      isRecordingAudio: true,
    );

    // Start in-call duration counter
    _durationTimer?.cancel();
    _durationTimer = Timer.periodic(const Duration(seconds: 1), (timer) {
      if (_isDisposed || state == null || state!.callState != TelecomConstants.stateActive) {
        timer.cancel();
        return;
      }
      state = state!.copyWith(durationSeconds: state!.durationSeconds + 1);
    });

    // Deliver AI Greeting via native Kotlin offline pipeline (in Local Mode) or Dart pipeline
    _startConversationPipeline();
  }

  Future<void> _startConversationPipeline() async {
    if (_isDisposed || state == null) return;
    final settings = _ref.read(assistantSettingsProvider);
    final storage = _ref.read(secureStorageServiceProvider);

    if (settings.aiMode == AppConstants.modeLocal) {
      final lang = settings.language;
      final greeting = storage.getGreetingMessage(lang);
      await _telecom.setSimulationMode(settings.simulationMode);
      final startedNative = await _telecom.startLocalCallPipeline(
        callId: state!.callId,
        callerName: state!.callerName,
        language: lang,
        ownerName: settings.ownerName,
        greeting: greeting,
      );
      if (_isDisposed || state == null) return;
      if (startedNative) {
        _usingNativeLocalPipeline = true;
        return;
      }
    }

    _usingNativeLocalPipeline = false;
    await _speakAiGreeting();
  }

  Future<void> _speakAiGreeting() async {
    if (_isDisposed || state == null) return;
    final settings = _ref.read(assistantSettingsProvider);
    final storage = _ref.read(secureStorageServiceProvider);

    final lang = settings.language;
    final greeting = storage.getGreetingMessage(lang);

    _addSegment(speaker: 'ai', text: greeting, language: lang);

    state = state!.copyWith(isAiThinking: false, isAiSpeaking: true);

    // Speak aloud using TTS (awaits completion before opening mic)
    await _tts.speak(greeting, lang);

    if (_isDisposed || state == null || state!.callState != TelecomConstants.stateActive) {
      return;
    }

    state = state!.copyWith(isAiSpeaking: false);

    // After greeting completes, listen for caller's reply
    startListeningToCaller();
  }

  /// Start recording/listening to caller's microphone speech
  void startListeningToCaller() {
    if (_isDisposed || state == null || state!.callState != TelecomConstants.stateActive) return;

    _streamingTimer?.cancel();
    _streamingCommitTimer?.cancel();
    state = state!.copyWith(
      isListeningToCaller: true,
      currentSpokenWords: '',
      isAiThinking: false,
      isAiSpeaking: false,
    );

    final settings = _ref.read(assistantSettingsProvider);

    _speech.startListening(
      languageCode: settings.language,
      onResult: (words, isFinal) {
        if (_isDisposed || state == null || state!.callState != TelecomConstants.stateActive) {
          return;
        }
        state = state!.copyWith(currentSpokenWords: words);

        if (isFinal && words.trim().isNotEmpty) {
          _speech.stopListening();
          state = state!.copyWith(isListeningToCaller: false, currentSpokenWords: '');
          _processCallerSpeech(words.trim());
        }
      },
    );
  }

  /// Manually commit collected words if speech recognition ends
  void stopListeningAndCommit() {
    if (_isDisposed || state == null) return;
    _speech.stopListening();
    final words = state!.currentSpokenWords.trim();
    state = state!.copyWith(isListeningToCaller: false, currentSpokenWords: '');
    if (words.isNotEmpty) {
      _processCallerSpeech(words);
    }
  }

  /// Toggle caller microphone input
  Future<void> toggleCallerMic() async {
    if (_isDisposed || state == null) return;
    if (_usingNativeLocalPipeline) {
      if (state!.isListeningToCaller) {
        await _telecom.stopLocalListening();
        final words = state!.currentSpokenWords.trim();
        if (!_isDisposed && state != null) {
          state = state!.copyWith(isListeningToCaller: false, currentSpokenWords: '');
        }
        if (words.isNotEmpty) {
          await _telecom.submitSimulatedCallerSpeech(words);
        }
      } else {
        await _telecom.startLocalListening();
      }
      return;
    }

    if (state!.isListeningToCaller) {
      stopListeningAndCommit();
    } else {
      startListeningToCaller();
    }
  }

  /// Process caller's speech through AI service
  Future<void> _processCallerSpeech(String speech) async {
    if (_isDisposed || state == null || state!.callState != TelecomConstants.stateActive) {
      return;
    }

    final settings = _ref.read(assistantSettingsProvider);
    final ai = _ref.read(geminiAiServiceProvider);
    final useCloud = settings.aiMode == AppConstants.modeCloud;

    // Add caller's segment to transcript
    _addSegment(speaker: 'caller', text: speech, language: settings.language);

    state = state!.copyWith(
      isAiThinking: true,
      isListeningToCaller: false,
      currentSpokenWords: '',
    );

    final history = state!.segments.map((s) => {'speaker': s.speaker, 'text': s.text}).toList();

    // Call Gemini AI or Local Engine strictly respecting aiMode
    final response = await ai.generateCallTurn(
      userSpeech: speech,
      history: history,
      ownerName: settings.ownerName,
      preferredLanguage: settings.language,
      useCloud: useCloud,
    );

    if (_isDisposed || state == null || state!.callState != TelecomConstants.stateActive) {
      return;
    }

    _addSegment(
      speaker: 'ai',
      text: response.text,
      language: response.detectedLanguage,
    );

    state = state!.copyWith(isAiThinking: false, isAiSpeaking: true);

    // Speak response (awaits completion)
    await _tts.speak(response.text, response.detectedLanguage);

    if (_isDisposed || state == null || state!.callState != TelecomConstants.stateActive) {
      return;
    }

    state = state!.copyWith(isAiSpeaking: false);

    if (response.shouldHangup) {
      _hangupTimer?.cancel();
      _hangupTimer = Timer(const Duration(seconds: 2), () {
        if (!_isDisposed && state != null) {
          endCurrentCall();
        }
      });
    } else {
      _listenResumeTimer?.cancel();
      _listenResumeTimer = Timer(const Duration(milliseconds: 500), () {
        if (!_isDisposed && state != null && state!.callState == TelecomConstants.stateActive) {
          startListeningToCaller();
        }
      });
    }
  }

  /// Inject caller speech with real-time word-by-word streaming into chat
  void simulateCallerSpeech(String speech, {bool streamWords = true}) {
    if (_isDisposed || state == null || state!.callState != TelecomConstants.stateActive) return;
    _speech.stopListening();
    _streamingTimer?.cancel();
    _streamingCommitTimer?.cancel();

    final text = speech.trim();
    if (text.isEmpty) return;

    if (!streamWords) {
      state = state!.copyWith(isListeningToCaller: false, currentSpokenWords: '');
      if (_usingNativeLocalPipeline) {
        _telecom.submitSimulatedCallerSpeech(text);
      } else {
        _processCallerSpeech(text);
      }
      return;
    }

    // Stream words into currentSpokenWords with human speaking pace
    final words = text.split(RegExp(r'\s+'));
    state = state!.copyWith(
      isListeningToCaller: true,
      currentSpokenWords: '',
      isAiThinking: false,
      isAiSpeaking: false,
    );

    int wordIndex = 0;
    _streamingTimer = Timer.periodic(const Duration(milliseconds: 85), (timer) {
      if (_isDisposed || state == null || state!.callState != TelecomConstants.stateActive) {
        timer.cancel();
        return;
      }

      wordIndex++;
      final currentSubstr = words.take(wordIndex).join(' ');
      state = state!.copyWith(currentSpokenWords: currentSubstr);

      if (wordIndex >= words.length) {
        timer.cancel();
        _streamingCommitTimer = Timer(const Duration(milliseconds: 350), () {
          if (!_isDisposed && state != null && state!.callState == TelecomConstants.stateActive) {
            state = state!.copyWith(isListeningToCaller: false, currentSpokenWords: '');
            if (_usingNativeLocalPipeline) {
              _telecom.submitSimulatedCallerSpeech(text);
            } else {
              _processCallerSpeech(text);
            }
          }
        });
      }
    });
  }

  void _addSegment({required String speaker, required String text, required String language}) {
    if (_isDisposed || state == null) return;
    final segment = TranscriptSegmentItem(
      id: _uuid.v4(),
      speaker: speaker,
      text: text,
      timestamp: DateTime.now(),
      language: language,
    );
    state = state!.copyWith(segments: [...state!.segments, segment]);
  }

  Future<void> toggleMute() async {
    if (_isDisposed || state == null) return;
    final newMute = !state!.isMuted;
    await _telecom.setMute(newMute);
    if (!_isDisposed && state != null) {
      state = state!.copyWith(isMuted: newMute);
    }
  }

  Future<void> toggleSpeaker() async {
    if (_isDisposed || state == null) return;
    final newSpeaker = !state!.isSpeakerOn;
    await _telecom.setSpeakerphone(newSpeaker);
    if (!_isDisposed && state != null) {
      state = state!.copyWith(isSpeakerOn: newSpeaker);
    }
  }

  /// End and persist call session, summaries, and reminders
  Future<void> endCurrentCall() async {
    if (_isDisposed || state == null || _isEndingCall) return;
    _isEndingCall = true;

    _cancelTimers();
    if (_usingNativeLocalPipeline) {
      await _telecom.stopLocalCallPipeline();
      _usingNativeLocalPipeline = false;
    }
    await _speech.stopListening();
    await _tts.stop();

    if (_isDisposed || state == null) {
      _isEndingCall = false;
      return;
    }

    final currentSession = state!;
    final wasAnswered = currentSession.callState == TelecomConstants.stateActive ||
        currentSession.segments.isNotEmpty;

    await _telecom.endCall(callId: currentSession.callId);

    if (_isDisposed || state == null) {
      _isEndingCall = false;
      return;
    }

    state = currentSession.copyWith(callState: TelecomConstants.stateDisconnected);

    // Persist Call Record in SQLite Drift database
    await _persistCallAndSummarize(currentSession, wasAnswered: wasAnswered);

    if (_isDisposed) return;

    // Dismiss session after short delay (tracked so new calls cancel it safely)
    _dismissTimer = Timer(const Duration(milliseconds: 1500), () {
      if (!_isDisposed && state?.callId == currentSession.callId) {
        state = null;
      }
      _isEndingCall = false;
    });
  }

  Future<void> _persistCallAndSummarize(
    CallSessionModel session, {
    required bool wasAnswered,
  }) async {
    final settings = _ref.read(assistantSettingsProvider);
    final ai = _ref.read(geminiAiServiceProvider);
    final useCloud = settings.aiMode == AppConstants.modeCloud;

    final resolvedStatus = wasAnswered
        ? TelecomConstants.statusAnsweredByAi
        : (session.isScreened
            ? TelecomConstants.statusScreened
            : TelecomConstants.statusMissed);

    // Avoid duplicate primary key crashes if the same callId was already persisted.
    final existing = await _db.getCallById(session.callId);
    if (existing != null) return;

    // 1. Insert CallRecord
    final callRecordCompanion = CallRecordsCompanion.insert(
      id: session.callId,
      phoneNumber: session.phoneNumber,
      callerName: session.callerName,
      startTime: session.startTime,
      endTime: Value(DateTime.now()),
      duration: Value(session.durationSeconds),
      handlingMode: Value(session.handlingMode),
      language: Value(settings.language),
      status: Value(resolvedStatus),
    );
    await _db.insertCall(callRecordCompanion);

    // 2. Insert Transcript Segments
    for (final seg in session.segments) {
      await _db.insertTranscriptSegment(
        TranscriptSegmentsCompanion.insert(
          id: seg.id,
          callId: session.callId,
          speaker: seg.speaker,
          textContent: seg.text,
          timestamp: seg.timestamp,
          language: seg.language,
        ),
      );
    }

    if (!wasAnswered) return;

    // 3. Generate and Save AI Summary
    final dbSegments = await _db.getTranscriptForCall(session.callId);
    final summaryResult = await ai.generateSummary(
      callerName: session.callerName,
      phoneNumber: session.phoneNumber,
      durationSeconds: session.durationSeconds,
      segments: dbSegments,
      ownerName: settings.ownerName,
      useCloud: useCloud,
    );

    final summaryCompanion = CallSummariesCompanion.insert(
      id: _uuid.v4(),
      callId: session.callId,
      summary: summaryResult.summary,
      intent: summaryResult.intent,
      priority: Value(summaryResult.priority),
      callbackRequired: Value(summaryResult.callbackRequired),
      callbackTime: Value(summaryResult.callbackTime),
      actionItems: Value(summaryResult.actionItems.join(' | ')),
    );
    await _db.insertOrUpdateSummary(summaryCompanion);

    // 4. If callback required, schedule a reminder
    if (summaryResult.callbackRequired) {
      final reminderTime = DateTime.now().add(const Duration(hours: 2));
      await _db.insertReminder(
        CallbackRemindersCompanion.insert(
          id: _uuid.v4(),
          callId: session.callId,
          callerName: session.callerName,
          phoneNumber: session.phoneNumber,
          reminderTime: reminderTime,
          reminderStatus: const Value('pending'),
          note: Value('Call back regarding ${summaryResult.intent}'),
        ),
      );
    }
  }

  @override
  void dispose() {
    _isDisposed = true;
    _cancelTimers();
    _telecomSub?.cancel();
    _speechStateSub?.cancel();
    super.dispose();
  }
}

final activeCallSessionProvider =
    StateNotifierProvider<CallSessionController, CallSessionModel?>((ref) {
  final telecom = ref.watch(telecomBridgeServiceProvider);
  final tts = ref.watch(ttsServiceProvider);
  final speech = ref.watch(speechServiceProvider);
  final db = ref.watch(databaseProvider);
  return CallSessionController(ref, telecom, tts, speech, db);
});
