# Burmese Voice Keyboard (မြန်မာစကား ကီးဘုတ်)

Compact **Burmese + English Voice & Touch Keyboard** for Android (`minSdk 26`, `targetSdk 35`), developed by **targetmathematics**.

Default on-device speech-to-text runs **offline on your phone** via ONNX Runtime (Nara SAR) — no internet connection or cloud API key required. Optional **Raj-0.6B** offline model, **Android/Google Online SpeechRecognizer**, and **user-supplied Gemini AI (`AI +`)** modes are also supported, along with automatic **GitHub Release update checks**.

---

## အသုံးပြုသူများ သိထားရန် — တာဝန်ယူမှုနှင့် တာဝန်မယူနိုင်သည့်အချက်များ (Burmese)

ဤကီးဘုတ်ကို ယုံကြည်စိတ်ချစွာ အသုံးပြုနိုင်ရန် Developer (**targetmathematics**) ဘက်မှ **တာဝန်ယူဆောင်ရွက်ထားသော အချက်များ** နှင့် **တာဝန်မယူနိုင်သော အချက်များ** ကို အောက်ပါအတိုင်း ရှင်းလင်းစွာ ဖော်ပြထားပါသည်။

### ၁။ Developer ဘက်မှ တာဝန်ယူသည့် အချက်များ (What We Guarantee)

- **လက်ဖြင့်စာရိုက်မှု ကိုယ်ရေးလုံခြုံမှု (Local Typing Privacy):**
  - ကီးဘုတ်ဖြင့် လက်ရိုက်သမျှ စာသားများ၊ clipboard နှင့် စကားဝှက် (`password`) များကို Developer ၏ server တစ်ခုခုသို့ လုံးဝ ပေးပို့သိမ်းဆည်းခြင်း (keylogging / analytics / telemetry / ads SDK) မရှိပါ (`android:allowBackup="false"`)။
  - စကားဝှက် (`password`) အကွက်များတွင် အသံရိုက်စနစ်ကို အလိုအလျောက် ပိတ်ထားပါသည်။
- **Offline အသံရိုက်စနစ် (On-Device Processing):**
  - Built-in **Nara SAR** နှင့် ရွေးချယ်ဒေါင်းလုဒ်ဆွဲနိုင်သော **Raj-0.6B** model များသည် အင်တာနက်မလိုဘဲ ဖုန်းအတွင်း၌သာ အသံကို စာပြောင်းပေးပါသည်။
- **Gemini API Key သိမ်းဆည်းမှု (Local Key Storage Only):**
  - Setup ထဲရှိ `AI +` တွင် User ကိုယ်တိုင်ထည့်သွင်းသော Gemini API key ကို ဤ App ၏ private storage (`SharedPreferences`) ထဲ၌သာ သိမ်းဆည်းထားပြီး Developer ထံသို့ ပေးပို့ခြင်း လုံးဝမရှိပါ။ `Key ဖျက်မည်` ဖြင့် အချိန်မရွေး ပြန်ဖျက်နိုင်ပါသည်။
- **ဖိုင်စစ်ဆေးမှုနှင့် Open-Source ပွင့်လင်းမြင်သာမှု (Integrity & Transparency):**
  - Optional **Raj-0.6B** model ဖိုင်များကို SHA-256 checksum/size ဖြင့် စစ်ဆေးပြီး In-App Updater APK များကို file size နှင့် ZIP/APK header integrity စစ်ဆေးပြီးမှ Android system installer ဖြင့် တင်ပေးပါသည်။
  - Source code တစ်ခုလုံးကို MIT License ဖြင့် ဤ GitHub repository တွင် ပွင့်လင်းမြင်သာစွာ ထုတ်ပြန်ထားပါသည်။
- **အလိုအလျောက် Update စစ်ဆေးမှု (Auto-Update Check & Reminder):**
  - App ဖွင့်တိုင်း GitHub Releases (`releases/latest`) တွင် ဗားရှင်းအသစ် ရှိ/မရှိ အလိုအလျောက် စစ်ဆေးပြီး ဗားရှင်းအသစ်ရှိပါက **အသိပေးစာ (Update Reminder Dialog)** နှင့် `Update ●` ခလုတ်ဖြင့် အသိပေးပါသည်။ Update တင်/မတင်ကို User ကိုယ်တိုင်သာ ရွေးချယ်ဆုံးဖြတ်ရပါသည်။

### ၂။ Developer ဘက်မှ တာဝန်မယူသည့် အချက်များ (What We Do NOT Take Responsibility For)

- **Online Voice (Google) နှင့် Gemini AI ဝန်ဆောင်မှုများ၏ Data / Privacy / ကုန်ကျစရိတ်:**
  - အင်တာနက်ဖွင့်ထားစဉ် Android **Google SpeechRecognizer** ကို အသုံးပြုပါက အသံဒေတာကို Google ၏ Speech service ထံ Android system မှတစ်ဆင့် ပေးပို့မည်ဖြစ်ပြီး Google ၏ Privacy Policy အတိုင်းသာ ဖြစ်ပါသည်။
  - User ကိုယ်တိုင်ထည့်သော API key ဖြင့် **Gemini AI (`AI +`)** ကို အသုံးပြုပါက အသံနှင့် context စာသားကို Google Gemini API ထံ တိုက်ရိုက်ပို့ဆောင်ပါသည်။ **Free-tier key** သုံးပါက Google က ၎င်း၏ AI တိုးတက်စေရန် အသံဒေတာကို အသုံးပြု/လူဖြင့်စစ်ဆေးနိုင်သောကြောင့် **လျှို့ဝှက်စကားများ မပြောရန်** သတိပြုပါ။ Paid-tier API key ၏ ကုန်ကျစရိတ်၊ quota ကန့်သတ်ချက်၊ key ပေါက်ကြားမှု သို့မဟုတ် Google API ပြတ်တောက်/ပိတ်ဆို့မှုများအတွက် Developer မှ တာဝန်မယူပါ။
- **အသံနှင့် စာလုံးပေါင်း တိကျမှန်ကန်မှု (Speech & Correction Accuracy):**
  - Offline (Nara / Raj) နှင့် Online (Google / Gemini) စာပြောင်းရလဒ်များ၊ အသံထွက်မှားယွင်းမှုများ သို့မဟုတ် contextual spell-check ပြင်ဆင်ချက်များ 100% အမြဲမှန်ကန်မည်ဟု အာမမခံပါ။ ငွေကြေး၊ ဆေးပညာ၊ ဥပဒေ သို့မဟုတ် အရေးကြီးစာသားများ မပို့မီ **User ကိုယ်တိုင် ပြန်လည်စစ်ဆေးရန်** တာဝန်ရှိပါသည်။
- **စက်ပစ္စည်း၊ ROM နှင့် တတိယအဖွဲ့အစည်း ဝန်ဆောင်မှုများ (Device, OS/ROM & Network Limits):**
  - ဖုန်း Hardware/RAM/Storage မလုံလောက်မှု (ဥပမာ Raj-0.6B ~847 MB model ဒေါင်းလုဒ်နှင့် RAM သုံးစွဲမှု)၊ ဖုန်းတစ်လုံးချင်းစီ၏ OS/ROM ကန့်သတ်ချက်၊ မိုဘိုင်း/Wi-Fi data ကုန်ကျစရိတ်နှင့် GitHub / Hugging Face / Google server ပြတ်တောက်မှုများကြောင့် ဖြစ်ပေါ်သော နှောင့်နှေးမှု/ချို့ယွင်းမှုများအတွက် Developer မှ တာဝန်မယူပါ။
- **တရားဝင် Download အရင်းအမြစ်နှင့် "AS IS" စည်းကမ်း (MIT License):**
  - တရားဝင် signed APK ကို ဤ GitHub Repository (`targetmathematics01/burmese-voice-keyboard`) မှသာ ဒေါင်းလုဒ်ဆွဲပါ။ ပြင်ပ website/channel များမှ ပြုပြင်ထားသော APK များကြောင့် ဖြစ်ပေါ်လာသော ပြဿနာများကို တာဝန်မယူပါ။
  - MIT License အရ ဤဆော့ဖ်ဝဲကို **"AS IS" (လက်ရှိအတိုင်း)** ပံ့ပိုးထားခြင်းဖြစ်ပြီး အသုံးပြုမှုကြောင့် တိုက်ရိုက် သို့မဟုတ် သွယ်ဝိုက်ဖြစ်ပေါ်လာနိုင်သော မည်သည့်ဆုံးရှုံးမှုအတွက်မဆို Developer မှ ဥပဒေကြောင်းအရ တာဝန်မခံပါ။

---

## Privacy, Responsibility & Disclaimer (English)

- **What we guarantee:** Zero keylogging, analytics, or telemetry; password fields automatically disable voice input; Nara SAR and optional Raj-0.6B run locally on-device; your optional Gemini API key is stored only in private `SharedPreferences` on your device and never sent to the developer; Raj-0.6B assets verify SHA-256 checksums and in-app updates verify file integrity before invoking the Android package installer; full source code is published under the MIT License; Setup automatically checks GitHub Releases (`releases/latest`) on launch and prompts you with an update reminder when a newer version is available.
- **What we are NOT responsible for:** Audio sent to Google's built-in SpeechRecognizer or Google Gemini API (under Google's terms/privacy policy, including free-tier human review and paid-tier billing/quotas); 100% accuracy of voice transcription or contextual corrections (always review critical messages before sending); mobile/Wi-Fi data usage, device RAM/storage limits, OEM ROM quirks, or third-party service outages (Google, Hugging Face, GitHub); modified APKs downloaded outside this repository; or any damages under the MIT License **"AS IS"** warranty.

---

## Features

- **Offline + Optional Hybrid Burmese & English Speech-to-Text:**
  - Built-in **Nara SAR** (INT8 quantized ONNX acoustic model + 6-gram bilingual language model), optional **Raj-0.6B** on-device ASR (~847 MB download), Android live direct-mic **Google SpeechRecognizer**, and optional **Gemini AI (`AI +`)** audio transcription with speed modes (`အမြန်` / `မှန်+မြန်` / `အတိအကျ`).
  - Preserves spoken **English words** in original English (`Facebook`, `meeting`, `computer`, `WiFi`, `OK`, etc.) without forcing Burmese phonetic transliteration.
  - Contextual fixes for English misrecognitions and Burmese particles before inserting each speech segment.
- **Compact & Responsive Keyboard UI:**
  - Dual **Burmese Unicode** & **ZawCode** layouts, English QWERTY, 2-page Symbols, bilingual emoji picker, spacebar slide cursor, spell-check red-underline suppression (Android 12+), tactile feedback, and continuous Backspace (`⌫`) repeat.
  - Built-in GitHub Releases auto-update checker & reminder dialog in Setup.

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
