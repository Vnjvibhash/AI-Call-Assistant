import 'dart:async';
import 'package:speech_to_text/speech_to_text.dart' as stt;

class SpeechService {
  final stt.SpeechToText _speech = stt.SpeechToText();
  bool _isInitialized = false;
  bool _isListening = false;

  final StreamController<String> _wordsController =
      StreamController<String>.broadcast();
  final StreamController<bool> _listeningStateController =
      StreamController<bool>.broadcast();

  Stream<String> get onSpeechWords => _wordsController.stream;
  Stream<bool> get onListeningStateChanged => _listeningStateController.stream;
  bool get isListening => _isListening;

  void _setListening(bool listening) {
    if (_isListening != listening) {
      _isListening = listening;
      if (!_listeningStateController.isClosed) {
        _listeningStateController.add(listening);
      }
    }
  }

  Future<bool> initialize() async {
    if (_isInitialized) return true;
    try {
      _isInitialized = await _speech.initialize(
        onError: (_) {
          _setListening(false);
        },
        onStatus: (val) {
          if (val == 'done' || val == 'notListening') {
            _setListening(false);
          } else if (val == 'listening') {
            _setListening(true);
          }
        },
      );
      return _isInitialized;
    } catch (_) {
      _isInitialized = false;
      return false;
    }
  }

  Future<bool> startListening({
    required Function(String recognizedWords, bool isFinal) onResult,
    String languageCode = 'en_IN',
  }) async {
    final available = await initialize();
    if (!available) {
      _setListening(false);
      return false;
    }

    _setListening(true);
    try {
      await _speech.listen(
        onResult: (result) {
          final words = result.recognizedWords;
          if (!_wordsController.isClosed) {
            _wordsController.add(words);
          }
          onResult(words, result.finalResult);
        },
        listenOptions: stt.SpeechListenOptions(
          localeId: _getSpeechLocale(languageCode),
          listenFor: const Duration(seconds: 30),
          pauseFor: const Duration(seconds: 3),
          listenMode: stt.ListenMode.dictation,
          partialResults: true,
        ),
      );
      return true;
    } catch (_) {
      _setListening(false);
      return false;
    }
  }

  Future<void> stopListening() async {
    if (_isListening) {
      try {
        await _speech.stop();
      } catch (_) {}
      _setListening(false);
    }
  }

  String _getSpeechLocale(String code) {
    if (code.startsWith('hi')) return 'hi_IN';
    return 'en_IN';
  }

  void dispose() {
    _wordsController.close();
    _listeningStateController.close();
    _speech.stop();
  }
}
