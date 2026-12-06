import 'dart:async';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
// This regression exercises the exact pinned adapter patched by the build.
// ignore: implementation_imports
import 'package:fvp/src/fvp_method_channel.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  const channel = MethodChannel('fvp');

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('surface readiness waits for its token acknowledgement', () async {
    final acknowledgement = Completer<bool>();
    MethodCall? received;
    messenger.setMockMethodCallHandler(channel, (call) async {
      received = call;
      return acknowledgement.future;
    });
    var completed = false;
    final ready = MethodChannelFvp()
        .awaitPlatformSurface(910, const Duration(seconds: 8))
        .then((value) {
          completed = true;
          return value;
        });
    await Future<void>.delayed(Duration.zero);
    expect(received?.method, 'AwaitPlatformSurface');
    expect(received?.arguments, {'token': 910, 'timeoutMs': 8000});
    expect(completed, isFalse);
    acknowledgement.complete(true);
    expect(await ready, isTrue);
  });

  test('only an explicit native true is ready', () async {
    for (final acknowledgement in [true, false, null]) {
      messenger.setMockMethodCallHandler(channel, (_) async => acknowledgement);
      expect(
        await MethodChannelFvp().awaitPlatformSurface(
          911,
          const Duration(seconds: 8),
        ),
        acknowledgement == true,
      );
    }
  });

  test('surface timeout is bounded before forwarding to Android', () async {
    final calls = <MethodCall>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return false;
    });
    for (final duration in [
      const Duration(seconds: -1),
      Duration.zero,
      const Duration(milliseconds: 700),
      const Duration(minutes: 1),
    ]) {
      expect(
        await MethodChannelFvp().awaitPlatformSurface(914, duration),
        isFalse,
      );
    }
    expect(calls.map((call) => (call.arguments as Map)['timeoutMs']), [
      1,
      1,
      700,
      15000,
    ]);
  });

  test('overlapping readiness requests preserve independent tokens', () async {
    final acknowledgements = <int, Completer<bool>>{};
    messenger.setMockMethodCallHandler(channel, (call) async {
      final token = (call.arguments as Map)['token'] as int;
      return (acknowledgements[token] = Completer<bool>()).future;
    });
    final platform = MethodChannelFvp();
    final old = platform.awaitPlatformSurface(915, const Duration(seconds: 8));
    final current = platform.awaitPlatformSurface(
      916,
      const Duration(seconds: 8),
    );
    await Future<void>.delayed(Duration.zero);
    acknowledgements[916]!.complete(true);
    expect(await current, isTrue);
    acknowledgements[915]!.complete(false);
    expect(await old, isFalse);
  });

  testWidgets('Dart timeout stays false after a late native acknowledgement', (
    tester,
  ) async {
    final acknowledgement = Completer<bool>();
    messenger.setMockMethodCallHandler(
      channel,
      (_) async => acknowledgement.future,
    );
    var completions = 0;
    final ready = MethodChannelFvp()
        .awaitPlatformSurface(917, const Duration(milliseconds: 50))
        .then((value) {
          completions++;
          return value;
        });
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 1049));
    expect(completions, 0);
    await tester.pump(const Duration(milliseconds: 1));
    expect(await ready, isFalse);
    expect(completions, 1);
    acknowledgement.complete(true);
    await tester.pump();
    expect(completions, 1);
  });

  test(
    'surface readiness fails closed on native or missing plugin errors',
    () async {
      for (final error in [
        PlatformException(code: 'surface_unavailable'),
        MissingPluginException('detached engine'),
      ]) {
        messenger.setMockMethodCallHandler(channel, (_) async => throw error);
        expect(
          await MethodChannelFvp().awaitPlatformSurface(
            918,
            const Duration(seconds: 8),
          ),
          isFalse,
        );
      }
    },
  );

  test('surface retirement waits for Android acknowledgement', () async {
    final acknowledgement = Completer<void>();
    MethodCall? received;
    messenger.setMockMethodCallHandler(channel, (call) async {
      received = call;
      await acknowledgement.future;
      return null;
    });
    var completed = false;
    final retirement = MethodChannelFvp().releasePlatformPlayer(912).then((_) {
      completed = true;
    });
    await Future<void>.delayed(Duration.zero);
    expect(received?.method, 'ReleasePlatformPlayer');
    expect(received?.arguments, {'token': 912});
    expect(completed, isFalse);
    acknowledgement.complete();
    await retirement;
    expect(completed, isTrue);
  });

  test(
    'failed native surface retirement must propagate to the owner',
    () async {
      messenger.setMockMethodCallHandler(channel, (_) async {
        throw PlatformException(code: 'retirement_failed');
      });
      await expectLater(
        MethodChannelFvp().releasePlatformPlayer(913),
        throwsA(isA<PlatformException>()),
      );
    },
  );
}
