# JomBantu (贴心助手) — Screen-Aware Multilingual AI Phone Companion for Malaysian Seniors

> **Built with ILMUcode for the YTL AI Labs `ILMUcode: Jom Bina` Hackathon**  
> Powered end-to-end by Malaysia's sovereign **ILMU Multimodal Stack** (`ilmu-glm-5.3`, `ilmu-glm-5.3-flash`, `ilmu-mini-v3.3`, `ilmu-vision-v1.3`, `ilmu-asr-v4.2`, `ilmu-tts-v2.1`).

- **Live Web Demo & APK Portal**: https://jombantu-ilmu.jombantu-cloud.workers.dev
- **Download Signed Android APK (v1.0, Key-Free Proxy Build)**: https://github.com/liangquan7/jombantu/releases/latest/download/JomBantu-v1.0.apk
- **GitHub Repository**: https://github.com/liangquan7/jombantu
- **Demo Video (1m 45s Real-Device Walkthrough)**: https://drive.google.com/file/d/1VqBbut4C6yClXcXiDfLHRyuo2f4DQAMO/view?usp=sharing

---

## 1. The Real Problem & Our Real User

Millions of middle-aged and elderly Malaysians use smartphones daily yet struggle whenever an app, utility bill, hospital SMS, or social platform appears in unfamiliar **English** or **Bahasa Melayu**, or hides actions behind complex modern icons:
- **Posting or sharing on Facebook / WhatsApp**: Seniors want to share family updates, but cannot locate small composer controls or get stuck mid-flow.
- **Language & Digital Literacy Gap**: Electricity bills (TNB), clinic appointments, and government portals mix Bahasa Melayu and English terminology.
- **Password Fatigue & Cloud Distrust**: Many seniors do not know password managers exist, reuse weak passwords, or write passwords on paper — and strongly prefer keeping credentials **strictly on their own phone rather than in the cloud**.
- **TAC / APK Scam Vulnerability**: Fraudulent messages impersonating banks or prizes frequently trick seniors into sharing TAC/OTP codes or sideloading malicious `.apk` files.

**JomBantu ("Let's Help" / 贴心助手)** acts like a patient grandchild sitting beside them: watching the screen only when asked, translating unfamiliar text in place (including Canvas-rendered books, PDFs, and photo flyers), drawing a **touch-passthrough pulsing red box** right over the next button to tap while speaking warm step-by-step voice instructions in **Mandarin (中文), Bahasa Melayu, or English**, automatically pausing on banking/password screens, and generating hardware-encrypted **100% offline passwords** when creating accounts.

### Real-User Testing & Iteration Log
- **Participant profile**: An Indian-Malaysian senior neighbor ("Uncle", 60s, English-speaking Android user; anonymized, tested in person with prior verbal informed consent; zero personal data, NRIC, balances, real payment credentials, or identifying details recorded or published, in compliance with Malaysia PDPA).
- **Tasks tested**:
  1. **Booking a ride on Grab** *(shown in Demo Video `01:15–01:29`)*: Guided step-by-step via voice + touch-passthrough pulsing red box from tapping search and entering a destination to confirming the pickup point and reaching ride confirmation.
  2. **Paying a TNB electricity bill inside Touch 'n Go eWallet**: Triggered JomBantu's **Safe-by-Default Privacy Shield** *(shown in Demo Video `00:57–01:05`)*, walked through explicitly opting in via **Setup → Redacted E-Wallet / Banking Assist** (keeping RM balances, phone numbers, NRIC, typed inputs, screenshots, and PIN/password screens permanently protected), and navigated the TNB bill-payment flow smoothly.
- **Observed friction & code changes made**:
  - **Stopping voice guidance mid-flow (Grab test)**: Once the participant reached what he needed mid-guidance, he was unsure how to turn off the ongoing voice guidance. We added a prominent green **`✓ Done`** button directly on the floating guidance card (`FloatingOverlayService.kt`) so seniors can finish and dismiss guidance cleanly with one tap.
  - **Privacy consent in financial apps (TNG eWallet → TNB bill test)**: Verified that default strict blocking protected the e-wallet until the user explicitly opted in to **Redacted E-Wallet / Banking Assist**; after consenting, navigating to TNB bill payment proceeded smoothly with zero confusion.
  - **Onboarding language & live-screen stability**: Added an **in-dialog ZH/BM/EN language switcher** on the first-launch privacy consent dialog for seniors on English-locale phones, plus **Canvas/e-book full-page Vision translation** and **local zero-token page-change detection** so rotating ad banners on Touch 'n Go never interrupt voice playback while single-Activity tab switches (e.g., Facebook Profile) advance immediately.
- **Direct user feedback** *(spoken in English, paraphrased from session)*:
  > *"With this app, I can easily find whatever I'm looking for."*

---

## 2. Core Features (Mapped to Judging Criteria)

### A. Real-Time Step-by-Step Voice + Pulsing Red-Box Guidance
- **Floating Helper Bubble ("帮我 / Bantu / Help")** stays accessible over any app (`SYSTEM_ALERT_WINDOW`), expanding into a 4-tile senior action panel (**Voice Guide**, **Explain Screen**, **Translate Screen**, **Password Vault**).
- Seniors speak their goal naturally in ZH/BM/EN/Manglish via **`ilmu-asr-v4.2`** (or chat on the Home screen / open the dedicated **Instant Scam Check** dialog).
- **Dual-Window Touch-Passthrough Overlay**: Highlights the exact button to tap with a pulsing red rounded box + directional arrow (`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`, respecting Android 12+ `maximumObscuringOpacityForTouch` opacity rules) so the senior's tap passes **straight through** to the underlying app. The draggable guidance card offers **`🔊 Replay`**, **`⏭ Next`**, and a green **`✓ Done`** button (plus a compact top-right `✕` close button).
- **Snappy Event-Driven Progression**: Detects real clicks, tab selections (`TYPE_VIEW_SELECTED`), pane changes, and substantial structural page transitions (`650ms` settle / `1500ms` cap, ignoring rotating ad carousels and OS screenshot/screen-recorder overlays), stops stale speech immediately on navigation, and uses a `3.2s` cloud TTS fast-fallback threshold so guidance never hangs in silence.

### B. One-Tap In-Place Screen Translation + Dual-Layer Malaysian Scam Guard
- Batch-translates visible screen text into **中文 / Bahasa Melayu / English** via **`ilmu-mini-v3.3`** (with automatic `ilmu-glm-5.3-flash` fallback) and an on-device per-node LRU cache so repeated texts never burn duplicate tokens. When the central body area exposes no readable text (Canvas-rendered e-book readers, PDFs, or photo flyers), automatically routes through the privacy-shield-guarded **`ilmu-vision-v1.3`** full-page translator.
- Renders high-contrast emerald translation badges directly over the corresponding UI bounds (auto-clearing on scroll/tap, with vertical collision avoidance and rotation-safe layout) plus a scrollable summary card, and speaks via `ilmu-tts-v2.1` (switchable 2 female / 2 male voices defaulting to gentle female `nova`, on-device short-phrase disk cache + instant offline Android `TextToSpeech` fallback at `0.85x` senior-friendly speed).
- **Dual-Layer Malaysian Scam Guard (Offline-First + Cloud AI)**: Runs an instant offline pattern engine BEFORE any cloud call (across Guidance, Translate, Explain, and the Home **Instant Scam Check** dialog) covering **7 high-frequency Malaysian scam categories** with category-specific trilingual warnings and clause-scoped negation (so legitimate bank `"Don't share your OTP"` / `"Jangan kongsi kod TAC"` reminders never false-alarm):
  1. TAC / OTP / verification & security code requests (ZH/BM/EN)
  2. Malicious `.apk` sideload links
  3. Macau-scam authority impersonation (`PDRM / LHDN / Bank Negara / court` + nearby arrest/freeze/transfer threat)
  4. PosLaju / courier RM1–RM2 parcel-fee phishing
  5. Fake Malaysian government-aid links (`STR / MyKasih / SARA / eMadani`, excluding official `.gov.my` domains)
  6. Guaranteed-profit investment & task-brushing scams
  7. Fake cash-prize wins & account-suspended threats

### C. Malaysian Banking, PII Redaction & Password Privacy Shield ("Eyes Closed" Mode)
- Automatically detects Malaysian financial apps (**Maybank MAE, Touch 'n Go eWallet, CIMB Octo, Public Bank, Hong Leong Connect, RHB, AmBank, Bank Islam, Boost, DuitNow**, etc.), banking domains inside verified browsers (explicitly excluding messaging/SMS apps so phishing texts mentioning `maybank2u` still reach Scam Guard), active PIN/Secure2u approval prompts & `0..9` PIN keypads, and any focused editable password input.
- **Clear boundary, everywhere**: **Screenshots are always blocked** in banking contexts (native apps and browser banking sites alike — no API 30+ capture is ever taken there, even in split-screen), and **Autofill is always blocked** on banking apps and banking web domains regardless of any opt-in. The optional Financial Assist mode below operates strictly on the redacted UI tree (button labels only), never on typed inputs or screenshots.
- **Safe-by-Default + Optional Redacted Financial Assist Mode**: Banking & e-wallet apps are **strictly blocked by default**. Seniors who want UI-button guidance inside Touch 'n Go or banking apps (e.g., finding *Bills*, *Scan*, *Transfer*, *BUDI MADANI*, or *Reload*) can explicitly opt in via a confirmation dialog in **Setup (设置)**. Even when enabled, **4 permanent guardrails remain locked ON**:
  1. **Financial-Grade On-Device Redaction (`Redactor.scrubFinancial`)**: Automatically strips balances/currency amounts (`[RM]`), phone numbers (`[PHONE]`), emails (`[EMAIL]`), Malaysian NRIC (`[IC]`), TAC/OTP codes (`••••`), and 9+ digit account/card/IBAN numbers (`[NUM]`) while preserving prices, postcodes, and ISO timestamps before anything leaves the device.
  2. **Typed Inputs Never Leave the Device**: Editable input fields (`isEditable == true`) never export text (only a boolean `filled` indicator).
  3. **Zero Screenshots in Financial Apps**: API 30+ screen capture stays 100% disabled inside banking/e-wallet packages (UI-tree buttons only).
  4. **Permanent Password/PIN/Secure2u Block**: Focused editable password fields, 6-digit PIN keypads/prompts, and Secure2u approval screens remain 100% blocked at all times.
- A trilingual **First-Launch Privacy Consent** dialog (with an inline **中文 / BM / EN** switcher) explains all cloud pathways and the 100% offline vault upfront, supports persisted **Offline Vault Only** mode, and allows consent review/revocation anytime in Setup.

### D. 100% Offline Hardware-Encrypted Password Assistant (Zero Cloud)
- **Dual-Mode Account Registration Support**:
  1. **Official Android `AutofillService` (`ElderAutofillService`)**: Binds credentials strictly to exact package names or verified browser `web:<domain>` keys (exact package-ID allowlist for 15 major browsers; APK signing-certificate pinning is planned for Play Store distribution), returns `EXTRA_AUTHENTICATION_RESULT` via dedicated `AutofillAuthActivity`, distinguishes registration forms from standard logins/password-change forms, gates Autofill saves on system auth or a registered local Vault PIN, and offers one-tap 16-char unambiguous random passwords (**~95.6 bits entropy**) or 3-word Malaysian passphrases (**~38.6 bits entropy**) deduplicated locally on save.
  2. **Floating Bubble Quick Vault Action**: One tap from the floating bubble opens the Vault with a cold-start-safe quick-generate card for the foreground app and clears the filter cleanly once done.
- **Zero-Cloud Security**: Encrypted exclusively in `filesDir/vault_encrypted.bin` using **AndroidKeyStore `AES-256-GCM` on-device encryption** with `android:allowBackup="false"`, synchronized atomic `fsync` writes, and `FLAG_SECURE` screen-capture protection on the Vault tab and `AutofillAuthActivity` — plaintext passwords never touch any network, cloud TTS, or external server.
- **Biometric + Local PIN Unlock**: Protected by `BiometricPrompt` (cancel returns cleanly to locked state) with a salted `PBKDF2-HMAC-SHA256` 4-digit PIN fallback (5-attempt exponential lockout backoff, blocked from bypassing existing vaults without prior auth), **repository-owned 60-second background auto-lock** (covering both `MainActivity` and `AutofillAuthActivity` unlocks, plus immediate lock on non-config-change Activity destroy), Android 13+ sensitive clipboard masking with **SHA-256 hash-verified 60-second auto-clear plus automatic foreground sweep on return** (never clearing newer text the user copied), corrupted-vault backup & reset recovery, and **Offline Encrypted Recovery Codes** (`JOMBANTU-BACKUP-V1:...`, minimum 8-char passphrase with one-tap generator).

### E. Built-In Practice Sandbox + Browser Live Phone Simulator
- **In-App Practice Sandbox** inside the Android APK lets seniors (and judges testing without enabling system-wide Accessibility permissions) safely practice Facebook posting, BM/EN notice translation, scam detection, and local password generation with real ILMU API calls — plus seamless offline fallback scenarios if network connectivity drops during a demo.
- **Web Interactive Simulator (`cloud/`)** provides an instant zero-install browser experience (Chrome/Safari compatible) for laptop/Mac reviewers alongside the signed Android APK download.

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
        Flash["ilmu-glm-5.3-flash\n(UI-Tree Step Planner)"]
        Mini["ilmu-mini-v3.3\n(Fast Batch Screen Translator)"]
        Vision["ilmu-vision-v1.3\n(Compressed JPEG Screen Fallback)"]
        Chat["ilmu-glm-5.3\n(Warm Elder Companion Chat)"]
        TTS["ilmu-tts-v2.1\n(Natural Voice Synthesis)"]
    end

    User -->|Voice / Tap| Bubble
    Bubble -->|Audio .m4a| Proxy --> ASR
    Acc -->|Redacted UI Nodes| Proxy --> Flash
    Acc -->|Redacted UI Nodes| Proxy --> Mini
    Acc -->|On-Demand <=720px JPEG| Proxy --> Vision
    Bubble -->|Companion Chat| Proxy --> Chat
    Flash & Vision -->|Target Node / Box + Spoken Hint| Overlay
    Mini -->|In-Place Badges| Overlay
    Flash & Chat -->|Instruction Text| Proxy --> TTS -->|MP3 + Disk Cache + Offline Fallback| User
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
1. **Download & Install Signed Release APK**: Download `JomBantu-v1.0.apk` from **GitHub Releases** and install on your Android device *(Note for Malaysia devices with Google Play Protect Enhanced Fraud Protection: installing accessibility APKs via USB `adb install JomBantu-v1.0.apk` bypasses file-manager sideload blocks cleanly)*.
2. **Open JomBantu → `Setup (设置)` Tab** and follow the guided cards:
   - **Step 1**: Grant **Microphone** permission.
   - **Step 2**: Grant **Display Over Other Apps** (Overlay) permission.
   - **Step 3 *(Android 13+ only)***: Tap *Open Settings* → tap `⋮` (top-right in App Info) → tap **Allow restricted settings** (required by Android 13+ for sideloaded accessibility apps).
   - **Step 4**: Enable **JomBantu** inside **Accessibility Settings**.
   - **Step 5 *(Optional)***: Select **JomBantu** as your **Autofill Service** for automatic account-creation password prompts.
3. *(Zero-Permission Tip)*: You can also test live ILMU translation, step-by-step guidance, scam warnings, and the password vault immediately inside the **`Practice (练习场)`** and **`Vault (密码箱)`** tabs without enabling Accessibility!

### Option 3: Build & Test Android APK from Source
1. Create `android/local.properties` (gitignored):
   ```properties
   sdk.dir=D\:\\AndroidSDK
   API_BASE_URL=https://jombantu-ilmu.jombantu-cloud.workers.dev/v1
   ```
   *(Release builds structurally inject an empty `ILMU_API_KEY` and route through the zero-key Cloudflare Worker proxy; optional `ILMU_API_KEY` in `local.properties` applies only to `debug` builds. For signed releases, provide `android/keystore.properties` — gitignored.)*
2. Run Unit Tests & Build APKs:
   ```bash
   cd android
   ./gradlew testDebugUnitTest   # JVM unit tests (PasswordGenerator, Redactor, Scam Guard)
   ./gradlew assembleRelease     # R8-minified signed Release APK
   ./gradlew assembleDebug       # Debug APK
   ```

### Option 4: Deploy Secure Cloudflare Worker Proxy + Live Portal
```bash
node cloud/test_static.js        # 150+ static security & JS behavioral regression checks
cd cloud
npx wrangler secret put ILMU_API_KEY
npx wrangler deploy
```

---

## 5. Repository Structure

- `android/` — Native Android app (Kotlin 2.2, AGP 9.4, Jetpack Compose, Material 3)
  - `JomBantuApplication.kt` — App-level `LanguageManager` initialization before any Service/Activity starts
  - `api/IlmuApiClient.kt` — Multimodal ILMU client (`chat`, `flash`, `mini`, `vision`, `asr`, `tts`) + cancellable OkHttp + LRU cache + verb-gated Scam Guard
  - `accessibility/` — `ElderAccessibilityService.kt` (UI tree indexing, Malaysian banking Privacy Shield, API 30+ screenshot gate) & `Redactor.kt` (on-device NRIC/TAC/account PII redaction)
  - `overlay/` — `FloatingOverlayService.kt` & `PassthroughHighlightView.kt` (3-window touch-passthrough highlight canvas, 4-state bubble, dynamic top/bottom guidance card)
  - `guidance/GuidanceController.kt` — Mutex-serialized event-driven multi-step guidance state machine
  - `translation/ScreenTranslator.kt` — One-tap screen translator with scroll-clear & screen-signature deduplication
  - `vault/` — `KeystoreVaultRepository.kt` (TEE AES-256-GCM + repository auto-lock), `ElderAutofillService.kt`, `AutofillAuthActivity.kt`, `BiometricAuthHelper.kt` (PIN backoff), `PasswordGenerator.kt`, `ClipboardSafetyHelper.kt`
  - `ui/` — Trilingual (`ZH` / `BM` / `EN`) WCAG-contrasted screens & offline-capable `SandboxScreen.kt`
  - `src/test/` — JVM JUnit 4 suites (`AutofillPolicyTest.kt`, `PasswordGeneratorTest.kt`, `RedactorAndScamTest.kt`, `TranslationNoiseFilterTest.kt`)
- `cloud/` — Hardened Cloudflare Worker (`src/worker.js` with route-model allowlist, strict JSON/TTS field filtering, real upstream `/api/health`, daily circuit breaker), interactive browser simulator (`src/ui.js`), `local_dev_server.py`, and `test_static.js` (150+ static & behavioral checks)
- `CLAUDE.md` — Architecture & engineering specification

---

## 6. Privacy, PDPA & Hackathon Compliance

- **Data Minimization & Zero Accounts**: JomBantu itself creates no user accounts, runs no analytics trackers, and stores no user database on any server. Passwords stay 100% on-device (`AndroidKeyStore` TEE AES-256-GCM, zero cloud or audio broadcast). When you actively tap Guide, Translate, Explain, Chat, or Voice, redacted screen/chat text (NRIC, TAC, emails, and long numbers masked on-device), optional voice audio (ASR), and non-banking fallback screenshots (with the top status/notification band and all editable input fields across visible split-screen windows masked out) are routed transiently via Cloudflare Workers to YTL ILMU Cloud for inference; typed input fields are never uploaded. *(Note: the free-tier Worker proxy uses in-isolate per-IP `100/min` + `800/day` limits and route-model allowlists with zero paid dependencies; production deployments can attach Cloudflare WAF Rate Limiting rules or Durable Objects for global cross-POP quotas.)*
- **Informed Real User Consent**: First-launch trilingual privacy consent dialog covering all cloud pathways (with an in-app **Review / Revoke Consent** option in Setup), plus explicit prior explanation and dummy credentials during real-user demos.
- **Built with ILMUcode**: Core Android and Cloud application modules were authored with **ILMUcode** (`ilmu-glm-5.3` / `ilmu-mini-v3.3` via Claude Code CLI).

### Credits & Third-Party Components
- **AI Platform & Coding Agent**: [YTL AI Labs — ILMU & ILMUcode](https://ilmu.ai) (`ilmu-glm-5.3`, `ilmu-glm-5.3-flash`, `ilmu-mini-v3.3`, `ilmu-vision-v1.3`, `ilmu-asr-v4.2`, `ilmu-tts-v2.1`)
- **Android Jetpack & Open-Source Libraries**: AndroidX Core, Lifecycle, Activity Compose, Jetpack Compose Material 3, AndroidX AppCompat, AndroidX Biometric (`Apache-2.0`), Square OkHttp 4.12 (`Apache-2.0`), Kotlin Coroutines (`Apache-2.0`), JUnit 4 (`EPL-1.0`)
- **Edge Runtime**: Cloudflare Workers / Wrangler (`Apache-2.0` / `MIT`), Claude Code CLI & Antigravity IDE (architecture planning, code review & build verification)
