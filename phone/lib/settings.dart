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

  Future<void> _addShortcut(BuildContext context) async {
    final ctrl = TextEditingController();
    final text = await showDialog<String>(
      context: context,
      builder: (c) => AlertDialog(
        title: const Text('New shortcut'),
        content: TextField(
          controller: ctrl,
          autofocus: true,
          decoration: const InputDecoration(
            hintText: 'e.g. nathan@example.com',
          ),
          onSubmitted: (v) => Navigator.pop(c, v),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(c),
            child: const Text('Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(c, ctrl.text),
            child: const Text('Add'),
          ),
        ],
      ),
    );
    if (text != null && text.trim().isNotEmpty) Core.shortcutAdd(text);
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final u = state.update;
    final busy =
        u.state == 'checking' ||
        u.state == 'downloading' ||
        u.state == 'installing';
    final caption = TextStyle(
      color: s.onSurface.withValues(alpha: 0.65),
      height: 1.4,
    );
    // room for the keyboard, so the height slider and its try-it field stay above it while you slide
    return Padding(
      padding: EdgeInsets.only(bottom: MediaQuery.viewInsetsOf(context).bottom),
      child: SafeArea(
        child: ListView(
          shrinkWrap: true,
          padding: const EdgeInsets.fromLTRB(24, 8, 24, 24),
          children: [
            Text(
              'Settings',
              style: Theme.of(context).textTheme.titleLarge
                  ?.copyWith(fontWeight: FontWeight.w600),
            ),
            const SizedBox(height: 16),
            Text(
              'Pointer speed',
              style: const TextStyle(fontWeight: FontWeight.w600),
            ),
            Slider(
              value: state.speed.clamp(0.5, 4),
              min: 0.5,
              max: 4,
              divisions: 14,
              label: state.speed.toStringAsFixed(1),
              onChanged: (v) => Core.settings(speed: v),
            ),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('Natural scrolling'),
              subtitle: const Text(
                'Content follows your fingers, like a phone',
              ),
              value: state.natural,
              onChanged: (v) => Core.settings(natural: v),
            ),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('Connect when the phone starts'),
              subtitle: const Text(
                'So PC copies reach the phone without opening Keywee',
              ),
              value: state.boot,
              onChanged: (v) => Core.settings(boot: v),
            ),
            // With the Keywee keyboard in use there is no notification to hide.
            if (state.keyboard != 'active')
              ListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text('Hide the notification'),
                subtitle: const Text(
                  'Turn off "Connection to your PCs": Keywee keeps working, the notification is gone',
                ),
                trailing: const Icon(Icons.open_in_new, size: 20),
                onTap: Core.hideNotification,
              ),
            const Divider(height: 32),
            const Text(
              'Clipboard',
              style: TextStyle(fontWeight: FontWeight.w600),
            ),
            const SizedBox(height: 6),
            Text(
              'What you copy on a PC lands on the phone by itself. Without the Keywee keyboard, phone copies are sent when '
              'Keywee is open, or with one tap: "Send clipboard" in Keywee\'s notification, the Send clipboard quick-settings '
              'tile, or Share > Keywee (pictures too).',
              style: caption,
            ),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('Screenshots to the clipboard'),
              subtitle: Text(
                !state.screenshots
                    ? 'Off'
                    : state.screenshotsAllowed
                        ? 'Each screenshot goes to your PCs and the keyboard\'s top row: tap it to paste, or drag it into an app'
                        : 'Keywee needs to see your photos for this: press Allow photos, then "Allow all"',
              ),
              value: state.screenshots,
              onChanged: (v) => Core.settings(screenshots: v),
            ),
            if (state.screenshots && !state.screenshotsAllowed)
              Align(
                alignment: Alignment.centerLeft,
                child: TextButton(onPressed: Core.allowScreenshots, child: const Text('Allow photos')),
              ),
            const Divider(height: 32),
            const Text(
              'Keywee keyboard',
              style: TextStyle(fontWeight: FontWeight.w600),
            ),
            const SizedBox(height: 6),
            Text(switch (state.keyboard) {
              'active' =>
                'In use: everything you copy on the phone goes to your PCs by itself. Its top row holds your '
                    'last copies, one tap to paste. Hold the space bar for your shortcuts.',
              'on' => 'Turned on, but another keyboard is in use. Choose Keywee to send your copies to the PCs by itself.',
              _ =>
                'Android only lets the keyboard in use read what you copy in the background. With the Keywee keyboard '
                    '(Swiss French QWERTZ), every phone copy goes to your PCs by itself. Turn it on in Android settings, '
                    'then choose it.',
            }, style: caption),
            if (state.keyboard != 'off') ...[
              const SizedBox(height: 12),
              Text(
                'Key vibration',
                style: const TextStyle(fontWeight: FontWeight.w600),
              ),
              Slider(
                value: state.keyVibration.clamp(0, 1),
                divisions: 20,
                label: state.keyVibration < 0.01
                    ? 'Off'
                    : '${(state.keyVibration * 100).round()}%',
                onChanged: (v) {
                  Core.settings(keyVibration: v);
                  Core.buzz(v); // feel it while you slide
                },
              ),
              Text(
                'Hold for symbols',
                style: const TextStyle(fontWeight: FontWeight.w600),
              ),
              Text(
                'How long to hold a key before its number or symbol comes up',
                style: caption,
              ),
              Slider(
                value: state.holdDelay.clamp(80, 600),
                min: 80,
                max: 600,
                divisions: 26,
                label: '${state.holdDelay.round()} ms',
                onChanged: (v) => Core.settings(holdDelay: v),
              ),
              Text(
                'Keyboard height',
                style: const TextStyle(fontWeight: FontWeight.w600),
              ),
              Text(
                'Space between the bottom row and the bar at the bottom of the screen. Tap the field below to see '
                'the keyboard move while you slide.',
                style: caption,
              ),
              Slider(
                value: state.kbLift.clamp(0, 32),
                min: 0,
                max: 32,
                divisions: 16,
                label: '${state.kbLift.round()}',
                onChanged: (v) => Core.settings(kbLift: v),
              ),
              const TextField(
                decoration: InputDecoration(
                  hintText: 'Try the keyboard here',
                  isDense: true,
                ),
              ),
              const SizedBox(height: 8),
              const SizedBox(height: 4),
              Text(
                'Keywee learns where you really tap on each key and favours the letters that fit the word you are typing. '
                'On space, a word it does not know becomes the closest common word; one backspace right after brings yours '
                'back, and Keywee keeps it. It also learns a word you tap “as typed” in the top row, or type twice; hold a '
                'learnt word in the top row to forget it. Words in your shortcuts are never corrected. '
                'Slide left from backspace to delete words, slide on space to move the cursor.',
                style: caption,
              ),
              Align(
                alignment: Alignment.centerLeft,
                child: TextButton(
                  onPressed: () {
                    Core.forgetTyping();
                    ScaffoldMessenger.of(context).showSnackBar(
                      const SnackBar(
                        content: Text(
                          'Keywee forgot how you tap and the words you kept',
                        ),
                      ),
                    );
                  },
                  child: const Text('Forget what it learnt'),
                ),
              ),
            ],
            if (state.keyboard != 'active') ...[
              const SizedBox(height: 10),
              Align(
                alignment: Alignment.centerLeft,
                child: FilledButton.tonal(
                  onPressed: () => Core.keyboard(pick: state.keyboard == 'on'),
                  child: Text(
                    state.keyboard == 'on' ? 'Choose Keywee' : 'Turn it on',
                  ),
                ),
              ),
            ],
            const Divider(height: 32),
            Row(
              children: [
                const Expanded(
                  child: Text(
                    'Shortcuts',
                    style: TextStyle(fontWeight: FontWeight.w600),
                  ),
                ),
                IconButton.filledTonal(
                  onPressed: () => _addShortcut(context),
                  icon: const Icon(Icons.add),
                  tooltip: 'Add a shortcut',
                ),
              ],
            ),
            Text(
              'Hold the space bar on the Keywee keyboard to type one of these in a tap.',
              style: caption,
            ),
            const SizedBox(height: 6),
            for (final sc in state.shortcuts)
              ListTile(
                contentPadding: EdgeInsets.zero,
                dense: true,
                title: Text(sc, maxLines: 1, overflow: TextOverflow.ellipsis),
                trailing: IconButton(
                  icon: const Icon(Icons.delete_outline),
                  tooltip: 'Remove',
                  onPressed: () => Core.shortcutRemove(sc),
                ),
              ),
            const Divider(height: 32),
            Row(
              children: [
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        'Version ${u.version}',
                        style: const TextStyle(fontWeight: FontWeight.w600),
                      ),
                      const SizedBox(height: 2),
                      Text(_updateText(u), style: caption),
                    ],
                  ),
                ),
                FilledButton.tonal(
                  onPressed: busy
                      ? null
                      : () => Core.update(install: u.state == 'available'),
                  child: Text(u.state == 'available' ? 'Update' : 'Check'),
                ),
              ],
            ),
            const SizedBox(height: 16),
            // the ColdSnap credit every app carries: tap to open coldsnap.fr
            Center(
              child: InkWell(
                borderRadius: BorderRadius.circular(12),
                onTap: () => Core.open('https://coldsnap.fr'),
                child: Padding(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 12,
                    vertical: 6,
                  ),
                  child: Text.rich(
                    TextSpan(
                      style: caption.copyWith(color: K.brown),
                      children: const [
                        TextSpan(text: 'Made with '),
                        TextSpan(
                          text: '♥',
                          style: TextStyle(color: Color(0xFFE5484D)),
                        ),
                        TextSpan(text: ' by Coldsnap'),
                      ],
                    ),
                    semanticsLabel:
                        'Made with love by Coldsnap, opens coldsnap.fr',
                  ),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
