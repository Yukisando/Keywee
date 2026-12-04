import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'core.dart';
import 'keyboard.dart';
import 'pair.dart';
import 'settings.dart';
import 'theme.dart';
import 'touchpad.dart';

void main() => runApp(const KeyweeApp());

class KeyweeApp extends StatelessWidget {
  const KeyweeApp({super.key});

  @override
  Widget build(BuildContext context) => MaterialApp(
        title: 'Keywee',
        debugShowCheckedModeBanner: false,
        theme: K.theme(Brightness.light),
        darkTheme: K.theme(Brightness.dark),
        home: const Home(),
      );
}

class Home extends StatefulWidget {
  const Home({super.key});

  @override
  State<Home> createState() => _HomeState();
}

class _HomeState extends State<Home> {
  final _states = StreamController<AppState>.broadcast();
  late final StreamSubscription<AppState> _sub;
  AppState _state = AppState.empty;
  final _kbFocus = FocusNode();
  final _mods = <int>{};
  bool _keys = false;

  @override
  void initState() {
    super.initState();
    _sub = Core.states.listen((s) {
      setState(() => _state = s);
      _states.add(s);
      if (s.openSettings && !_settingsOpen) _settings();
    });
    _kbFocus.addListener(() => setState(() {}));
  }

  @override
  void dispose() {
    _sub.cancel();
    _states.close();
    super.dispose();
  }

  Future<void> _addPc() async {
    final ok = await Navigator.push<bool>(context, MaterialPageRoute(builder: (_) => PairScreen(found: _state.found)));
    if (ok == true && mounted) {
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Computer added. Connecting...')));
    }
  }

  bool _settingsOpen = false;
  Future<void> _settings() async {
    _settingsOpen = true;
    await _settingsSheet();
    _settingsOpen = false;
  }

  Future<void> _settingsSheet() => showModalBottomSheet(
        context: context,
        isScrollControlled: true,
        showDragHandle: true,
        builder: (_) => StreamBuilder<AppState>(
          stream: _states.stream,
          initialData: _state,
          builder: (_, snap) => SettingsSheet(state: snap.data!),
        ),
      );

  void _pcMenu(PcInfo pc) => showModalBottomSheet(
        context: context,
        showDragHandle: true,
        builder: (c) => SafeArea(
          child: Column(mainAxisSize: MainAxisSize.min, children: [
            ListTile(
              title: Text(pc.name, style: const TextStyle(fontWeight: FontWeight.w600)),
              subtitle: Text(pc.connected ? 'Connected, encrypted' : pc.problem ?? 'Looking for it on this Wi-Fi...'),
            ),
            ListTile(
              leading: const Icon(Icons.delete_outline),
              title: const Text('Forget this computer'),
              onTap: () {
                Core.remove(pc.id);
                Navigator.pop(c);
              },
            ),
          ]),
        ),
      );

  Future<void> _sendClip() async {
    final msg = await Core.sendClipboard();
    if (mounted) ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(msg), duration: const Duration(seconds: 2)));
  }

  void _toggleMod(int vk) => setState(() {
        if (vk < 0) {
          _mods.clear();
        } else if (!_mods.remove(vk)) {
          _mods.add(vk);
        }
      });

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final target = _state.selected;
    final live = target?.connected ?? false;
    final dark = Theme.of(context).brightness == Brightness.dark;
    return AnnotatedRegion<SystemUiOverlayStyle>(
      value: (dark ? SystemUiOverlayStyle.light : SystemUiOverlayStyle.dark).copyWith(statusBarColor: Colors.transparent),
      child: Scaffold(
      body: SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(16, 8, 16, 12),
          child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
            Row(children: [
              Image.asset('assets/keywee.png', width: 44, height: 44),
              const SizedBox(width: 10),
              Text('Keywee', style: Theme.of(context).textTheme.headlineSmall?.copyWith(fontWeight: FontWeight.w600)),
              const Spacer(),
              IconButton(onPressed: _settings, icon: const Icon(Icons.tune), tooltip: 'Settings'),
            ]),
            const SizedBox(height: 8),
            SizedBox(
              height: 44,
              child: ListView(scrollDirection: Axis.horizontal, children: [
                for (final pc in _state.pcs)
                  Padding(
                    padding: const EdgeInsets.only(right: 8),
                    child: GestureDetector(
                      onLongPress: () => _pcMenu(pc),
                      child: ChoiceChip(
                        selected: pc.selected,
                        showCheckmark: false,
                        onSelected: (_) => pc.selected ? _pcMenu(pc) : Core.select(pc.id),
                        avatar: Icon(Icons.circle, size: 12,
                            color: pc.connected ? K.green : pc.problem != null ? Colors.orange : Colors.grey),
                        label: Text(pc.name),
                        selectedColor: K.yellow,
                        labelStyle: TextStyle(color: pc.selected ? K.navy : s.onSurface, fontWeight: FontWeight.w600),
                      ),
                    ),
                  ),
                ActionChip(avatar: const Icon(Icons.add, size: 18), label: const Text('Add a computer'), onPressed: _addPc),
              ]),
            ),
            if (target != null && !live)
              Padding(
                padding: const EdgeInsets.only(top: 6),
                child: Text(target.problem ?? 'Looking for ${target.name} on this Wi-Fi... Keywee must run on the PC.',
                    style: TextStyle(color: s.onSurface.withValues(alpha: 0.6))),
              ),
            const SizedBox(height: 10),
            Expanded(
              child: _state.pcs.isEmpty
                  ? _Welcome(onAdd: _addPc)
                  : Touchpad(speed: _state.speed, natural: _state.natural, enabled: live),
            ),
            if (_state.pcs.isNotEmpty) ...[
              const SizedBox(height: 10),
              Row(children: [
                Expanded(flex: 3, child: MouseButton(label: 'Left', id: 0, enabled: live)),
                const SizedBox(width: 10),
                Expanded(flex: 2, child: MouseButton(label: 'Right', id: 1, enabled: live)),
              ]),
              if (_keys) ...[
                const SizedBox(height: 8),
                SpecialKeys(mods: _mods, toggleMod: _toggleMod, enabled: live),
              ],
              const SizedBox(height: 10),
              Row(children: [
                _flexIf(_state.keyboard == 'active', _BarButton(
                  icon: Icons.keyboard,
                  label: 'Type',
                  on: _kbFocus.hasFocus,
                  onTap: live
                      ? () {
                          if (_kbFocus.hasFocus) {
                            _kbFocus.unfocus();
                          } else {
                            _kbFocus.requestFocus();
                            SystemChannels.textInput.invokeMethod('TextInput.show');
                          }
                        }
                      : null,
                )),
                const SizedBox(width: 8),
                _BarButton(icon: Icons.keyboard_command_key, label: '', on: _keys, onTap: () => setState(() => _keys = !_keys)),
                // With the Keywee keyboard in use, copies go by themselves: no button needed.
                if (_state.keyboard != 'active') ...[
                  const SizedBox(width: 8),
                  Expanded(
                    child: FilledButton.icon(
                      onPressed: _state.pcs.any((p) => p.connected) ? _sendClip : null,
                      icon: const Icon(Icons.content_paste_go),
                      label: const Text('Send clipboard'),
                    ),
                  ),
                ],
              ]),
              if (_state.clip != null)
                Padding(
                  padding: const EdgeInsets.only(top: 6),
                  child: Text(_state.clip!, textAlign: TextAlign.center, style: TextStyle(fontSize: 12, color: s.onSurface.withValues(alpha: 0.55))),
                ),
            ],
            PcKeyboard(focus: _kbFocus, mods: _mods, onModsUsed: () => _toggleMod(-1)),
          ]),
        ),
      ),
    ));
  }
}

/// Lets the Type button take the free width when Send clipboard is hidden.
Widget _flexIf(bool grow, Widget child) => grow ? Expanded(child: child) : child;

class _BarButton extends StatelessWidget {
  final IconData icon;
  final String label; // empty = icon only
  final bool on;
  final VoidCallback? onTap;
  const _BarButton({required this.icon, required this.label, required this.on, required this.onTap});

  @override
  Widget build(BuildContext context) {
    final shape = RoundedRectangleBorder(borderRadius: BorderRadius.circular(16));
    const pad = EdgeInsets.symmetric(horizontal: 14, vertical: 14);
    final child = label.isEmpty
        ? Icon(icon)
        : Row(mainAxisSize: MainAxisSize.min, children: [Icon(icon, size: 20), const SizedBox(width: 6), Text(label)]);
    return on
        ? FilledButton(
            onPressed: onTap,
            style: FilledButton.styleFrom(backgroundColor: K.yellow, foregroundColor: K.navy, shape: shape, padding: pad),
            child: child)
        : OutlinedButton(onPressed: onTap, style: OutlinedButton.styleFrom(shape: shape, padding: pad), child: child);
  }
}

class _Welcome extends StatelessWidget {
  final VoidCallback onAdd;
  const _Welcome({required this.onAdd});

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    return Container(
      decoration: K.panel(context, color: K.mint.withValues(alpha: Theme.of(context).brightness == Brightness.dark ? 0.15 : 0.6)),
      padding: const EdgeInsets.all(28),
      child: Column(mainAxisAlignment: MainAxisAlignment.center, children: [
        Image.asset('assets/keywee.png', width: 140),
        const SizedBox(height: 16),
        Text('Your phone as touchpad, keyboard\nand shared clipboard', textAlign: TextAlign.center,
            style: Theme.of(context).textTheme.titleMedium?.copyWith(fontWeight: FontWeight.w600)),
        const SizedBox(height: 10),
        Text('Run Keywee on your PC, then add it here. Copy on one, paste on the other: text and pictures.',
            textAlign: TextAlign.center, style: TextStyle(color: s.onSurface.withValues(alpha: 0.7), height: 1.4)),
        const SizedBox(height: 20),
        FilledButton.icon(onPressed: onAdd, icon: const Icon(Icons.add), label: const Text('Add a computer')),
      ]),
    );
  }
}
