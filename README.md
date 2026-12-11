# Burmese Voice Keyboard (မြန်မာစကား ကီးဘုတ်)

Compact, fully offline **Burmese + English Voice & Touch Keyboard** for Android (`minSdk 26`, `targetSdk 35`), developed by **targetmathematics**.

All speech-to-text processing runs **100% offline on-device** via ONNX Runtime — no internet connection or cloud API required.

---

## Features

- **100% Offline Burmese + English Speech-to-Text:**
  - Powered by **Nara SAR** (INT8 quantized ONNX acoustic model + 6-gram bilingual language model).
  - Preserves spoken **English words** in original English (`Facebook`, `meeting`, `computer`, `WiFi`, `OK`, etc.) without forcing Burmese phonetic transliteration.
  - Pre-warmed ONNX session & live phrase-by-phrase streaming dictation with 60 Hz high-pass noise filtering and adaptive speech-band VAD.
  - An offline English lexicon guides ambiguous spellings. Contextual checks correct common English misrecognitions and Burmese particles before inserting each speech segment.
- **Compact & Responsive Keyboard UI:**
  - Sleek low-profile Burmese Unicode, Shifted Burmese, English QWERTY, and Symbols layouts.
  - Tactile **key vibration** + **key click sound** (automatically respects Silent/Vibrate mode).
  - Smooth **press-and-hold continuous Backspace (`⌫`)** with progressive repeat acceleration.
  - Standalone full-height practice scratchpad flush with the keyboard.

---

## Prebuilt APK

[Download the latest signed Burmese Voice Keyboard APK](https://github.com/targetmathematics01/burmese-voice-keyboard/releases/latest/download/Burmese-Voice-Keyboard.apk). See [GitHub Releases](../../releases) for version history.

---

## Building from Source

1. Download `Burmese-Voice-Keyboard.apk` from [Releases](../../releases) and extract its Nara SAR model assets into the install-time asset pack if they are missing:
   ```bash
   mkdir -p nara_pack/src/main/assets/nara
   unzip -p Burmese-Voice-Keyboard.apk assets/nara/acoustic.onnx > nara_pack/src/main/assets/nara/acoustic.onnx
   unzip -p Burmese-Voice-Keyboard.apk assets/nara/language.lm > nara_pack/src/main/assets/nara/language.lm
   ```
2. Ensure Android SDK Platform `35`, Build Tools `36.0.0`, and JDK 11+ are installed (`ANDROID_HOME` and `JAVA_HOME`).
3. Build a **Google Play Android App Bundle (`.aab`)** with `:app` + `install-time` `:nara_pack`:
   ```bash
   ./build-aab.sh
   ```
   The bundle is written to `build/Burmese-Voice-Keyboard.aab` (or open in Android Studio and run `./gradlew :app:bundleRelease`).
4. Or build a **standalone signed APK** for direct sideloading / GitHub Releases:
   ```bash
   ./build-apk.sh
   ```
   The signed APK is written to `build/Burmese-Voice-Keyboard.apk`.

---

## Publishing a Release

Push the source tag that matches the signed APK's version and run the publisher with the APK and release notes.

```bash
bash publish-release.sh build/Burmese-Voice-Keyboard.apk release-notes.md
```

The publisher reads the APK version and uses this repository for each release.

---

## Developer & License

- **Developer:** [targetmathematics](https://github.com/targetmathematics01)
- **License:** [MIT License](LICENSE) for the Android keyboard application source code.
- **Third-Party Components:** Nara SAR / Meta omniASR-CTC-300M (Apache-2.0) and Microsoft ONNX Runtime (MIT); see `app/src/main/assets/licenses/`.
