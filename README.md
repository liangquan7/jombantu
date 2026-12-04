# JomBantu (贴心助手) — Screen-Aware Multilingual AI Phone Companion for Malaysian Seniors

> **Built with ILMUcode for the YTL AI Labs `ILMUcode: Jom Bina` Hackathon**  
> Powered end-to-end by Malaysia's sovereign **ILMU Multimodal Stack** (`ilmu-glm-5.3`, `ilmu-glm-5.3-flash`, `ilmu-vision-v1.3`, `ilmu-asr-v4.2`, `ilmu-tts-v2.1`).

- **Live Web Demo & APK Portal**: https://jombantu-ilmu.jombantu-cloud.workers.dev
- **Download Android APK (v1.0, Key-Free Proxy Build)**: https://github.com/liangquan7/jombantu/releases/latest/download/JomBantu-v1.0.apk
- **GitHub Repository**: https://github.com/liangquan7/jombantu

---

## 1. The Real Problem & Our Real User

Millions of middle-aged and elderly Malaysians use smartphones daily yet struggle whenever an app, utility bill, hospital SMS, or social platform appears in unfamiliar **English** or **Bahasa Melayu**, or hides actions behind complex modern icons:
- **Posting or sharing on Facebook / WhatsApp**: Seniors want to share family updates, but cannot locate small composer controls or get stuck mid-flow.
- **Language & Digital Literacy Gap**: Electricity bills (TNB), clinic appointments, and government portals mix Bahasa Melayu and English terminology.
- **Password Fatigue & Cloud Distrust**: Many seniors do not know password managers exist, reuse weak passwords, or write passwords on paper — and strongly prefer keeping credentials **strictly on their own phone rather than in the cloud**.
- **TAC / APK Scam Vulnerability**: Fraudulent messages impersonating banks or prizes frequently trick seniors into sharing TAC/OTP codes or sideloading malicious `.apk` files.

**JomBantu ("Let's Help" / 贴心助手)** acts like a patient grandchild sitting beside them: watching the screen only when asked, translating unfamiliar text in place, drawing a **touch-passthrough pulsing red box** right over the next button to tap while speaking warm step-by-step voice instructions in **Mandarin (中文), Bahasa Melayu, or English**, automatically pausing on banking/password screens, and generating hardware-encrypted **100% offline passwords** when creating accounts.

---

## 2. Core Features (Mapped to Judging Criteria)

### A. Real-Time Step-by-Step Voice + Pulsing Red-Box Guidance
- **Floating Helper Bubble ("帮我 / Bantu / Help")** stays accessible over any app (`SYSTEM_ALERT_WINDOW`).
- Seniors state their goal by voice (`ilmu-asr-v4.2`) or tap a preset task (e.g., *"Post on Facebook"*).
- **Dual-Window Touch-Passthrough Overlay**: Highlights the exact button to tap with a pulsing red rounded box + directional arrow (`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`, respecting Android 12+ `maximumObscuringOpacityForTouch` opacity rules) so the senior's tap passes **straight through** to the underlying app!
- **Event-Driven Progression**: Automatically detects window/click transitions (debounced `1200ms` with session-token cancellation and clickable-target validation) and guides the user step-by-step until completion.

### B. One-Tap In-Place Screen Translation + Scam & TAC Guard
- Batch-translates visible screen text into **中文 / Bahasa Melayu / English** via `ilmu-glm-5.3-flash` with an on-device per-node LRU cache so repeated texts never burn duplicate tokens.
- Renders high-contrast emerald translation badges directly over the corresponding UI bounds (with vertical collision avoidance and rotation-safe layout) and speaks the translated content via `ilmu-tts-v2.1` (12s fast timeout with instant offline Android `TextToSpeech` fallback at `0.85x` senior-friendly speed).
- **Scam & TAC Guard**: Automatically flags suspicious TAC/OTP requests, `.apk` sideload links, fake cash prizes, or "account suspended" threats with a bright red banner and spoken warning.

### C. Malaysian Banking & Password Privacy Shield ("Eyes Closed" Mode)
- Automatically detects Malaysian financial apps (**Maybank MAE, Touch 'n Go eWallet, CIMB Octo, Public Bank, Hong Leong Connect, RHB, AmBank, Bank Islam**, etc.) and any focused password input (`isPassword == true`).
- Double-checks live active window state both before hiding overlays and immediately prior to API 30+ screenshot capture to prevent mid-transition privacy races; refuses all reads and announces by voice when Privacy Shield is active.

### D. 100% Offline Hardware-Encrypted Password Assistant (Zero Cloud)
- **Dual-Mode Account Registration Support**:
  1. **Official Android `AutofillService` (`ElderAutofillService`)**: Distinguishes sign-up/registration forms from standard logins and offers one-tap 16-char unambiguous random passwords (~95.6 bits entropy) or 3-word Malaysian passphrases (128-word list + 4 digits + 2 symbols, ~44.7 bits entropy, e.g., `Aman-Kopi-Bunga-8492!@`) stored locally on save.
  2. **Floating Bubble Quick Vault Action**: One tap from the floating bubble generates, saves, or looks up credentials for the current foreground app.
- **Zero-Cloud Security**: Encrypted exclusively in `filesDir/vault_encrypted.bin` using an **Android Keystore `AES-256-GCM` hardware-backed master key** with `android:allowBackup="false"`, atomic `fsync` writes, and zero network code in `vault/`.
- **Biometric + Local PIN Unlock**: Protected by `BiometricPrompt` (fingerprint/face/device credential) with a salted `PBKDF2-HMAC-SHA256` 4-digit PIN fallback, Android 13+ sensitive clipboard masking with **hash-verified 60-second auto-clear**, and **Offline Encrypted Recovery Codes** (`JOMBANTU-BACKUP-V1:...`, minimum 8-char passphrase with one-tap generator) so seniors never lose passwords when changing phones.

### E. Built-In Practice Sandbox + Browser Live Phone Simulator
- **In-App Practice Sandbox** inside the Android APK lets seniors (and judges testing without enabling system-wide Accessibility permissions) safely practice Facebook posting, BM/EN notice translation, scam detection, and local password generation with real ILMU API calls.
- **Web Interactive Simulator (`cloud/`)** provides an instant zero-install browser experience for laptop/Mac reviewers alongside the signed Android APK download.

---

## 3. All-in-ILMU Sovereign Multimodal Architecture

```mermaid
flowchart TD
    User["Senior User (ZH / BM / EN / Manglish)"]
    Bubble["Floating Control Bubble & Home UI"]
    Acc["ElderAccessibilityService\n(UI Tree + API 30+ Screenshot + Privacy Shield)"]
    Overlay["Touch-Passthrough Canvas\n(Pulsing Red Box + Translation Badges + Scam Banner)"]
    Vault["100% Offline Password Vault\n(Android Keystore AES-256-GCM + AutofillService)"]
    Proxy["Cloudflare Worker Sovereign Proxy\n(/v1/* Rate-Limited, Zero Key Exposure)"]

    subgraph ILMU["YTL AI Labs — Sovereign ILMU Stack"]
        ASR["ilmu-asr-v4.2\n(Multilingual Speech-to-Text)"]
        Flash["ilmu-glm-5.3-flash\n(UI-Tree Step Planner & Batch Translator)"]
        Vision["ilmu-vision-v1.3\n(Compressed JPEG Screen Fallback)"]
        Chat["ilmu-glm-5.3\n(Warm Elder Companion Chat)"]
        TTS["ilmu-tts-v2.1\n(Natural Voice Synthesis)"]
    end

    User -->|Voice / Tap| Bubble
    Bubble -->|Audio .m4a| Proxy --> ASR
    Acc -->|Numbered UI Nodes| Proxy --> Flash
    Acc -->|On-Demand <=720px JPEG| Proxy --> Vision
    Bubble -->|Companion Chat| Proxy --> Chat
    Flash & Vision -->|Target Node / Box + Spoken Hint| Overlay
    Flash & Chat -->|Instruction Text| Proxy --> TTS -->|MP3 + Android TTS Fallback| User
    User <-->|Biometric / PIN + Autofill| Vault
```

---

## 4. Quick Start & Installation Guide

### Option 1: Try Instantly in Your Browser (Web Live URL / Local Dev)
Run the zero-dependency local dev server (or visit our deployed Cloudflare Worker Live URL):
```bash
# Uses ILMU_API_KEY from env or local config — never exposed to the browser
python cloud/local_dev_server.py
# Open http://localhost:8787
```

### Option 2: Install on an Android Phone (Android 8.0+ / API 26+)
1. **Download & Install APK**: Download the latest APK from **GitHub Releases** (or build `android/app/build/outputs/apk/debug/app-debug.apk`) and allow installation on your Android device.
2. **Open JomBantu → `Setup (设置)` Tab** and follow the guided cards:
   - **Step 1**: Grant **Microphone** permission.
   - **Step 2**: Grant **Display Over Other Apps** (Overlay) permission.
   - **Step 3 *(Android 13+ only)***: Tap *Open Settings* → tap `⋮` (top-right in App Info) → tap **Allow restricted settings** (required by Android 13+ for sideloaded accessibility apps).
   - **Step 4**: Enable **JomBantu** inside **Accessibility Settings**.
   - **Step 5 *(Optional)***: Select **JomBantu** as your **Autofill Service** for automatic account-creation password prompts.
3. *(Zero-Permission Tip)*: You can also test live ILMU translation, step-by-step guidance, scam warnings, and the password vault immediately inside the **`Practice (练习场)`** and **`Vault (密码箱)`** tabs without enabling Accessibility!

### Option 3: Build Android APK from Source
1. Create `android/local.properties` (gitignored):
   ```properties
   sdk.dir=D\:\\AndroidSDK
   API_BASE_URL=https://api.ilmu.ai/v1
   ILMU_API_KEY=your_ilmu_key_here
   ```
   *(When pointing `API_BASE_URL` to your deployed Cloudflare Worker `https://<your-worker>.workers.dev/v1`, `ILMU_API_KEY` can be left blank in the APK!)*
2. Build Debug APK:
   ```bash
   cd android
   ./gradlew assembleDebug
   ```

### Option 4: Deploy Secure Cloudflare Worker Proxy + Live Portal
```bash
cd cloud
npx wrangler secret put ILMU_API_KEY
npx wrangler deploy
```

---

## 5. Repository Structure

- `android/` — Native Android app (Kotlin 2.2, AGP 9.4, Jetpack Compose, Material 3)
  - `api/IlmuApiClient.kt` — Multimodal ILMU client (`chat`, `flash`, `vision`, `asr`, `tts`) + LRU cache + Scam Guard
  - `accessibility/ElderAccessibilityService.kt` — UI tree indexing, clickable parent inheritance, Malaysian banking Privacy Shield, API 30+ compressed screenshot capture
  - `overlay/` — `FloatingOverlayService.kt` & `PassthroughHighlightView.kt` (touch-passthrough red box & translation canvas)
  - `guidance/GuidanceController.kt` — Event-driven multi-step guidance state machine
  - `translation/ScreenTranslator.kt` — One-tap screen translator with screen-signature deduplication
  - `vault/` — `KeystoreVaultRepository.kt` (AES-256-GCM), `ElderAutofillService.kt`, `BiometricAuthHelper.kt`, `PasswordGenerator.kt`, `ClipboardSafetyHelper.kt`
  - `ui/` — Trilingual (`ZH` / `BM` / `EN`) senior-friendly screens & `SandboxScreen.kt`
- `cloud/` — Zero-dependency Cloudflare Worker (`src/worker.js`, `src/ui.js`) + `local_dev_server.py`
- `CLAUDE.md` — Architecture & engineering specification

---

## 6. Privacy, PDPA & Hackathon Compliance

- **Zero Personal Data Collection**: JomBantu does not operate any user database or analytics tracker. Passwords never leave the device (`AndroidKeyStore` AES-256-GCM).
- **Informed Real User Consent**: All Real User testing is conducted with explicit prior explanation and consent, using dummy credentials whenever demonstrating password generation.
- **Built with ILMUcode**: Core Android and Cloud application modules were authored with **ILMUcode** (`ilmu-glm-5.3` / `ilmu-mini-v3.3` via Claude Code CLI).

### Credits & Third-Party Components
- **AI Platform & Coding Agent**: [YTL AI Labs — ILMU & ILMUcode](https://ilmu.ai) (`ilmu-glm-5.3`, `ilmu-glm-5.3-flash`, `ilmu-vision-v1.3`, `ilmu-asr-v4.2`, `ilmu-tts-v2.1`)
- **Android Jetpack & Open-Source Libraries**: AndroidX Core, Lifecycle, Activity Compose, Jetpack Compose Material 3, AndroidX AppCompat, AndroidX Biometric (`Apache-2.0`), Square OkHttp 4.12 (`Apache-2.0`), Kotlin Coroutines (`Apache-2.0`)
- **Edge Runtime**: Cloudflare Workers / Wrangler (`Apache-2.0` / `MIT`), Claude Code CLI & Antigravity IDE (architecture planning, code review & build verification)
