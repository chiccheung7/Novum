import 'dart:async';

import 'package:flutter/services.dart';
import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:novum_mdk_flutter/mdk_bridge.dart';
import 'package:video_player/video_player.dart';

/// Keeps preparation pending so lifecycle tests exercise cancellation and real
/// controller-disposal acknowledgements without claiming native decoder coverage.
class PreparingController extends VideoPlayerController {
  PreparingController(super.uri) : super.networkUrl();

  final preparation = Completer<void>();
  final retirement = Completer<void>();
  bool initializeCalled = false;
  bool disposeCalled = false;

  @override
  Future<void> initialize() {
    initializeCalled = true;
    return preparation.future;
  }

  @override
  Future<void> dispose() async {
    disposeCalled = true;
    await retirement.future;
    await super.dispose();
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const route = 'http://127.0.0.1:8765/opaque-route';
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  setUp(() {
    messenger.setMockMethodCallHandler(MdkBridge.channel, (_) async => null);
  });
  tearDown(() {
    messenger.setMockMethodCallHandler(MdkBridge.channel, null);
    MdkBridge.channel.setMethodCallHandler(null);
  });

  test('native audio sync uses an integer property instead of a boolean', () {
    expect((mdkTvOptions['player'] as Map)['avsync.audio'], '1');
    expect(mdkTvOptions['video.decoders'], ['AMediaCodec', 'FFmpeg']);
  });

  test(
    'native subtitles discover installed Android fonts without downloads',
    () {
      expect(
        mdkTvOptions['global'],
        containsPair('subtitle.fonts.dir', '/system/fonts'),
      );
      expect(mdkTvOptions.containsKey('subtitleFontFile'), isFalse);
    },
  );

  test('the measured TV workaround retains hardware decoding', () {
    expect(mdkOptionsForVideoProfile('copied-mediacodec')['video.decoders'], [
      'AMediaCodec:surface=0:copy=1',
      'FFmpeg',
    ]);
    for (final value in [null, 'default', 'unknown']) {
      expect(mdkOptionsForVideoProfile(value)['video.decoders'], [
        'AMediaCodec',
        'FFmpeg',
      ]);
    }
  });

  test(
    'only the measured TV profile selects legacy Android audio backends',
    () {
      final measured = mdkOptionsForVideoProfile('copied-mediacodec');
      expect(measured['audio.backends'], ['AudioTrack', 'OpenSL']);
      expect((measured['player'] as Map)['avsync.audio'], '1');
      expect(measured['tunnel'], isFalse);
      expect(measured.containsKey('maxWidth'), isFalse);
      expect(measured.containsKey('maxHeight'), isFalse);
      expect(mdkTvOptions.containsKey('audio.backends'), isFalse);
      for (final profile in [null, 'default', 'unknown', 'copied-codec']) {
        final options = mdkOptionsForVideoProfile(profile);
        expect(options.containsKey('audio.backends'), isFalse);
        expect((options['player'] as Map)['avsync.audio'], '1');
      }
    },
  );

  test('only explicit opaque loopback routes reach the decoder', () {
    expect(protectedUri(route).toString(), route);
    for (final value in [
      'https://127.0.0.1:8765/video',
      'http://localhost:8765/video',
      'http://192.168.0.1:8765/video',
      'http://user:secret@127.0.0.1:8765/video',
      'http://127.0.0.1:8765/video?token=secret',
      'http://127.0.0.1:8765/video#fragment',
      'http://127.0.0.1/video',
      'file:///media/movie.mkv',
      null,
      42,
    ]) {
      expect(() => protectedUri(value), throwsFormatException);
    }
  });

  test('invalid subtitle and generation never create a decoder', () async {
    var creates = 0;
    final bridge = MdkBridge(
      createController: (uri) {
        creates++;
        return PreparingController(uri);
      },
    );
    addTearDown(bridge.dispose);
    for (final generation in [null, 0, -1, 1.5, '1']) {
      await expectLater(
        bridge.handle(
          MethodCall('load', {'generation': generation, 'uri': route}),
        ),
        throwsFormatException,
      );
    }
    await expectLater(
      bridge.handle(
        const MethodCall('load', {
          'generation': 1,
          'uri': route,
          'subtitles': [
            {'uri': 'https://example.invalid/private-subtitle'},
          ],
        }),
      ),
      throwsFormatException,
    );
    expect(creates, 0);
  });

  test('empty buffered ranges remain unknown', () {
    final bridge = MdkBridge();
    addTearDown(bridge.dispose);
    expect(bridge.snapshot()['bufferedPositionMs'], isNull);
    expect(bridge.snapshot()['decoderName'], isNull);
    expect(bridge.snapshot()['droppedFrames'], isNull);
  });

  testWidgets('4K platform view is laid out at viewport size without scaling', (
    tester,
  ) async {
    const surface = Key('native-video-surface');
    await tester.pumpWidget(
      const Directionality(
        textDirection: TextDirection.ltr,
        child: Center(
          child: SizedBox(
            width: 640,
            height: 360,
            child: MdkVideoViewport(
              sourceSize: Size(3840, 2160),
              aspect: 'fit',
              child: SizedBox.expand(key: surface),
            ),
          ),
        ),
      ),
    );
    expect(tester.getSize(find.byKey(surface)), const Size(640, 360));
    expect(find.byType(FittedBox), findsNothing);
    expect(find.byType(Transform), findsNothing);
  });

  testWidgets('forced ratios size and center the native view in the viewport', (
    tester,
  ) async {
    const surface = Key('native-video-surface');
    const viewport = Key('video-viewport');
    for (final aspect in ['4:3', '16:9', 'fill']) {
      await tester.pumpWidget(
        Directionality(
          textDirection: TextDirection.ltr,
          child: Center(
            child: SizedBox(
              key: viewport,
              width: 640,
              height: 360,
              child: MdkVideoViewport(
                sourceSize: const Size(3840, 2160),
                aspect: aspect,
                child: const SizedBox.expand(key: surface),
              ),
            ),
          ),
        ),
      );
      expect(
        tester.getSize(find.byKey(surface)),
        aspect == '4:3' ? const Size(480, 360) : const Size(640, 360),
      );
      expect(
        tester.getCenter(find.byKey(surface)),
        tester.getCenter(find.byKey(viewport)),
      );
    }
  });

  testWidgets('contain and cover use real bounds for a wide 4K frame', (
    tester,
  ) async {
    const surface = Key('native-video-surface');
    const viewport = Key('video-viewport');
    for (final aspect in ['fit', 'zoom', 'fill']) {
      await tester.pumpWidget(
        Directionality(
          textDirection: TextDirection.ltr,
          child: Center(
            child: SizedBox(
              key: viewport,
              width: 640,
              height: 360,
              child: MdkVideoViewport(
                sourceSize: const Size(3840, 1600),
                aspect: aspect,
                child: const SizedBox.expand(key: surface),
              ),
            ),
          ),
        ),
      );
      final size = tester.getSize(find.byKey(surface));
      expect(size.width, closeTo(aspect == 'zoom' ? 864 : 640, 0.001));
      expect(size.height, closeTo(aspect == 'fit' ? 640 / 2.4 : 360, 0.001));
      expect(
        tester.getCenter(find.byKey(surface)),
        tester.getCenter(find.byKey(viewport)),
      );
      expect(tester.getSize(find.byKey(viewport)), const Size(640, 360));
      expect(find.byType(ClipRect), findsOneWidget);
      expect(find.byType(FittedBox), findsNothing);
      expect(find.byType(Transform), findsNothing);
    }
  });

  test(
    'stale load and stop cannot replace or cancel a newer attempt',
    () async {
      final controllers = <PreparingController>[];
      final bridge = MdkBridge(
        createController: (uri) {
          final current = PreparingController(uri);
          controllers.add(current);
          return current;
        },
      );
      addTearDown(bridge.dispose);
      final pending = bridge.handle(
        const MethodCall('load', {'generation': 2, 'uri': route}),
      );
      await Future<void>.delayed(Duration.zero);
      final current = controllers.single;
      expect(current.initializeCalled, isTrue);
      expect(
        await bridge.handle(
          const MethodCall('load', {'generation': 1, 'uri': route}),
        ),
        {'ignored': true},
      );
      expect(await bridge.handle(const MethodCall('stop', {'generation': 1})), {
        'ignored': true,
      });
      expect(controllers, hasLength(1));
      expect(current.disposeCalled, isFalse);
      final dispose = bridge.handle(const MethodCall('dispose', {}));
      await Future<void>.delayed(Duration.zero);
      expect(current.disposeCalled, isTrue);
      current.retirement.complete();
      await dispose;
      expect(await pending, {'ignored': true});
    },
  );

  test('dispose cancels preparation and awaits native retirement despite generation', () async {
    late PreparingController current;
    final bridge = MdkBridge(
      createController: (uri) => current = PreparingController(uri),
    );
    addTearDown(bridge.dispose);
    final pending = bridge.handle(
      const MethodCall('load', {'generation': 1, 'uri': route}),
    );
    await Future<void>.delayed(Duration.zero);
    var acknowledged = false;
    final dispose = bridge
        .handle(const MethodCall('dispose', {'generation': 999}))
        .then((value) {
          acknowledged = true;
          return value;
        });
    await Future<void>.delayed(Duration.zero);
    expect(current.disposeCalled, isTrue);
    expect(acknowledged, isFalse);
    expect(bridge.controller, isNull);
    expect(await pending, {'ignored': true});
    current.retirement.complete();
    expect(await dispose, {'ok': true});
    expect(acknowledged, isTrue);
    expect(
      await bridge.handle(
        const MethodCall('load', {'generation': 2, 'uri': route}),
      ),
      {'ignored': true},
    );
  });

  testWidgets('retired module stops snapshots and its host handler', (
    tester,
  ) async {
    final calls = <String>[];
    messenger.setMockMethodCallHandler(MdkBridge.channel, (call) async {
      calls.add(call.method);
      return null;
    });
    final bridge = MdkBridge();
    bridge.attach();
    await tester.pump(const Duration(milliseconds: 500));
    expect(calls, containsAll(['ready', 'snapshot']));
    await bridge.handle(const MethodCall('dispose', {'generation': 80}));
    final count = calls.length;
    await tester.pump(const Duration(seconds: 2));
    expect(calls, hasLength(count));
    final response = Completer<ByteData?>();
    messenger.handlePlatformMessage(
      MdkBridge.channel.name,
      const StandardMethodCodec().encodeMethodCall(
        const MethodCall('initialize'),
      ),
      response.complete,
    );
    expect(await response.future, isNull);
    bridge.dispose();
  });
}
