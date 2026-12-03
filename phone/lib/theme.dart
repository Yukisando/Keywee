import 'package:flutter/material.dart';

/// The logo's colours: navy outline, kiwi brown, cream key cap, beak yellow, and the mint of the first round logo.
class K {
  static const navy = Color(0xFF1F2350);
  static const brown = Color(0xFFB86F4E);
  static const cream = Color(0xFFFBF3EE);
  static const yellow = Color(0xFFF2B440);
  static const mint = Color(0xFFC7E9E1);
  static const green = Color(0xFF2EA84A);

  static ThemeData theme(Brightness b) {
    final dark = b == Brightness.dark;
    final scheme = ColorScheme.fromSeed(
      seedColor: brown,
      brightness: b,
      primary: dark ? yellow : navy,
      onPrimary: dark ? navy : cream,
      secondary: brown,
      surface: dark ? const Color(0xFF15182F) : cream,
      onSurface: dark ? cream : navy,
      surfaceContainerHighest: dark ? const Color(0xFF242848) : Colors.white,
    );
    final base = ThemeData(colorScheme: scheme, useMaterial3: true, fontFamily: 'Cooldown');
    return base.copyWith(
      scaffoldBackgroundColor: scheme.surface,
      textTheme: base.textTheme.apply(bodyColor: scheme.onSurface, displayColor: scheme.onSurface),
      filledButtonTheme: FilledButtonThemeData(
          style: FilledButton.styleFrom(
              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
              padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 14))),
      snackBarTheme: const SnackBarThemeData(behavior: SnackBarBehavior.floating),
    );
  }

  /// Card-like surface with the logo's thick rounded outline feel.
  static BoxDecoration panel(BuildContext c, {Color? color}) {
    final s = Theme.of(c).colorScheme;
    return BoxDecoration(
      color: color ?? s.surfaceContainerHighest,
      borderRadius: BorderRadius.circular(24),
      border: Border.all(color: s.onSurface.withValues(alpha: 0.85), width: 2.5),
    );
  }
}
