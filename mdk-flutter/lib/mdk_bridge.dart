import 'dart:async';

import 'package:flutter/services.dart';
import 'package:flutter/widgets.dart';
import 'package:fvp/fvp.dart' as fvp;
import 'package:fvp/mdk.dart' as mdk;
import 'package:video_player/video_player.dart';

/// The real Dart/FVP plugin manages MDK. Its included key is never extracted.
void startMdkModule() {
  WidgetsFlutterBinding.ensureInitialized();
  fvp.registerWith(options: mdkTvOptions);
  final bridge = MdkBridge();
  runApp(MdkVideoRoot(bridge: bridge));
  bridge.attach();
}

/// FVP forwards player property strings directly to the native MDK API.
/// MDK 0.40.1 parses avsync.audio as an integer: "true" aborts the process
/// with std::invalid_argument instead of returning a catchable Dart error.
const mdkTvOptions = <String, Object>{
  'platforms': <String>['android'],
  'video.decoders': <String>['AMediaCodec', 'FFmpeg'],
  // MDK's SurfaceView renderer retains ASS/bitmap subtitle composition.
  'tunnel': false,
  'global': <String, Object>{
    'logLevel': 'Off',
    // Native libass does not use Android's Java font fallback. Discover the
    // device's installed CJK fonts instead of downloading a fallback font.
    'subtitle.fonts.dir': '/system/fonts',
  },
  'player': <String, String>{'avsync.audio': '1'},
};

Map<String, Object> mdkOptionsForVideoProfile(Object? profile) => {
  ...mdkTvOptions,
  if (profile == 'copied-mediacodec')
    'video.decoders': <String>['AMediaCodec:surface=0:copy=1', 'FFmpeg'],
  // This measured TV profile bypasses the AAudio backend that disconnected.
  // The pinned FVP adapter forwards this list through MDK setAudioBackends().
  if (profile == 'copied-mediacodec')
    'audio.backends': <String>['AudioTrack', 'OpenSL'],
};

Uri protectedUri(Object? value) {
  final uri = Uri.tryParse(value is String ? value : '');
  if (uri == null ||
      uri.scheme != 'http' ||
      uri.host != '127.0.0.1' ||
      !uri.hasPort ||
      uri.port <= 0 ||
      uri.userInfo.isNotEmpty ||
      uri.hasQuery ||
      uri.hasFragment ||
      uri.path.isEmpty) {
    throw const FormatException('An opaque local media route is required');
  }
  return uri;
}

class MdkBridge extends ChangeNotifier {
  MdkBridge({VideoPlayerController Function(Uri)? createController})
    : _createController = createController ?? _networkController;

  final VideoPlayerController Function(Uri) _createController;
  static VideoPlayerController _networkController(Uri uri) =>
      VideoPlayerController.networkUrl(
        uri,
        viewType: VideoViewType.platformView,
        videoPlayerOptions: VideoPlayerOptions(
          mixWithOthers: true,
          preventsDisplaySleepDuringVideoPlayback: false,
        ),
      );

  static const channel = MethodChannel('com.novum.tv/mdk');
  static const capabilities = <String, bool>{
    'audioDelay': false,
    'subtitleDelay': true,
    'subtitleStyle': false,
    'highQuality': false,
    'aspect': true,
    'passthrough': false,
  };
  VideoPlayerController? controller;
  fvp.FvpCreateCancellation? _creation;
  Timer? _timer;
  int _generation = 0, _loadToken = 0, _position = 0, _subtitleDelay = 0;
  double _speed = 1, _volume = 1;
  bool _play = false, _sending = false, _disposed = false;
  bool _surfaceReady = false;
  String aspect = 'fit';
  String? _textChoice;
  String? _externalSource;
  int? _audioChoice;
  Map<String, String>? _error;
  List<Map<String, Object?>> _external = const [];
  List<mdk.SubtitleStreamInfo> _embedded = const [];
  Future<void> _retirement = Future.value();

  void attach() {
    if (_disposed) return;
    channel.setMethodCallHandler(handle);
    _timer = Timer.periodic(const Duration(milliseconds: 500), (_) => _emit());
    unawaited(
      channel
          .invokeMethod<void>('ready', {'protocol': 1})
          .catchError((Object _) {}),
    );
  }

  Future<Object?> handle(MethodCall call) async {
    final args = Map<String, Object?>.from(call.arguments as Map? ?? const {});
    if (_disposed) {
      if (call.method == 'dispose') await _retirement;
      return {'ignored': true};
    }
    if (call.method == 'initialize') {
      final options = mdkOptionsForVideoProfile(args['videoProfile']);
      if (args['diagnostics'] == true) {
        // The Android host permits this only in the isolated debug test APK.
        // These fixed profiles isolate driver failures using synthetic media.
        final profile = args['diagnosticProfile'];
        fvp.registerWith(
          options: {
            ...options,
            if (profile == 'surface-texture')
              'video.decoders': <String>['AMediaCodec:image=0', 'FFmpeg'],
            if (profile == 'synchronous-codec')
              'video.decoders': <String>['AMediaCodec:async=0', 'FFmpeg'],
            if (profile == 'ffmpeg-mediacodec')
              'video.decoders': <String>['MediaCodec', 'FFmpeg'],
            if (profile == 'copied-codec')
              'video.decoders': <String>[
                'AMediaCodec:surface=0:copy=1',
                'FFmpeg',
              ],
            if (profile == 'shared-context')
              'video.decoders': <String>[
                'AMediaCodec:image=0:glcontext=1:lazy_tex=0',
                'FFmpeg',
              ],
            if (profile == 'direct-surface') 'tunnel': true,
            if (profile == 'software') 'video.decoders': <String>['FFmpeg'],
          },
        );
        // registerWith schedules SDK setup, including its default log handler.
        await Future<void>.delayed(Duration.zero);
        mdk.setLogHandler((level, message) {
          debugPrint('MDK fixture [$level] $message');
        });
        mdk.setGlobalOption('logLevel', 'Debug');
        if (profile == 'legacy-yuv') {
          mdk.setGlobalOption('gl.yuv_sampler', 0);
        }
      } else {
        fvp.registerWith(options: options);
        await Future<void>.delayed(Duration.zero);
      }
      return {'protocol': 1, 'capabilities': capabilities};
    }
    if (call.method == 'load') return _load(args);
    if (call.method != 'dispose' && args['generation'] != _generation) {
      return {'ignored': true};
    }
    final current = controller;
    final ready = current?.value.isInitialized == true && _surfaceReady;
    switch (call.method) {
      case 'play':
        _play = args['value'] == true;
        if (ready) {
          if (_play) {
            await current!.play();
          } else {
            await current!.pause();
          }
        }
      case 'seek':
        _position = _ms(args['positionMs']);
        if (ready) await current!.seekTo(Duration(milliseconds: _position));
      case 'speed':
        _speed = (args['value'] as num? ?? 1).toDouble().clamp(0.25, 4);
        if (ready) await current!.setPlaybackSpeed(_speed);
      case 'volume':
        _volume = (args['value'] as num? ?? 1).toDouble().clamp(0, 1);
        if (ready) await current!.setVolume(_volume);
      case 'track':
        if (ready) {
          _selectTrack(
            current!,
            (args['type'] as num?)?.toInt(),
            args['id'] as String?,
          );
        }
      case 'audioDelay':
        throw PlatformException(
          code: 'unsupported',
          message: 'MDK audio delay is unavailable',
        );
      case 'subtitleDelay':
        _subtitleDelay = (args['ms'] as num? ?? 0).toInt().clamp(
          -300000,
          300000,
        );
        if (ready) {
          current!.setProperty(
            'subtitle.delay',
            (_subtitleDelay / 1000).toString(),
          );
        }
      case 'subtitleStyle':
        throw PlatformException(
          code: 'unsupported',
          message: 'MDK subtitle style is not enabled',
        );
      case 'aspect':
        final value = args['mode'];
        aspect = const ['fit', 'fill', 'zoom', '16:9', '4:3'].contains(value)
            ? value as String
            : 'fit';
        notifyListeners();
      case 'stop':
      case 'dispose':
        ++_loadToken;
        _play = false;
        if (call.method == 'dispose') {
          _disposed = true;
          _timer?.cancel();
          _timer = null;
          channel.setMethodCallHandler(null);
        }
        await _retire();
      default:
        throw MissingPluginException('Unknown MDK bridge command');
    }
    await _emit();
    return {'ok': true};
  }

  Future<Object?> _load(Map<String, Object?> args) async {
    final generation = args['generation'];
    if (generation is! int || generation <= 0) {
      throw const FormatException('A positive media generation is required');
    }
    if (generation <= _generation) return {'ignored': true};
    final uri = protectedUri(args['uri']);
    final external = (args['subtitles'] as List? ?? const [])
        .map((raw) {
          final item = Map<String, Object?>.from(raw as Map);
          protectedUri(item['uri']);
          return item;
        })
        .toList(growable: false);
    final token = ++_loadToken;
    _generation = generation;
    _error = null;
    _position = _ms(args['positionMs']);
    _play = args['play'] == true;
    _external = external;
    _embedded = const [];
    _textChoice = null;
    _externalSource = null;
    _audioChoice = null;
    await _retire();
    if (token != _loadToken) return {'ignored': true};
    final current = _createController(uri);
    final creation = fvp.FvpCreateCancellation();
    controller = current;
    _creation = creation;
    current.addListener(() {
      if (token != _loadToken || controller != current) return;
      if (current.value.hasError && !creation.isCancelled) {
        _error = const {
          'code': 'MDK_PLAYBACK_FAILED',
          'message': 'MDK playback failed',
        };
      }
      notifyListeners();
    });
    notifyListeners();
    await _emit();
    try {
      await creation.run(current.initialize);
      if (token != _loadToken || controller != current) {
        return {'ignored': true};
      }
      // Preparation precedes platform-view creation. A prepared codec alone
      // does not establish that its Android video surface is bound.
      notifyListeners();
      final bound = await current.waitForAndroidSurface();
      if (token != _loadToken || controller != current) {
        return {'ignored': true};
      }
      if (!bound) {
        throw PlatformException(code: 'surface_unavailable');
      }
      _surfaceReady = true;
      await current.setPlaybackSpeed(_speed);
      await current.setVolume(_volume);
      current.setBufferRange(min: 1000, max: 15000);
      current.setProperty('subtitle.delay', (_subtitleDelay / 1000).toString());
      final info = current.getMediaInfo();
      _embedded = List.of(info?.subtitle ?? const <mdk.SubtitleStreamInfo>[]);
      if (info?.audio?.isNotEmpty == true) {
        final active = current.getActiveAudioTracks();
        _audioChoice = active?.firstOrNull ?? 0;
        // Re-selecting the already active default track flushes every decoder.
        // Preserve the native default until the host restores a user choice.
        if (active == null || active.isEmpty) current.setAudioTracks([0]);
      }
      if (args['subtitlesEnabled'] != false) {
        if (external.isNotEmpty) {
          _selectTrack(current, 3, _externalId(0));
        } else if (_embedded.isNotEmpty) {
          _selectTrack(current, 3, '0');
        }
      } else {
        current.setSubtitleTracks([]);
      }
      if (_position > 0) {
        await current.seekTo(Duration(milliseconds: _position));
      }
      if (token != _loadToken || controller != current) {
        return {'ignored': true};
      }
      if (_play) {
        await current.play();
      } else {
        await current.pause();
      }
      notifyListeners();
      await _emit();
      return {'ok': true};
    } on fvp.FvpCreateCancelledException {
      return {'ignored': true};
    } catch (_) {
      if (token != _loadToken || controller != current) {
        return {'ignored': true};
      }
      _error = const {
        'code': 'MDK_LOAD_FAILED',
        'message': 'MDK could not load this media',
      };
      await _emit();
      return {'ok': false};
    }
  }

  String _externalId(int index) =>
      'external:${_external[index]['id'] ?? index}';
  void _selectTrack(VideoPlayerController current, int? type, String? id) {
    if (type == 1) {
      final index = int.tryParse(id ?? '');
      if (index != null &&
          index >= 0 &&
          index < (current.getMediaInfo()?.audio?.length ?? 0)) {
        final active = current.getActiveAudioTracks();
        if (active == null || active.length != 1 || active.single != index) {
          current.setAudioTracks([index]);
        }
        _audioChoice = index;
      }
    } else if (type == 3) {
      if (id == null || id == 'off') {
        if (current.getActiveSubtitleTracks()?.isEmpty != true) {
          current.setSubtitleTracks([]);
        }
        _textChoice = null;
        return;
      }
      for (var i = 0; i < _external.length; i++) {
        if (id == _externalId(i)) {
          final uri = protectedUri(_external[i]['uri']).toString();
          final changed = _externalSource != uri;
          if (changed) {
            current.setExternalSubtitle(uri);
            _externalSource = uri;
          }
          final active = current.getActiveSubtitleTracks();
          if (changed ||
              active == null ||
              active.length != 1 ||
              active.single != 0) {
            current.setSubtitleTracks([0]);
          }
          _textChoice = id;
          return;
        }
      }
      final index = int.tryParse(id);
      if (index != null && index >= 0 && index < _embedded.length) {
        final changed = _externalSource != null;
        if (changed) {
          current.setExternalSubtitle('');
          _externalSource = null;
        }
        final active = current.getActiveSubtitleTracks();
        if (changed ||
            active == null ||
            active.length != 1 ||
            active.single != index) {
          current.setSubtitleTracks([index]);
        }
        _textChoice = id;
      }
    }
  }

  Future<void> _retire() async {
    final old = controller;
    _creation?.cancel();
    _creation = null;
    controller = null;
    _surfaceReady = false;
    notifyListeners();
    final previous = _retirement;
    _retirement = () async {
      await previous;
      if (old != null) await old.dispose();
    }();
    await _retirement;
  }

  Future<void> _emit() async {
    if (_sending || _disposed) return;
    _sending = true;
    try {
      await channel.invokeMethod<void>('snapshot', snapshot());
    } on MissingPluginException {
      /* Host already retired. */
    } on PlatformException {
      /* Never expose raw native errors/URIs. */
    } finally {
      _sending = false;
    }
  }

  Map<String, Object?> snapshot() {
    final current = controller;
    final value = current?.value;
    final ready = value?.isInitialized == true && _surfaceReady;
    final info = ready ? current!.getMediaInfo() : null;
    final video = info?.video?.firstOrNull;
    final fps = video?.codec.frameRate;
    final tracks = <Map<String, Object?>>[];
    final audios = info?.audio ?? const <mdk.AudioStreamInfo>[];
    for (var i = 0; i < audios.length; i++) {
      final track = audios[i];
      tracks.add({
        'id': '$i',
        'type': 1,
        'label': track.metadata['title'],
        'language': track.metadata['language'],
        'channels': track.codec.channels,
        'mimeType': _audioMime(track.codec.codec),
        'selected': _audioChoice == i,
      });
    }
    for (var i = 0; i < _embedded.length; i++) {
      final track = _embedded[i];
      tracks.add({
        'id': '$i',
        'type': 3,
        'label': track.metadata['title'],
        'language': track.metadata['language'],
        'mimeType': _subtitleMime(track.codec.codec),
        'selected': _textChoice == '$i',
      });
    }
    for (var i = 0; i < _external.length; i++) {
      final track = _external[i];
      tracks.add({
        'id': _externalId(i),
        'type': 3,
        'label': track['label'],
        'language': track['language'],
        'mimeType': track['mimeType'] ?? 'application/x-subrip',
        'selected': _textChoice == _externalId(i),
      });
    }
    int? buffered;
    for (final range in value?.buffered ?? const <DurationRange>[]) {
      if (buffered == null || range.end.inMilliseconds > buffered) {
        buffered = range.end.inMilliseconds;
      }
    }
    return {
      'generation': _generation,
      'state': _error != null || current == null
          ? 'idle'
          : !ready || value!.isBuffering
          ? 'buffering'
          : value.isCompleted
          ? 'ended'
          : 'ready',
      'positionMs': ready ? value!.position.inMilliseconds : _position,
      'durationMs': ready ? value!.duration.inMilliseconds : 0,
      'bufferedPositionMs': buffered,
      'width': video?.codec.width ?? value?.size.width.toInt() ?? 0,
      'height': video?.codec.height ?? value?.size.height.toInt() ?? 0,
      'sourceFps': fps != null && fps.isFinite && fps > 0 ? fps : null,
      'videoCodec': video?.codec.codec,
      // Decoder priority is not evidence of the measured active decoder.
      'decoderName': null, 'decoderMode': null, 'droppedFrames': null,
      'decoderDroppedFrames': null, 'renderedFrames': null,
      'videoOutput': ready ? 'SurfaceView' : null,
      'tracks': tracks, 'error': _error, 'capabilities': capabilities,
    };
  }

  @override
  void dispose() {
    _timer?.cancel();
    _timer = null;
    super.dispose();
  }

  static int _ms(Object? value) =>
      (value as num? ?? 0).toInt().clamp(0, 0x7fffffffffffffff);
  static String _audioMime(String codec) => switch (codec) {
    'aac' => 'audio/mp4a-latm',
    'ac3' => 'audio/ac3',
    'eac3' => 'audio/eac3',
    'dts' => 'audio/vnd.dts',
    'truehd' => 'audio/true-hd',
    'flac' => 'audio/flac',
    'opus' => 'audio/opus',
    'vorbis' => 'audio/vorbis',
    'mp3' => 'audio/mpeg',
    _ => 'audio/unknown',
  };
  static String _subtitleMime(String codec) => switch (codec) {
    'ass' || 'ssa' => 'text/x-ssa',
    'subrip' || 'srt' => 'application/x-subrip',
    'webvtt' => 'text/vtt',
    'hdmv_pgs_subtitle' => 'application/pgs',
    'dvd_subtitle' => 'application/vobsub',
    _ => 'text/plain',
  };
}

class MdkVideoRoot extends StatelessWidget {
  const MdkVideoRoot({super.key, required this.bridge});
  final MdkBridge bridge;
  @override
  Widget build(BuildContext context) => Directionality(
    textDirection: TextDirection.ltr,
    child: ExcludeFocus(
      child: ColoredBox(
        color: const Color(0xff000000),
        child: ListenableBuilder(
          listenable: bridge,
          builder: (context, _) {
            final current = bridge.controller;
            if (current == null || !current.value.isInitialized) {
              return const SizedBox.expand();
            }
            final size = current.value.size;
            if (size.width <= 0 || size.height <= 0) {
              return const SizedBox.expand();
            }
            return MdkVideoViewport(
              sourceSize: size,
              aspect: bridge.aspect,
              child: VideoPlayer(current, key: ValueKey(current)),
            );
          },
        ),
      ),
    ),
  );
}

/// Gives the Android platform view its actual on-screen layout dimensions.
///
/// A FittedBox around a source-sized SurfaceView scales Flutter's layer, while
/// the native surface can retain its unscaled size. Keep the native view in
/// viewport coordinates instead; its full-resolution buffer is managed by FVP.
class MdkVideoViewport extends StatelessWidget {
  const MdkVideoViewport({
    super.key,
    required this.sourceSize,
    required this.aspect,
    required this.child,
  });

  final Size sourceSize;
  final String aspect;
  final Widget child;

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, constraints) {
      final viewport = constraints.biggest;
      if (!viewport.isFinite ||
          viewport.isEmpty ||
          !sourceSize.isFinite ||
          sourceSize.isEmpty) {
        return const SizedBox.shrink();
      }
      final ratio = switch (aspect) {
        '16:9' => 16 / 9,
        '4:3' => 4 / 3,
        _ => sourceSize.aspectRatio,
      };
      final fitWidth = aspect == 'zoom'
          ? ratio < viewport.aspectRatio
          : ratio > viewport.aspectRatio;
      final display = aspect == 'fill'
          ? viewport
          : fitWidth
          ? Size(viewport.width, viewport.width / ratio)
          : Size(viewport.height * ratio, viewport.height);
      return ClipRect(
        child: SizedBox.expand(
          child: OverflowBox(
            alignment: Alignment.center,
            minWidth: display.width,
            maxWidth: display.width,
            minHeight: display.height,
            maxHeight: display.height,
            child: child,
          ),
        ),
      );
    },
  );
}
