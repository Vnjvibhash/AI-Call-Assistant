import 'package:flutter_tts/flutter_tts.dart';

abstract class TextToSpeechService {
  Future<void> speak(String text, String language);
  Future<void> stop();
}

class FlutterTextToSpeechService implements TextToSpeechService {
  final FlutterTts _flutterTts = FlutterTts();
  Future<void>? _initFuture;
  double _speechRate = 0.5;
  double _pitch = 1.0;
  final double _volume = 1.0;

  FlutterTextToSpeechService() {
    _ensureInitialized();
  }

  Future<void> _ensureInitialized() {
    return _initFuture ??= _initTts();
  }

  Future<void> _initTts() async {
    try {
      await _flutterTts.awaitSpeakCompletion(true);
      await _flutterTts.setVolume(_volume);
      await _flutterTts.setSpeechRate(_speechRate);
      await _flutterTts.setPitch(_pitch);

      // On iOS, ensure audio category supports play and record
      await _flutterTts.setIosAudioCategory(
        IosTextToSpeechAudioCategory.playAndRecord,
        [
          IosTextToSpeechAudioCategoryOptions.allowBluetooth,
          IosTextToSpeechAudioCategoryOptions.defaultToSpeaker,
        ],
      );
    } catch (_) {
      // Ignored for platform variances (e.g. desktop/tests)
    }
  }

  Future<void> setRate(double rate) async {
    _speechRate = rate;
    await _flutterTts.setSpeechRate(rate);
  }

  Future<void> setPitch(double pitch) async {
    _pitch = pitch;
    await _flutterTts.setPitch(pitch);
  }

  @override
  Future<void> speak(String text, String language) async {
    await _ensureInitialized();
    try {
      final langTag = _mapLanguageToLocale(language);
      await _flutterTts.setLanguage(langTag);
      await _flutterTts
          .speak(text)
          .timeout(const Duration(seconds: 25), onTimeout: () => 0);
    } catch (_) {
      // Safe fallback
    }
  }

  @override
  Future<void> stop() async {
    try {
      await _flutterTts.stop();
    } catch (_) {
      // Safe fallback
    }
  }

  String _mapLanguageToLocale(String language) {
    switch (language.toLowerCase()) {
      case 'hi':
      case 'hindi':
        return 'hi-IN';
      case 'hinglish':
        return 'hi-IN'; // Indian locale handles Hinglish phonetics best
      case 'en':
      case 'english':
      default:
        return 'en-IN'; // Indian English accent for natural conversation
    }
  }
}
