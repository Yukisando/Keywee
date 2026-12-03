import 'package:flutter/material.dart';
import 'package:mobile_scanner/mobile_scanner.dart';

import 'core.dart';
import 'theme.dart';

/// Add a computer: scan the QR code from Keywee on the PC (Settings > Phones > Pair a phone), or type it in.
class PairScreen extends StatefulWidget {
  final List<FoundPc> found;
  const PairScreen({super.key, required this.found});

  @override
  State<PairScreen> createState() => _PairScreenState();
}

class _PairScreenState extends State<PairScreen> {
  bool _scan = true, _busy = false;
  String? _error;
  final _name = TextEditingController(), _host = TextEditingController(), _pass = TextEditingController();
  int? _port;
  final _scanner = MobileScannerController(formats: [BarcodeFormat.qrCode]);

  @override
  void dispose() {
    _scanner.dispose();
    super.dispose();
  }

  Future<void> _done(Future<String?> pairing) async {
    setState(() { _busy = true; _error = null; });
    final err = await pairing;
    if (!mounted) return;
    if (err == null) {
      Navigator.pop(context, true);
    } else {
      setState(() { _busy = false; _error = err; });
    }
  }

  void _onScan(BarcodeCapture c) {
    final v = c.barcodes.firstOrNull?.rawValue;
    if (v == null || _busy) return;
    _done(Core.pairQr(v));
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(title: const Text('Add a computer'), backgroundColor: Colors.transparent),
      body: ListView(padding: const EdgeInsets.all(20), children: [
        SegmentedButton<bool>(
          segments: const [
            ButtonSegment(value: true, label: Text('Scan the code'), icon: Icon(Icons.qr_code_scanner)),
            ButtonSegment(value: false, label: Text('Type it'), icon: Icon(Icons.keyboard)),
          ],
          selected: {_scan},
          onSelectionChanged: (v) {
            setState(() => _scan = v.first);
            // The scanner widget leaves the tree but our controller keeps the camera on: stop it.
            if (_scan) {
              _scanner.start();
            } else {
              _scanner.stop();
            }
          },
        ),
        const SizedBox(height: 20),
        if (_scan) ...[
          Text('On the PC, open Keywee\'s Settings (double-click the kiwi in the tray), then Phones > Pair a phone.',
              style: TextStyle(color: s.onSurface.withValues(alpha: 0.7))),
          const SizedBox(height: 16),
          AspectRatio(
            aspectRatio: 1,
            child: Container(
              decoration: K.panel(context),
              clipBehavior: Clip.antiAlias,
              child: _busy ? const Center(child: CircularProgressIndicator()) : MobileScanner(controller: _scanner, onDetect: _onScan),
            ),
          ),
        ] else ...[
          if (widget.found.isNotEmpty) ...[
            Text('Found on this network', style: TextStyle(color: s.onSurface.withValues(alpha: 0.7))),
            const SizedBox(height: 8),
            Wrap(spacing: 8, runSpacing: 8, children: [
              for (final f in widget.found)
                ActionChip(
                  avatar: const Icon(Icons.computer, size: 18),
                  label: Text(f.name),
                  onPressed: () => setState(() { _name.text = f.name; _host.text = f.address; _port = f.port; }),
                ),
            ]),
            const SizedBox(height: 16),
          ],
          TextField(controller: _name, decoration: const InputDecoration(labelText: 'Computer name (any)')),
          const SizedBox(height: 12),
          TextField(
            controller: _host,
            keyboardType: TextInputType.url,
            decoration: const InputDecoration(labelText: 'Address', hintText: '192.168.1.20 (Keywee Settings > This computer)'),
          ),
          const SizedBox(height: 12),
          TextField(
            controller: _pass,
            obscureText: true,
            autocorrect: false,
            decoration: const InputDecoration(labelText: 'Passphrase', hintText: 'Same as on the PC (Settings > Security)'),
          ),
          const SizedBox(height: 20),
          FilledButton(
            onPressed: _busy ? null : () => _done(Core.pairManual(_name.text.trim(), _host.text.trim(), _pass.text, port: _port)),
            child: _busy ? const SizedBox(width: 20, height: 20, child: CircularProgressIndicator(strokeWidth: 2)) : const Text('Add'),
          ),
        ],
        if (_error != null) ...[
          const SizedBox(height: 16),
          Text(_error!, style: TextStyle(color: s.error)),
        ],
      ]),
    );
  }
}
