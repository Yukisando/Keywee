import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'core.dart';
import 'theme.dart';

/// Types on the PC with the phone's own keyboard. A hidden text field always holds one placeholder character, so
/// even Backspace on "empty" is seen; what changes in it is sent as text, deletions as Backspace.
class PcKeyboard extends StatefulWidget {
  final FocusNode focus;
  final Set<int> mods; // Ctrl/Alt/Win/Shift held from the keys panel, cleared after the next key
  final VoidCallback onModsUsed;
  const PcKeyboard({super.key, required this.focus, required this.mods, required this.onModsUsed});

  @override
  State<PcKeyboard> createState() => _PcKeyboardState();
}

class _PcKeyboardState extends State<PcKeyboard> {
  static const _base = '​'; // zero-width space: invisible placeholder so Backspace on "empty" is seen
  static const _start = TextEditingValue(text: _base, selection: TextSelection.collapsed(offset: 1));
  final _ctrl = TextEditingController.fromValue(_start);
  String _last = _base;

  void _reset() {
    _last = _base;
    _ctrl.value = _start;
  }

  void _changed(String now) {
    // Compare what is visible (placeholder left out) before and after.
    final a = _last.replaceAll(_base, ''), b = now.replaceAll(_base, '');
    var i = 0;
    while (i < a.length && i < b.length && a[i] == b[i]) {
      i++;
    }
    var deleted = a.length - i;
    final added = b.substring(i);
    if (!now.contains(_base) && a.isEmpty && b.isEmpty) deleted = 1; // Backspace with nothing left: the placeholder went
    for (var n = 0; n < deleted; n++) {
      Core.tap(Vk.back);
    }
    if (added.isNotEmpty) {
      if (widget.mods.isNotEmpty) {
        // Shortcuts (Ctrl+C...) need real key codes, not Unicode characters.
        for (final ch in added.split('')) {
          final vk = Vk.forChar(ch);
          if (vk != null) Core.tap(vk, mods: widget.mods.toList());
        }
        widget.onModsUsed();
      } else {
        Core.text(added);
      }
    }
    _last = now;
    if (!now.startsWith(_base) || b.isEmpty && now != _base) {
      _reset();
    } else if (b.length > 200 && (b.endsWith(' ') || b.endsWith(String.fromCharCode(10)))) {
      _reset(); // keep the hidden field short, at a word boundary so the keyboard isn't mid-word
    } else if (_ctrl.selection.baseOffset != now.length) {
      _ctrl.selection = TextSelection.collapsed(offset: now.length);
    }
  }

  @override
  Widget build(BuildContext context) => SizedBox(
        width: 1,
        height: 1,
        child: Opacity(
          opacity: 0,
          child: TextField(
            controller: _ctrl,
            focusNode: widget.focus,
            onChanged: _changed,
            autocorrect: false,
            enableSuggestions: false,
            enableIMEPersonalizedLearning: false,
            keyboardType: TextInputType.multiline,
            maxLines: null,
            textInputAction: TextInputAction.newline,
          ),
        ),
      );
}

/// Keys a phone keyboard doesn't have: Esc, Tab, arrows, Windows key, modifiers (tap once = held for the next key).
class SpecialKeys extends StatelessWidget {
  final Set<int> mods;
  final void Function(int) toggleMod;
  final bool enabled;
  const SpecialKeys({super.key, required this.mods, required this.toggleMod, required this.enabled});

  Widget _key(BuildContext c, String label, VoidCallback onTap, {bool on = false, double flex = 1, List<IconData>? icons}) {
    final s = Theme.of(c).colorScheme;
    return Expanded(
      flex: (flex * 10).round(),
      child: Padding(
        padding: const EdgeInsets.all(3),
        child: Material(
          color: on ? K.yellow : s.surfaceContainerHighest,
          shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(12), side: BorderSide(color: s.onSurface.withValues(alpha: 0.7), width: 1.5)),
          child: InkWell(
            borderRadius: BorderRadius.circular(12),
            onTap: enabled ? () { HapticFeedback.selectionClick(); onTap(); } : null,
            child: SizedBox(
              height: 42,
              child: Center(
                  child: icons != null
                      ? Semantics(
                          label: label,
                          child: Row(
                              mainAxisSize: MainAxisSize.min,
                              children: [for (final i in icons) Icon(i, size: icons.length > 1 ? 20 : 24, color: on ? K.navy : s.onSurface)]))
                      : Text(label, style: TextStyle(fontWeight: FontWeight.w600, color: on ? K.navy : s.onSurface))),
            ),
          ),
        ),
      ),
    );
  }

  void _send(int vk) => Core.tap(vk, mods: mods.toList());

  @override
  Widget build(BuildContext context) {
    void tap(int vk) {
      _send(vk);
      if (mods.isNotEmpty) toggleMod(-1); // -1 = clear all
    }

    return Column(children: [
      Row(children: [
        _key(context, 'Esc', () => tap(Vk.esc)),
        _key(context, 'Tab', () => tap(Vk.tab)),
        _key(context, 'Ctrl', () => toggleMod(Vk.ctrl), on: mods.contains(Vk.ctrl)),
        _key(context, 'Alt', () => toggleMod(Vk.alt), on: mods.contains(Vk.alt)),
        _key(context, 'Shift', () => toggleMod(Vk.shift), on: mods.contains(Vk.shift)),
        _key(context, 'Win', () => toggleMod(Vk.win), on: mods.contains(Vk.win)),
      ]),
      Row(children: [
        _key(context, 'Home', () => tap(Vk.home)),
        _key(context, '←', () => tap(Vk.left)),
        _key(context, '↑', () => tap(Vk.up)),
        _key(context, '↓', () => tap(Vk.down)),
        _key(context, '→', () => tap(Vk.right)),
        _key(context, 'End', () => tap(Vk.end)),
      ]),
      Row(children: [
        _key(context, '⌫', () => tap(Vk.back)),
        _key(context, 'Del', () => tap(Vk.del)),
        _key(context, 'Play / pause', () => tap(Vk.playPause), icons: const [Icons.play_arrow_rounded, Icons.pause_rounded]),
        _key(context, 'Volume down', () => tap(Vk.volumeDown), icons: const [Icons.volume_down_rounded]),
        _key(context, 'Volume up', () => tap(Vk.volumeUp), icons: const [Icons.volume_up_rounded]),
        _key(context, '⏎', () => tap(Vk.enter)),
      ]),
    ]);
  }
}
