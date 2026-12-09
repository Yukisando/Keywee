import 'dart:convert';

import 'package:flutter/services.dart';

/// The Kotlin side (Hub.kt): links to the PCs, input, clipboard, settings, updates.
class Core {
  static const _m = MethodChannel('keywee');
  static const _events = EventChannel('keywee/state');

  static Stream<AppState> get states =>
      _events.receiveBroadcastStream().map((e) => AppState.fromJson(jsonDecode(e as String) as Map<String, dynamic>));

  static void move(int dx, int dy) => _m.invokeMethod('move', {'dx': dx, 'dy': dy});
  static void button(int id, bool down) => _m.invokeMethod('button', {'id': id, 'down': down});
  static void click(int id) {
    button(id, true);
    button(id, false);
  }

  static void wheel(int delta, {bool horizontal = false}) =>
      _m.invokeMethod('wheel', {'delta': delta, 'horizontal': horizontal});
  static void key(int vk, bool up) => _m.invokeMethod('key', {'vk': vk, 'up': up});
  static void tap(int vk, {List<int> mods = const []}) {
    for (final m in mods) {
      key(m, false);
    }
    key(vk, false);
    key(vk, true);
    for (final m in mods.reversed) {
      key(m, true);
    }
  }

  static void text(String t) => _m.invokeMethod('text', {'text': t});
  static Future<String> sendClipboard() async => (await _m.invokeMethod<String>('sendClipboard')) ?? '';
  static void hideNotification() => _m.invokeMethod('hideNotification');
  static void select(String id) => _m.invokeMethod('select', {'id': id});
  static void remove(String id) => _m.invokeMethod('remove', {'id': id});
  static Future<String?> pairQr(String payload) => _m.invokeMethod<String>('pairQr', {'payload': payload});
  static Future<String?> pairManual(String name, String host, String passphrase, {int? port}) =>
      _m.invokeMethod<String>('pairManual', {'name': name, 'host': host, 'passphrase': passphrase, 'port': port});
  static void settings({double? speed, bool? natural, bool? boot, double? keyVibration, double? holdDelay, double? kbLift, bool? screenshots}) =>
      _m.invokeMethod('settings', {
        'speed': speed, 'natural': natural, 'boot': boot, 'keyVibration': keyVibration, 'holdDelay': holdDelay,
        'kbLift': kbLift, 'screenshots': screenshots,
      });
  static void allowScreenshots() => _m.invokeMethod('allowScreenshots');
  static void forgetTyping() => _m.invokeMethod('forgetTyping');
  static void buzz(double level) => _m.invokeMethod('buzz', {'level': level});
  static void open(String url) => _m.invokeMethod('open', {'url': url});
  static void shortcutAdd(String text) => _m.invokeMethod('shortcutAdd', {'text': text});
  static void shortcutRemove(String text) => _m.invokeMethod('shortcutRemove', {'text': text});
  static void keyboard({required bool pick}) => _m.invokeMethod('keyboard', {'pick': pick});
  static void update({required bool install}) => _m.invokeMethod('update', {'install': install});
}

/// Windows virtual-key codes the phone sends.
class Vk {
  static const back = 0x08, tab = 0x09, enter = 0x0D, shift = 0x10, ctrl = 0x11, alt = 0x12, esc = 0x1B;
  static const pageUp = 0x21, pageDown = 0x22, end = 0x23, home = 0x24;
  static const left = 0x25, up = 0x26, right = 0x27, down = 0x28, del = 0x2E, win = 0x5B;
  static const volumeMute = 0xAD, volumeDown = 0xAE, volumeUp = 0xAF, playPause = 0xB3;
  static int f(int n) => 0x6F + n;

  /// Letters and digits by key code (used when Ctrl, Alt or Win is held: Unicode typing can't make shortcuts).
  static int? forChar(String c) {
    if (c.length != 1) return null;
    final u = c.toUpperCase().codeUnitAt(0);
    if ((u >= 0x41 && u <= 0x5A) || (u >= 0x30 && u <= 0x39)) return u;
    if (c == ' ') return 0x20;
    return null;
  }
}

class PcInfo {
  final String id, name, state;
  final String? problem;
  final bool selected;
  PcInfo(this.id, this.name, this.state, this.problem, this.selected);
  bool get connected => state == 'Connected';
}

class FoundPc {
  final String name, address;
  final int port;
  FoundPc(this.name, this.address, this.port);
}

class UpdateInfo {
  final String state, detail, version;
  final String? latest;
  UpdateInfo(this.state, this.detail, this.version, this.latest);
}

class AppState {
  final List<PcInfo> pcs;
  final List<FoundPc> found;
  final String? clip;
  final double speed, keyVibration, holdDelay, kbLift;
  final bool openSettings; // the keyboard's cogwheel asked for Settings
  final bool natural, boot;
  final UpdateInfo update;
  final String keyboard; // off: not turned on in Android settings, on: turned on but another is in use, active
  final List<String> shortcuts;
  final bool screenshots, screenshotsAllowed; // screenshots to the clipboard: the setting, and the photos permission

  AppState(this.pcs, this.found, this.clip, this.speed, this.natural, this.boot, this.update, this.keyboard, this.shortcuts,
      [this.keyVibration = 0.35, this.holdDelay = 180, this.openSettings = false, this.kbLift = 8, this.screenshots = true, this.screenshotsAllowed = false]);

  static final empty = AppState([], [], null, 1.6, true, true, UpdateInfo('idle', '', '', null), 'off', const []);

  PcInfo? get selected => pcs.where((p) => p.selected).firstOrNull;

  factory AppState.fromJson(Map<String, dynamic> j) {
    final u = (j['update'] as Map?) ?? {};
    return AppState(
      [
        for (final p in (j['pcs'] as List))
          PcInfo(p['id'] as String, p['name'] as String, p['state'] as String, p['problem'] as String?, p['selected'] as bool)
      ],
      [for (final f in (j['found'] as List)) FoundPc(f['name'] as String, f['address'] as String, f['port'] as int)],
      j['clip'] as String?,
      (j['speed'] as num).toDouble(),
      j['natural'] as bool,
      j['boot'] as bool,
      UpdateInfo((u['state'] ?? 'idle') as String, (u['detail'] ?? '') as String, (u['version'] ?? '') as String,
          u['latest'] as String?),
      (j['keyboard'] ?? 'off') as String,
      [for (final s in (j['shortcuts'] as List? ?? const [])) s as String],
      ((j['keyVibration'] ?? 0.35) as num).toDouble(),
      ((j['holdDelay'] ?? 180) as num).toDouble(),
      (j['openSettings'] ?? false) as bool,
      ((j['kbLift'] ?? 8) as num).toDouble(),
      (j['screenshots'] ?? true) as bool,
      (j['screenshotsAllowed'] ?? false) as bool,
    );
  }
}
