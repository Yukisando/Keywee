# Keywee for Android

The phone side of Keywee: touchpad, keyboard and shared clipboard for PCs running Keywee for Windows.
How to use it: see the [main README](../README.md#your-phone-android).

- Flutter UI in `lib/` (touchpad, keyboard, pairing, settings).
- Kotlin in `android/app/src/main/kotlin/fr/coldsnap/keywee/`: the encrypted link to the PCs (`Protocol.kt`,
  `PcLink.kt`, same protocol as `Link.cs` / `PhoneHub.cs` on the PC), the background service that keeps it up,
  the clipboard (`ClipboardBridge.kt`, `ClipActivities.kt`) and the self-updater (`Updater.kt`).
- Build: `flutter build apk`. Release builds are signed with the key in the ship vault
  (`android/fr.coldsnap.keywee`); CI gets it from the `KEYWEE_KEYSTORE_*` secrets.

Glide typing uses `android/app/src/main/assets/words.txt`, built from FrequencyWords by Hermit Dave
(github.com/hermitdave/FrequencyWords, CC BY-SA 4.0): the 45,000 most common French and 35,000 most common
English words, plain letters only, with how common each is.
