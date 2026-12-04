import 'package:flutter/material.dart';

import 'core.dart';
import 'theme.dart';

class SettingsSheet extends StatelessWidget {
  final AppState state;
  const SettingsSheet({super.key, required this.state});

  String _updateText(UpdateInfo u) => switch (u.state) {
        'checking' => 'Checking GitHub...',
        'uptodate' => 'Up to date',
        'available' => 'Version ${u.latest} is out',
        'downloading' => 'Downloading... ${u.detail}%',
        'installing' => 'Installing: Keywee restarts by itself',
        'permission' => u.detail,
        'failed' => u.detail,
        _ => 'Updates come from the Keywee releases on GitHub',
      };

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final u = state.update;
    final busy = u.state == 'checking' || u.state == 'downloading' || u.state == 'installing';
    final caption = TextStyle(color: s.onSurface.withValues(alpha: 0.65), height: 1.4);
    return SafeArea(
      child: ListView(shrinkWrap: true, padding: const EdgeInsets.fromLTRB(24, 8, 24, 24), children: [
        Text('Settings', style: Theme.of(context).textTheme.titleLarge?.copyWith(fontWeight: FontWeight.w600)),
        const SizedBox(height: 16),
        Text('Pointer speed', style: const TextStyle(fontWeight: FontWeight.w600)),
        Slider(value: state.speed.clamp(0.5, 4), min: 0.5, max: 4, divisions: 14, label: state.speed.toStringAsFixed(1),
            onChanged: (v) => Core.settings(speed: v)),
        SwitchListTile(
          contentPadding: EdgeInsets.zero,
          title: const Text('Natural scrolling'),
          subtitle: const Text('Content follows your fingers, like a phone'),
          value: state.natural,
          onChanged: (v) => Core.settings(natural: v),
        ),
        SwitchListTile(
          contentPadding: EdgeInsets.zero,
          title: const Text('Connect when the phone starts'),
          subtitle: const Text('So PC copies reach the phone without opening Keywee'),
          value: state.boot,
          onChanged: (v) => Core.settings(boot: v),
        ),
        ListTile(
          contentPadding: EdgeInsets.zero,
          title: const Text('Hide the notification'),
          subtitle: const Text('Turn off "Connection to your PCs": Keywee keeps working, the notification is gone'),
          trailing: const Icon(Icons.open_in_new, size: 20),
          onTap: Core.hideNotification,
        ),
        const Divider(height: 32),
        const Text('Clipboard', style: TextStyle(fontWeight: FontWeight.w600)),
        const SizedBox(height: 6),
        Text(
          'What you copy on a PC lands on the phone by itself. Without the Keywee keyboard, phone copies are sent when '
          'Keywee is open, or with one tap: "Send clipboard" in Keywee\'s notification, the Send clipboard quick-settings '
          'tile, or Share > Keywee (pictures too).',
          style: caption,
        ),
        const Divider(height: 32),
        const Text('Keywee keyboard', style: TextStyle(fontWeight: FontWeight.w600)),
        const SizedBox(height: 6),
        Text(
          switch (state.keyboard) {
            'active' => 'In use: everything you copy on the phone goes to your PCs by itself. Its top row holds your '
                'last copies, one tap to paste. The globe key goes back to your other keyboard.',
            'on' => 'Turned on, but another keyboard is in use. Choose Keywee to send your copies to the PCs by itself.',
            _ => 'Android only lets the keyboard in use read what you copy in the background. With the Keywee keyboard '
                '(Swiss French QWERTZ), every phone copy goes to your PCs by itself. Turn it on in Android settings, '
                'then choose it.',
          },
          style: caption,
        ),
        if (state.keyboard != 'active') ...[
          const SizedBox(height: 10),
          Align(
            alignment: Alignment.centerLeft,
            child: FilledButton.tonal(
              onPressed: () => Core.keyboard(pick: state.keyboard == 'on'),
              child: Text(state.keyboard == 'on' ? 'Choose Keywee' : 'Turn it on'),
            ),
          ),
        ],
        const Divider(height: 32),
        Row(children: [
          Expanded(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Text('Version ${u.version}', style: const TextStyle(fontWeight: FontWeight.w600)),
              const SizedBox(height: 2),
              Text(_updateText(u), style: caption),
            ]),
          ),
          FilledButton.tonal(
            onPressed: busy ? null : () => Core.update(install: u.state == 'available'),
            child: Text(u.state == 'available' ? 'Update' : 'Check'),
          ),
        ]),
        const SizedBox(height: 16),
        Center(child: Text('Keywee by ColdSnap', style: caption.copyWith(color: K.brown))),
      ]),
    );
  }
}
