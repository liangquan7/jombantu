# ILMUcode: Jom Bina Hackathon — ElderCompanion ("JomBantu" / 贴心助手) Build Spec

## 1. Mission & Official T&Cs Alignment
We are building **JomBantu (贴心助手)** — an **Android native (Kotlin + Jetpack Compose)** AI phone companion + **Interactive Web Live Demo & Proxy** for middle-aged and elderly Malaysians, powered end-to-end by **YTL AI Labs' sovereign ILMU multimodal stack**.

### Critical Hackathon Rules (from Official `ilmuhackathonterms.pdf`)
- **Deadline**: **8 Dec 2026, 11:59am MYT** (solo builder; target full completion on 7 Dec).
- **Judging Criteria**:
  - **Working product (40%)**: Runs reliably out of the box. Our **Live URL** will host BOTH an **Interactive Browser Phone Simulator** (for judges on laptops/Macs) AND the **Downloadable Signed Android APK + 3-Step Install Guide** (for real Android phone testing), backed by a hosted proxy so zero API key setup is required.
  - **Real-world usefulness (30%)**: Built for a specific **Real User** we know (Section 8.1), tested on their phone with informed consent (Section 16.1), collecting **zero sensitive personal data** (Section 16.2 / Malaysia PDPA).
  - **Creativity (20%)**: Hybrid UI-Tree + Vision screen awareness, touch-passthrough pulsing red-box guidance, real-time overlay translation, offline hardware-encrypted password assistant, Malaysian Banking Privacy Shield, and TAC/OTP Scam Guard.
  - **Demo & presentation (10%)**: ≤ 2-minute demo video + live demo readiness.
- **Language Requirement (Section 9.3)**:
  - All submission documentation, `README.md`, code comments, and demo video captions/narration **MUST be in English (or Bahasa Melayu)**.
  - Inside the app UI, support instant switching between **中文 (Mandarin)**, **Bahasa Melayu**, and **English** (defaulting easily for Mandarin-speaking seniors while serving all Malaysian seniors).
- **AI-Assisted Judging Readiness (Section 11.1.2)**:
  - Keep repository structure, commit history (1–8 Dec), architecture diagram, and `README.md` crystal-clear so both AI scoring tools and human reviewers can verify every feature immediately.
- **Zero Secrets in Repo (Section 17.6)**:
  - **NEVER** commit API keys, `local.properties`, `.env`, keystores, or any Real User personal data.
  - Credit all third-party open-source libraries and tools in `README.md` (Section 9.4).

---

## 2. Verified ILMU Multimodal API Contract (All 5 Models Tested `200 OK`)

Base URL (OpenAI-compatible): `https://api.ilmu.ai/v1`  
Auth header: `Authorization: Bearer <ILMU_API_KEY>`

| Role in App | Model ID | Endpoint | Notes |
| :--- | :--- | :--- | :--- |
| **UI-Tree Step Guidance & Screen Translation** | `ilmu-glm-5.3-flash` | `POST /v1/chat/completions` | 1M context, fast structured JSON output |
| **Ultra-Light Batch Text Translation** | `ilmu-mini-v3.3` | `POST /v1/chat/completions` | 200k context, lowest token cost |
| **Warm Malaysian Conversational Chat** | `ilmu-glm-5.3` | `POST /v1/chat/completions` | Understands Mandarin, BM, English, Manglish/Rojak |
| **Visual Screen Fallback (Icons/Images)** | `ilmu-vision-v1.3` | `POST /v1/chat/completions` | OpenAI `image_url` (`data:image/jpeg;base64,...`) |
| **Malaysian Multilingual Speech-to-Text** | `ilmu-asr-v4.2` | `POST /v1/audio/transcriptions` | `multipart/form-data` (`model`, `file`) -> `{"text": "..."}` |
| **Natural Voice Guidance (TTS)** | `ilmu-tts-v2.1` | `POST /v1/audio/speech` | JSON (`model`, `input`, `voice: "alloy"`) -> `audio/mpeg` |

*(Always include Android native `SpeechRecognizer` and slow-rate `TextToSpeech` `0.85f` as instant zero-latency / offline fallbacks!)*

---

## 3. Local Environment (Windows)
- **Android Studio**: `D:\androidstudio` (bundled JBR: `D:\androidstudio\jbr`)
- **Android SDK**: `D:\AndroidSDK` (`platform-tools\adb.exe`, `build-tools\36.0.0`, `platforms\android-37.0`)
- **Java**: Java 21 LTS (`21.0.9`)
- **Node.js & Python**: Installed (`node`, `python 3.13`)
- **Gradle Settings**:
  - `minSdk = 26`, `compileSdk = 36` (or `35`), `targetSdk = 35`
  - Store `sdk.dir=D\:\\AndroidSDK` and dev `ILMU_API_KEY` only in gitignored `android/local.properties`.

---

## 4. Critical Engineering Safeguards (Preventing the 5 Classic Android Bugs)

1. **Touch-Passthrough Highlight Layer (CRITICAL)**:
   - Split overlays into **two separate `WindowManager` views**:
     - `HighlightAndTranslationOverlay`: MUST set `FLAG_NOT_TOUCHABLE or FLAG_NOT_FOCUSABLE` so when the senior taps inside the flashing red box, the tap passes directly through to the underlying app (e.g., Facebook)! Clear highlight immediately on touch/window transition.
     - `FloatingControlBubble`: Compact draggable edge-snapping pill (`56dp`) with `FLAG_NOT_FOCUSABLE` that expands a clean action panel only when tapped.
2. **Anti-Self-Loop & Token Protection**:
   - In `ElderAccessibilityService`, **strictly ignore nodes where `packageName == context.packageName`** so the app never translates or analyzes its own floating bubbles.
   - Before calling `AccessibilityService.takeScreenshot()` (API 30+), hide overlays for `120ms`, capture & downscale to max width `720px` JPEG `60%`, then restore overlays.
   - Debounce UI changes (`1200ms`) and cache by `screenSignature = hash(packageName + visibleTexts)` so static screens never burn tokens repeatedly.
3. **Android 13+ "Restricted Settings" Onboarding + Built-in Sandbox Mode**:
   - Sideloaded APKs on Android 13+ require unlocking *App Info -> Allow restricted settings* before enabling Accessibility. Build a clear 3-step visual permission wizard with direct deep-link intents (`ACTION_APPLICATION_DETAILS_SETTINGS`, `ACTION_ACCESSIBILITY_SETTINGS`, `ACTION_MANAGE_OVERLAY_PERMISSION`).
   - Also build an **In-App Practice Sandbox** (simulated Facebook post screen, Malaysian utility/gov notice in BM/English, and sample account registration form) inside the app itself so judges or first-time seniors can test every AI feature **even before granting system-wide Accessibility permissions**!
4. **Dual-Mode Offline Password Assistant (100% On-Device)**:
   - Mode A: Standard Android `AutofillService` (`ElderAutofillService`) for system-detected sign-up/login forms.
   - Mode B (100% reliable across all apps): **Floating Bubble "Save / View Password for This App"** button — detects foreground app name/package, generates a strong readable password, encrypts via **Android Keystore AES-256-GCM** locally, copies to clipboard with Android 13+ sensitive flag & 60s auto-clear, and unlocks inside the app via `BiometricPrompt` (fingerprint/PIN). Include an **Offline Encrypted Recovery Code export** (zero cloud storage).
5. **Malaysian Privacy Shield & Scam/TAC Guard**:
   - **Privacy Shield**: Immediately pause all screen reading/screenshots when `isPassword == true` is focused OR foreground package belongs to Malaysian banking/wallet apps (`com.maybank2u.life`, `my.com.tngdigital.ewallet`, `com.TouchNGo.ewallet`, `com.cimb.octo`, `com.pbebank.pbeengage`, `com.hongleongconnect.mobile`, etc.), speaking: *"Entering password or banking screen — Privacy Shield is active, I have paused screen viewing."*
   - **Scam & TAC Guard**: When translating or reading a screen, if scam indicators appear (requests for TAC/OTP codes, `.apk` download links via chat, fake prize/account-suspended threats), display a high-contrast warning banner and speak an immediate anti-scam alert.

---

## 5. Repository Structure

```text
d:\idea\ilmuhackathon\
├── CLAUDE.md                 # Master engineering & hackathon spec
├── README.md                 # English documentation, architecture, APK install steps, credits
├── .gitignore
├── cloud/                    # Cloudflare Worker/Pages: secure /v1/* ILMU proxy + Web Interactive Demo & APK download page
└── android/                  # Kotlin + Jetpack Compose Android native app
    └── app/src/main/java/com/jombantu/app/
        ├── api/              # IlmuApiClient (chat, vision, ASR, TTS + proxy support)
        ├── accessibility/    # ElderAccessibilityService (UI tree indexing, Privacy Shield, API 30+ screenshot)
        ├── overlay/          # Touch-passthrough RedBox/Translation canvas + Draggable Floating Pill
        ├── guidance/         # Event-driven step-by-step guidance state machine + Scam Guard
        ├── translation/      # Batch screen translator + LRU cache
        ├── voice/            # Audio recorder (ilmu-asr-v4.2) + player (ilmu-tts-v2.1 + Android TTS fallback)
        ├── vault/            # Keystore AES-256-GCM local password vault + ElderAutofillService + Biometric unlock
        └── ui/               # Trilingual (ZH/BM/EN) senior-friendly Compose UI + In-App Practice Sandbox
```

---

## 6. Phased Execution Plan (4-Day Solo Sprint)

### Phase 1 — Android Project, ILMU Client, Senior UI & Practice Sandbox (Day 1)
1. Scaffold `android/` (Kotlin + Jetpack Compose, Material 3 high-contrast senior theme, `ZH / BM / EN` language toggle).
2. Implement `IlmuApiClient` supporting chat, vision, ASR, and TTS (reading dev key/base URL from `BuildConfig` via `local.properties`, defaulting to hosted proxy URL for release).
3. Build **Home Screen** (big Hold-to-Talk voice assistant, preset Malaysian senior quick tasks, language switcher), **3-Step Permission Wizard** (including Android 13+ Restricted Settings helper), and **In-App Practice Sandbox** (simulated FB post, BM/EN TNB/clinic notice, and mock sign-up page).
4. Verify `./gradlew assembleDebug` succeeds cleanly and make initial clean Git commits.

### Phase 2 — Floating Overlay, Live Translation & Step-by-Step Red-Box Guidance (Day 2)
1. Implement `ElderAccessibilityService` with self-package filtering, Privacy Shield banking/password detection, numbered UI tree serializer, and Android 11+ `takeScreenshot()` fallback.
2. Implement `FloatingOverlayService` with two separate windows: draggable control pill + `FLAG_NOT_TOUCHABLE` canvas drawing pulsing red target boxes, directional arrows, and positioned translation cards.
3. Wire up **One-Tap Screen Translation** (with LRU cache + Scam/TAC Guard check) and **Event-Driven Step-by-Step Guidance** (`ilmu-glm-5.3-flash` primary + `ilmu-vision-v1.3` fallback + `ilmu-tts-v2.1` / Android TTS voice output).
4. Test end-to-end on real Android device (Facebook post guidance + Malay/English screen translation) and commit incrementally.

### Phase 3 — Local Encrypted Password Vault + Cloud Proxy & Web Live URL (Day 3)
1. Implement `KeystoreVaultRepository` (AES-256-GCM hardware-backed local storage, zero network calls), `BiometricPrompt` protected vault viewer, Floating Bubble quick password generator/lookup for foreground app, and `ElderAutofillService`.
2. Build `cloud/` (Cloudflare Worker + static Interactive Web Simulator & APK Download Landing Page) keeping `ILMU_API_KEY` solely in server secrets with per-IP rate limiting so the **Live URL** works seamlessly on both desktop browsers and Android phones until Finals Day.
3. Conduct **Real User session** with an actual elderly family member (with informed consent; test passwords strictly on dummy accounts; capture consented proof with zero personal data exposed).

### Phase 4 — Final Polish, Signed Release APK, English README & ≤2m Video (Day 4)
1. Fix Real User UX friction points, build signed release `.apk`, publish to GitHub Releases, and link on the Live URL page.
2. Write comprehensive **English `README.md`** (Problem & Real User story, ILMU 5-model architecture diagram, Privacy & Security design, 3-step APK install guide, Web Simulator link, third-party credits).
3. Record crisp **≤ 2-minute demo video** (English subtitles/voiceover so all judges understand, featuring live phone demo + Real User clip) and submit well before **8 Dec, 11:59am MYT**.
