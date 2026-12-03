import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'core.dart';
import 'theme.dart';

/// Laptop-style touchpad: one finger moves, tap = left click, two-finger tap = right click, three-finger tap =
/// middle click, two fingers scroll, double-tap and hold then move = drag.
class Touchpad extends StatefulWidget {
  final double speed;
  final bool natural;
  final bool enabled;
  const Touchpad({super.key, required this.speed, required this.natural, required this.enabled});

  @override
  State<Touchpad> createState() => _TouchpadState();
}

class _TouchpadState extends State<Touchpad> {
  final _pointers = <int, Offset>{};
  int _maxPointers = 0;
  DateTime _downAt = DateTime.now();
  double _travel = 0;
  DateTime? _lastTap;
  Offset? _lastTapAt;
  bool _dragArmed = false, _dragging = false;
  double _fx = 0, _fy = 0, _sx = 0, _sy = 0;

  static const _tapTime = Duration(milliseconds: 220);
  static const _tapSlop = 10.0;

  void _down(PointerDownEvent e) {
    if (!widget.enabled) return;
    _pointers[e.pointer] = e.localPosition;
    if (_pointers.length == 1) {
      _downAt = DateTime.now();
      _travel = 0;
      _maxPointers = 1;
      // Second tap right after a tap, at the same spot: moving now drags (left button held).
      _dragArmed = _lastTap != null &&
          _downAt.difference(_lastTap!) < const Duration(milliseconds: 300) &&
          (_lastTapAt! - e.localPosition).distance < 40;
    } else {
      _maxPointers = max(_maxPointers, _pointers.length);
    }
  }

  void _move(PointerMoveEvent e) {
    if (!widget.enabled || !_pointers.containsKey(e.pointer)) return;
    _pointers[e.pointer] = e.localPosition;
    final d = e.delta;
    _travel += d.distance;
    if (_pointers.length == 1 && _maxPointers == 1) {
      if (_dragArmed && !_dragging && _travel > _tapSlop) {
        _dragging = true;
        Core.button(0, true);
        HapticFeedback.selectionClick();
      }
      // Faster swipes go further (pointer acceleration).
      final gain = widget.speed * (0.7 + 0.22 * min(d.distance, 14));
      _fx += d.dx * gain;
      _fy += d.dy * gain;
      final ix = _fx.truncate(), iy = _fy.truncate();
      _fx -= ix;
      _fy -= iy;
      Core.move(ix, iy);
    } else if (_pointers.length == 2) {
      // Each pointer reports its own move: half of each makes the average of the two fingers.
      final k = widget.natural ? 1.0 : -1.0;
      _sy += d.dy / 2 * 4 * k;
      _sx -= d.dx / 2 * 4 * k;
      final iy = _sy.truncate(), ix = _sx.truncate();
      if (iy.abs() >= 1) {
        _sy -= iy;
        Core.wheel(iy);
      }
      if (ix.abs() >= 1) {
        _sx -= ix;
        Core.wheel(ix, horizontal: true);
      }
    }
  }

  void _up(PointerEvent e) {
    if (!_pointers.containsKey(e.pointer)) return;
    _pointers.remove(e.pointer);
    if (_pointers.isNotEmpty) return;
    final quick = DateTime.now().difference(_downAt) < _tapTime && _travel < _tapSlop * _maxPointers;
    if (_dragging) {
      Core.button(0, false);
      _dragging = false;
      _lastTap = null;
    } else if (quick) {
      final id = switch (_maxPointers) { 1 => 0, 2 => 1, _ => 2 };
      Core.click(id);
      HapticFeedback.lightImpact();
      _lastTap = _maxPointers == 1 ? DateTime.now() : null;
      _lastTapAt = e.localPosition;
    }
    _dragArmed = false;
    _sx = _sy = 0;
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    return Listener(
      onPointerDown: _down,
      onPointerMove: _move,
      onPointerUp: _up,
      onPointerCancel: _up,
      behavior: HitTestBehavior.opaque,
      child: Container(
        decoration: K.panel(context),
        alignment: Alignment.center,
        padding: const EdgeInsets.all(24),
        child: Text(
          widget.enabled
              ? 'Glide to move  ·  tap to click\nTwo fingers: scroll or right-click\nDouble-tap and hold to drag'
              : 'Not connected',
          textAlign: TextAlign.center,
          style: TextStyle(color: s.onSurface.withValues(alpha: 0.35), height: 1.6),
        ),
      ),
    );
  }
}

/// A big mouse button that stays pressed while the finger is down (so it can hold for a drag too).
class MouseButton extends StatelessWidget {
  final String label;
  final int id;
  final bool enabled;
  const MouseButton({super.key, required this.label, required this.id, required this.enabled});

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    return Listener(
      onPointerDown: enabled ? (_) { Core.button(id, true); HapticFeedback.lightImpact(); } : null,
      onPointerUp: enabled ? (_) => Core.button(id, false) : null,
      onPointerCancel: enabled ? (_) => Core.button(id, false) : null,
      child: Container(
        height: 56,
        decoration: K.panel(context),
        alignment: Alignment.center,
        child: Text(label, style: TextStyle(fontWeight: FontWeight.w600, color: s.onSurface.withValues(alpha: enabled ? 1 : 0.4))),
      ),
    );
  }
}
