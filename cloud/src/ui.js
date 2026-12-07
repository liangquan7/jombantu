// JomBantu Interactive Web Live Demo & APK Portal — single-page HTML template.
// Served by worker.js (and local_dev_server.py). Contains NO secrets:
// all AI calls go through the same-origin /v1/* proxy, which injects the
// ILMU API key server-side.

const APK_DOWNLOAD_URL = "https://github.com/liangquan7/jombantu/releases/latest/download/JomBantu-v1.0.apk";
const GITHUB_REPO_URL = "https://github.com/liangquan7/jombantu";
const DEMO_VIDEO_URL = "https://drive.google.com/file/d/1VqBbut4C6yClXcXiDfLHRyuo2f4DQAMO/view?usp=sharing";

export const PORTAL_HTML = `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>JomBantu (贴心助手) — Live Demo & APK Download</title>
<style>
  :root{
    --warm:#fff8ef; --ink:#2d2418; --muted:#6b5d4a; --brand:#e8590c; --brand-dark:#c44a08;
    --teal:#0b7285; --card:#ffffff; --line:#eadfd0; --red:#dc2626; --green:#2f9e44;
  }
  *{box-sizing:border-box}
  body{margin:0;font-family:'Segoe UI',system-ui,-apple-system,'PingFang SC','Microsoft YaHei',sans-serif;background:var(--warm);color:var(--ink);line-height:1.55}
  a{color:var(--teal)}
  .wrap{max-width:1240px;margin:0 auto;padding:20px 22px 60px}
  header.site{display:flex;align-items:center;gap:14px;flex-wrap:wrap;padding:14px 0 20px}
  .logo{font-size:26px;font-weight:800;color:var(--brand)}
  .logo small{display:block;font-size:13px;font-weight:600;color:var(--muted)}
  header.site .spacer{flex:1}
  .pill{display:inline-flex;align-items:center;gap:6px;background:#fff;border:1px solid var(--line);border-radius:999px;padding:5px 13px;font-size:13px;font-weight:600;color:var(--muted)}
  .pill a{text-decoration:none}
  .cols{display:grid;grid-template-columns:minmax(340px,1fr) 440px;gap:34px;align-items:start}
  @media(max-width:1020px){.cols{grid-template-columns:1fr}}
  h1{font-size:34px;line-height:1.2;margin:6px 0 8px}
  .tagline{font-size:17px;color:var(--muted);margin:0 0 16px}
  .badges{display:flex;flex-wrap:wrap;gap:8px;margin:12px 0 20px}
  .badge{background:#e7f5f7;border:1px solid #bfe3e8;color:var(--teal);border-radius:8px;padding:4px 10px;font-size:12.5px;font-weight:700;font-family:ui-monospace,Consolas,monospace}
  .badge.live::after{content:" ✓ LIVE";color:var(--green)}
  .cta{display:inline-block;background:var(--brand);color:#fff;text-decoration:none;font-weight:800;font-size:18px;padding:15px 26px;border-radius:14px;box-shadow:0 6px 18px rgba(232,89,12,.35)}
  .cta:hover{background:var(--brand-dark)}
  .cta.sub{background:#fff;color:var(--brand);border:2px solid var(--brand);box-shadow:none;font-size:15px;padding:11px 18px}
  details.guide{background:var(--card);border:1px solid var(--line);border-radius:14px;padding:16px 18px;margin:18px 0}
  details.guide summary{cursor:pointer;font-weight:800;font-size:17px}
  .step{display:flex;gap:12px;margin-top:14px}
  .stepnum{flex:0 0 32px;height:32px;border-radius:50%;background:var(--brand);color:#fff;font-weight:800;display:flex;align-items:center;justify-content:center}
  .step b{display:block}
  .step p{margin:2px 0 0;font-size:14.5px;color:var(--muted)}
  .features{display:grid;grid-template-columns:repeat(auto-fit,minmax(230px,1fr));gap:12px;margin-top:18px}
  .feat{background:var(--card);border:1px solid var(--line);border-radius:14px;padding:14px 16px}
  .feat b{display:flex;gap:8px;align-items:center;font-size:15px}
  .feat p{margin:6px 0 0;font-size:13.5px;color:var(--muted)}
  .note{font-size:12.5px;color:var(--muted);margin-top:18px}
  /* ============ PHONE SIMULATOR ============ */
  .phoneCol{position:sticky;top:16px}
  @media(max-width:1020px){.phoneCol{position:static}}
  .sim-ref{width:412px;max-width:100%;margin:0 auto 10px;background:var(--card);border:1px solid var(--line);border-radius:14px;padding:9px 14px;text-align:center;box-shadow:0 2px 8px rgba(45,36,24,.05)}
  .sim-ref-title{font-size:13px;font-weight:800;color:var(--ink)}
  .sim-ref-sub{font-size:12px;color:var(--muted);margin-top:3px;line-height:1.4}
  .sim-ref-sub a{font-weight:700;text-decoration:none}
  .sim-ref-sub a:hover{text-decoration:underline}
  .phone{width:412px;max-width:100%;margin:0 auto;background:#1c1c1e;border-radius:44px;padding:12px;box-shadow:0 24px 60px rgba(0,0,0,.28)}
  .phone-screen{position:relative;background:#f6f7f9;border-radius:34px;overflow:hidden;height:700px;display:flex;flex-direction:column}
  .notch{height:26px;background:#1c1c1e;border-radius:0 0 18px 18px;width:150px;margin:0 auto;flex:0 0 auto}
  .langbar{display:flex;gap:6px;justify-content:center;padding:8px 10px 6px;flex:0 0 auto}
  .langbar button{border:1px solid var(--line);background:#fff;border-radius:999px;padding:4px 14px;font-weight:700;font-size:13px;cursor:pointer;color:var(--muted)}
  .langbar button.on{background:var(--brand);border-color:var(--brand);color:#fff}
  .screen-body{flex:1;position:relative;overflow:hidden}
  .mode-page{position:absolute;inset:0;overflow-y:auto;display:none;padding:12px 14px 90px}
  .mode-page.on{display:block}
  .navbar{flex:0 0 auto;display:flex;background:#fff;border-top:1px solid var(--line);padding:6px 4px 8px}
  .navbar button{flex:1;border:0;background:none;font-size:11.5px;font-weight:700;color:var(--muted);cursor:pointer;display:flex;flex-direction:column;align-items:center;gap:2px;padding:4px 2px}
  .navbar button .ic{font-size:21px}
  .navbar button.on{color:var(--brand)}
  /* overlay layer (touch-passthrough in the real app) */
  #overlayLayer{position:absolute;inset:0;pointer-events:none;z-index:40}
  .redbox{position:absolute;border:3px solid var(--red);border-radius:12px;background:rgba(220,38,38,.10);pointer-events:auto;cursor:pointer;animation:pulse 1.2s infinite}
  @keyframes pulse{0%{box-shadow:0 0 0 0 rgba(220,38,38,.55)}70%{box-shadow:0 0 0 16px rgba(220,38,38,0)}100%{box-shadow:0 0 0 0 rgba(220,38,38,0)}}
  .stepbar{position:absolute;left:10px;right:10px;bottom:12px;background:#2d2418;color:#fff;border-radius:14px;padding:10px 14px;font-size:14.5px;font-weight:600;box-shadow:0 8px 22px rgba(0,0,0,.3);pointer-events:none;z-index:45}
  .stepbar .arr{font-size:18px}
  .helpbubble{position:absolute;right:12px;bottom:16px;z-index:50;background:var(--brand);color:#fff;border-radius:999px 999px 999px 4px;padding:9px 14px;font-weight:800;font-size:14px;box-shadow:0 6px 16px rgba(0,0,0,.25);cursor:pointer;border:0}
  .helptip{position:absolute;right:12px;bottom:64px;z-index:50;background:#fff;border:1px solid var(--line);border-radius:14px;padding:12px 14px;max-width:250px;font-size:13px;box-shadow:0 10px 26px rgba(0,0,0,.16);display:none}
  .helptip.on{display:block}
  /* Facebook sim */
  .fb-head{display:flex;align-items:center;gap:8px;font-weight:800;color:#1877f2;font-size:20px;padding:4px 2px 10px}
  .fb-composer{background:#fff;border:1px solid var(--line);border-radius:14px;padding:12px 14px;color:var(--muted);font-size:15px;display:flex;gap:10px;align-items:center}
  .fb-post{background:#fff;border:1px solid var(--line);border-radius:14px;padding:12px 14px;margin-top:12px;font-size:14px}
  .fb-post .who{font-weight:800}
  .fb-post .meta{color:var(--muted);font-size:12px}
  .fb-modal{position:absolute;inset:0;background:rgba(0,0,0,.45);display:none;align-items:flex-start;justify-content:center;padding:26px 16px;z-index:35}
  .fb-modal.on{display:flex}
  .fb-modal .card{background:#fff;border-radius:16px;padding:16px;width:100%}
  .fb-modal textarea{width:100%;min-height:96px;border:1px solid var(--line);border-radius:10px;padding:10px;font:inherit;font-size:15px;resize:none}
  .fb-btn{margin-top:12px;background:#1877f2;color:#fff;border:0;border-radius:10px;padding:11px 22px;font-weight:800;font-size:15px;cursor:pointer;float:right}
  .bigbtn{width:100%;margin-top:12px;background:var(--brand);color:#fff;border:0;border-radius:14px;padding:14px;font-weight:800;font-size:16px;cursor:pointer}
  .bigbtn.alt{background:#fff;color:var(--brand);border:2px solid var(--brand)}
  .bigbtn:disabled{background:#ccc;cursor:default}
  /* notices */
  .notice-card{background:#fff;border:1px solid var(--line);border-left:5px solid var(--teal);border-radius:12px;padding:12px 14px;margin-bottom:12px;font-size:14px}
  .notice-card h4{margin:0 0 6px;font-size:15px}
  .notice-card .ln{margin:3px 0;color:#333}
  .badge-tr{display:block;margin:2px 0 8px;background:#e7f5f7;border-radius:8px;padding:4px 10px;font-size:13.5px;color:var(--teal);font-weight:600}
  .notice-card.scam{border-left-color:var(--red)}
  .scam-banner{display:none;background:#fdecec;border:2px solid var(--red);color:#b91c1c;border-radius:12px;padding:12px 14px;font-weight:800;font-size:14.5px;margin-bottom:12px}
  .scam-banner.on{display:block;animation:pulse 1.4s infinite}
  .status{font-size:13px;color:var(--muted);margin-top:8px;min-height:18px}
  /* banking */
  .mae{background:#fff;border:1px solid var(--line);border-radius:16px;padding:18px 16px;margin-top:8px}
  .mae h3{margin:0 0 4px;color:#ffc20e;font-size:19px}
  .mae .sub{color:var(--muted);font-size:12.5px;margin-bottom:14px}
  .mae label{display:block;font-size:12.5px;font-weight:700;color:var(--muted);margin:10px 0 4px}
  .mae input{width:100%;border:1px solid var(--line);border-radius:10px;padding:11px 12px;font:inherit;font-size:15px}
  .mae .login{width:100%;margin-top:16px;background:#ffc20e;border:0;border-radius:12px;padding:13px;font-weight:800;font-size:16px;cursor:pointer;color:#5b4a00}
  #shieldOverlay{position:absolute;inset:0;background:rgba(11,60,25,.93);color:#fff;display:none;flex-direction:column;align-items:center;justify-content:center;text-align:center;padding:26px;z-index:38}
  #shieldOverlay.on{display:flex}
  #shieldOverlay .eye{font-size:52px}
  #shieldOverlay h3{margin:10px 0 6px;font-size:20px}
  #shieldOverlay p{margin:0;font-size:14px;opacity:.92;max-width:280px}
  .banknote{font-size:12.5px;color:var(--muted);margin-top:12px;text-align:center}
  /* chat + vault */
  .chatlog{display:flex;flex-direction:column;gap:8px;min-height:270px;padding-bottom:6px}
  .msg{max-width:86%;border-radius:14px;padding:9px 13px;font-size:14.5px;white-space:pre-wrap}
  .msg.user{align-self:flex-end;background:var(--brand);color:#fff;border-bottom-right-radius:4px}
  .msg.bot{align-self:flex-start;background:#fff;border:1px solid var(--line);border-bottom-left-radius:4px}
  .msg.sys{align-self:center;background:#f1ecdf;color:var(--muted);font-size:12.5px}
  .chatrow{display:flex;gap:8px;margin-top:8px}
  .chatrow input{flex:1;border:1px solid var(--line);border-radius:12px;padding:11px 12px;font:inherit;font-size:15px}
  .chatrow button{border:0;border-radius:12px;padding:0 16px;font-weight:800;cursor:pointer;font-size:15px}
  .privnote{font-size:12px;color:var(--muted);margin-top:8px;line-height:1.45}
  #sendBtn{background:var(--brand);color:#fff}
  #micBtn{background:#0b7285;color:#fff}
  #micBtn.rec{background:var(--red);animation:pulse 1.2s infinite}
  .vault{background:#fff;border:1px solid var(--line);border-radius:14px;padding:14px;margin-top:16px}
  .vault h4{margin:0 0 4px;font-size:15px}
  .vault .sub{font-size:12.5px;color:var(--muted);margin:0 0 10px}
  .vault .row{display:flex;gap:8px;margin-top:8px;flex-wrap:wrap}
  .vault input{flex:1;min-width:120px;border:1px solid var(--line);border-radius:10px;padding:9px 11px;font:inherit;font-size:14px}
  .vault button{border:0;border-radius:10px;padding:9px 14px;font-weight:700;cursor:pointer;background:var(--teal);color:#fff;font-size:13.5px}
  .vault button.warn{background:var(--brand)}
  .vault .out{font-family:ui-monospace,Consolas,monospace;font-size:12.5px;background:#f6f4ef;border-radius:8px;padding:9px 11px;margin-top:10px;word-break:break-all;display:none}
  .vault .out.on{display:block}
  .vault .ok{color:var(--green);font-weight:700}
  .done{background:#ebfbee;border:1px solid #b2f2bb;color:#2b8a3e;border-radius:12px;padding:12px;font-weight:800;font-size:15px;margin-top:10px;display:none}
  .done.on{display:block}
  footer{margin-top:44px;border-top:1px solid var(--line);padding-top:16px;font-size:13px;color:var(--muted)}
</style>
</head>
<body>
<div class="wrap">
  <header class="site">
    <div class="logo">🌸 JomBantu <small>贴心助手 · AI Phone Companion for Malaysian Seniors</small></div>
    <div class="spacer"></div>
    <span class="pill" id="healthPill">⏳ Checking ILMU proxy…</span>
    <span class="pill"><a href="${GITHUB_REPO_URL}" target="_blank" rel="noopener">GitHub Repo ↗</a></span>
  </header>

  <div class="cols">
    <!-- ================= LEFT: JUDGE OVERVIEW ================= -->
    <div>
      <h1>JomBantu (贴心助手)</h1>
      <p class="tagline"><b>Screen-Aware Multilingual AI Phone Companion for Malaysian Seniors</b> — powered end-to-end by YTL AI Labs' sovereign ILMU multimodal stack. Try every feature live in the phone simulator on the right, no setup needed.</p>
      <div class="badges" id="modelBadges"></div>

      <a class="cta" href="${APK_DOWNLOAD_URL}" download>⬇️ Download Android APK (v1.0)</a>
      &nbsp; <a class="cta sub" href="#try">▶ Try the Live Demo</a>

      <details class="guide" open>
        <summary>📲 3-Step Android Install &amp; Accessibility Guide</summary>
        <div class="step"><div class="stepnum">1</div><div><b>Download <code>JomBantu-v1.0.apk</code></b><p>Tap <i>Download Android APK (v1.0)</i> above on your Android phone. If Chrome warns about the file, choose <i>Keep / Download anyway</i>.</p></div></div>
        <div class="step"><div class="stepnum">2</div><div><b>Install the APK first</b><p>Open the downloaded <code>JomBantu-v1.0.apk</code> and tap <i>Settings → Allow from this source</i> when prompted. On Malaysian phones where Play Protect's Enhanced Fraud Protection blocks sideloading, installing via USB with <code>adb install JomBantu-v1.0.apk</code> works immediately without sideload blocks.</p></div></div>
        <div class="step"><div class="stepnum">3</div><div><b>Open JomBantu → Setup tab</b><p>Follow the in-app <b>Setup</b> tab to grant <i>Microphone</i>, <i>Display over other apps</i> (red-box overlay), <i>Accessibility</i> (screen reading) and optional <i>Autofill</i>. <b>Android 13+ tip:</b> after installing, if Accessibility shows "Restricted setting", tap <i>App Info → ⋮ (top-right) → Allow restricted settings</i>, then return to enable Accessibility.</p></div></div>
      </details>

      <div class="features">
        <div class="feat"><b>🎯 Touch-Passthrough Red Box</b><p>Pulsing red boxes + arrows guide seniors step-by-step in Facebook, WhatsApp &amp; more — taps pass straight through to the real app.</p></div>
        <div class="feat"><b>🛡️ Malaysian Banking Privacy Shield</b><p>Screen reading pauses instantly on Maybank, TNG eWallet, CIMB Octo &amp; password fields. Nothing is captured or sent.</p></div>
        <div class="feat"><b>🚨 TAC/OTP &amp; .apk Scam Guard</b><p>Detects TAC/OTP requests, fake prizes and .apk download links, then warns loudly in the senior's language.</p></div>
        <div class="feat"><b>🔒 100% On-Device Vault</b><p>Passwords are generated, stored and unlocked with fingerprint using Android Keystore AES-256-GCM. Zero cloud, zero network.</p></div>
        <div class="feat"><b>🌐 Live Screen Translation</b><p>One tap translates any BM/EN screen into 中文 / BM / EN using ILMU — cached so static screens never burn tokens.</p></div>
        <div class="feat"><b>🎤 Warm Voice Companion</b><p>Tap-to-talk in Mandarin, BM, English or Manglish — answered by ILMU speech-to-text, chat and natural voice.</p></div>
      </div>

      <p class="note">🔒 <b>Privacy by design:</b> this page and the APK never contain an ILMU API key — every AI request goes through this site's secure proxy. The Android vault stores passwords only on the device, hardware-encrypted.</p>
    </div>

    <!-- ================= RIGHT: PHONE SIMULATOR ================= -->
    <div class="phoneCol" id="try">
      <div class="sim-ref" role="note" aria-label="Browser preview disclaimer">
        <div class="sim-ref-title">📱 Interactive Web Preview · UI for reference only</div>
        <div class="sim-ref-sub">Powered by live ILMU AI. Actual Android app runs natively over real apps — install the APK or watch the <a href="${DEMO_VIDEO_URL}" target="_blank" rel="noopener">1m 45s Demo Video ↗</a>.</div>
      </div>
      <div class="phone">
        <div class="phone-screen">
          <div class="notch"></div>
          <div class="langbar" role="tablist" aria-label="Language">
            <button data-lang="zh">中文</button><button data-lang="bm">BM</button><button data-lang="en">EN</button>
          </div>
          <div class="screen-body">

            <!-- MODE 1: FACEBOOK GUIDANCE -->
            <section class="mode-page on" id="page-fb">
              <div class="fb-head">facebook</div>
              <div class="fb-composer" id="fbComposerPrompt"><span style="font-size:20px">📝</span><span>What's on your mind?</span></div>
              <div class="fb-post"><span class="who">Ahmad bin Sulaiman</span> <span class="meta">2h · 🌏</span><div>Selamat pagi semua! Today's sunrise at Pantai Chenang was beautiful 🌅</div><div class="meta">👍 24 · 6 comments</div></div>
              <div class="fb-post"><span class="who">Persatuan Warga Emas KL</span> <span class="meta">5h</span><div>Reminder: gotong-royong at Taman Desa this Saturday 8am. Semua dipersilakan!</div><div class="meta">👍 58 · 12 comments</div></div>
              <div class="fb-post" id="publishedPost" style="display:none"><span class="who" id="pubName">You</span> <span class="meta">Just now</span><div id="pubText"></div><div class="meta">❤️ 3 · 1 comment</div></div>
              <button class="bigbtn" id="guideBtn">🎤 Guide Me Step-by-Step</button>
              <div class="done" id="fbDone">🎉</div>
              <div class="status" id="fbStatus"></div>
              <div class="fb-modal" id="fbModal">
                <div class="card">
                  <b style="font-size:16px">Create post</b>
                  <textarea id="fbTextarea" placeholder="Say something… (tap here to type)"></textarea>
                  <button class="fb-btn" id="fbPostBtn">Post</button>
                </div>
              </div>
            </section>

            <!-- MODE 2: NOTICES + SCAM GUARD -->
            <section class="mode-page" id="page-notice">
              <div class="scam-banner" id="scamBanner">🚨</div>
              <div class="notice-card">
                <h4>⚡ Tenaga Nasional Berhad</h4>
                <div class="ln" data-line="Notis Peringatan Bil Elektrik">Notis Peringatan Bil Elektrik</div>
                <div class="ln" data-line="Amaun tertunggak: RM 128.50">Amaun tertunggak: RM 128.50</div>
                <div class="ln" data-line="Sila jelaskan bayaran sebelum 15 Disember 2026 untuk mengelakkan pemutusan bekalan elektrik.">Sila jelaskan bayaran sebelum 15 Disember 2026 untuk mengelakkan pemutusan bekalan elektrik.</div>
                <div class="ln" data-line="Rujukan akaun: 4432-8891-77">Rujukan akaun: 4432-8891-77</div>
              </div>
              <div class="notice-card">
                <h4>🏥 Hospital Sungai Buloh</h4>
                <div class="ln" data-line="Temujanji klinik: 12 Disember 2026, 10:00 pagi">Temujanji klinik: 12 Disember 2026, 10:00 pagi</div>
                <div class="ln" data-line="Lokasi: Blok B, Tingkat 2, Klinik Perubatan">Lokasi: Blok B, Tingkat 2, Klinik Perubatan</div>
                <div class="ln" data-line="Sila bawa kad pengenalan dan surat rujukan anda.">Sila bawa kad pengenalan dan surat rujukan anda.</div>
              </div>
              <div class="notice-card scam">
                <h4>💬 WhatsApp — +60 12-345 6789</h4>
                <div class="ln" data-line="POS LAJU: Parcel anda ditahan. Sila bayar RM1.00 di pautan: poslaju-my.online">POS LAJU: Parcel anda ditahan. Sila bayar RM1.00 di pautan: poslaju-my.online</div>
                <div class="ln" data-line="Kod TAC anda ialah 884213. JANGAN beri kod ini kepada sesiapa.">Kod TAC anda ialah 884213. JANGAN beri kod ini kepada sesiapa.</div>
                <div class="ln" data-line="Muat turun aplikasi penjejak: parcel-update.apk">Muat turun aplikasi penjejak: parcel-update.apk</div>
              </div>
              <button class="bigbtn" id="translateBtn">🌐 Translate Screen</button>
              <div class="status" id="noticeStatus"></div>
            </section>

            <!-- MODE 3: BANKING PRIVACY SHIELD -->
            <section class="mode-page" id="page-bank">
              <div class="mae">
                <h3>Maybank2u MAE <span style="font-size:11px;background:#f1ecdf;border-radius:6px;padding:2px 6px;color:#6b5d4a">simulated</span></h3>
                <div class="sub">Log masuk ke akaun anda</div>
                <label>Username</label>
                <input value="aunty.lim1958" readonly>
                <label>Password</label>
                <input id="maePassword" type="password" placeholder="••••••••">
                <button class="login" id="maeLogin">Log in</button>
              </div>
              <div id="shieldOverlay">
                <div class="eye">🙈</div>
                <h3 id="shieldTitle">Privacy Shield is active</h3>
                <p id="shieldMsg"></p>
              </div>
              <p class="banknote">Just like the real Android app: when a password field or a Malaysian banking app (Maybank, TNG eWallet, CIMB Octo, PBe, HLB Connect…) is detected, JomBantu stops reading the screen and sends nothing. Tap the password field to see it live.</p>
            </section>

            <!-- MODE 4: VOICE/TEXT COMPANION + VAULT -->
            <section class="mode-page" id="page-chat">
              <div class="chatlog" id="chatLog"></div>
              <div class="chatrow">
                <input id="chatInput" placeholder="">
                <button id="micBtn" title="Speak">🎤</button>
                <button id="sendBtn" title="Send">➤</button>
              </div>
              <div class="privnote">🔒 Demo chat &amp; voice are <b>redacted in your browser first</b> (emails, IC numbers, TAC/OTP codes and long numbers are masked) before being sent transiently to YTL ILMU Cloud. Never enter real passwords or TAC codes — this is a public demo.</div>
              <div class="vault">
                <h4>🔒 Offline Password Vault — Browser Demo Preview</h4>
                <p class="sub">Browser demo preview — the Android APK uses a 128-word list + Android Keystore AES-256-GCM (hardware-backed, never leaves the device). Here, a password is generated and encrypted with <b>AES-256-GCM</b> in your browser.</p>
                <div class="row"><input id="vaultPass" type="text" placeholder="Passphrase (e.g. my-grandson-2026)"><button id="vaultGen">Generate + Encrypt</button></div>
                <div class="out" id="vaultOut"></div>
                <div class="row"><button class="warn" id="vaultReveal" disabled>Decrypt &amp; Reveal</button><button id="vaultCopy" disabled>Copy</button></div>
              </div>
            </section>

            <!-- overlays -->
            <div id="overlayLayer">
              <div class="redbox" id="redbox" style="display:none"></div>
              <div class="stepbar" id="stepbar" style="display:none"></div>
            </div>
            <button class="helpbubble" id="helpBubble">帮我 · Help</button>
            <div class="helptip" id="helpTip"></div>
          </div>
          <nav class="navbar">
            <button data-mode="fb" class="on"><span class="ic">📘</span><span data-i18n="navFb"></span></button>
            <button data-mode="notice"><span class="ic">⚡</span><span data-i18n="navNotice"></span></button>
            <button data-mode="bank"><span class="ic">🛡️</span><span data-i18n="navBank"></span></button>
            <button data-mode="chat"><span class="ic">🎤</span><span data-i18n="navChat"></span></button>
          </nav>
        </div>
      </div>
    </div>
  </div>

  <footer>
    <b>JomBantu (贴心助手)</b> — Jom Bina Hackathon 2026 entry · Powered by YTL AI Labs' sovereign ILMU multimodal stack (ilmu-glm-5.3, ilmu-glm-5.3-flash, ilmu-mini-v3.3, ilmu-vision-v1.3, ilmu-asr-v4.2, ilmu-tts-v2.1) ·
    Built with Cloudflare Workers. Source &amp; APK: <a href="${GITHUB_REPO_URL}" target="_blank" rel="noopener">GitHub</a>. No user accounts, no analytics, no stored database — demo chat &amp; voice are routed transiently via Cloudflare to YTL ILMU Cloud; the Android Password Vault stays 100% offline on-device.
  </footer>
</div>

<script>
(function(){
'use strict';
var LANG=(function(){ // match the visitor's browser language by default
  try{
    var l=(navigator.language||'en').toLowerCase();
    if(l.indexOf('zh')===0)return 'zh';
    if(l.indexOf('ms')===0||l.indexOf('id')===0)return 'bm';
  }catch(e){}
  return 'en';
})(), MODE='fb';
var fbSteps=null, fbStepIdx=-1, chatHistory=[], vaultCipher=null, vaultPass=null, currentAudio=null, currentAudioUrl=null, currentFbTarget=null, currentFbLabel='';
// Generation counters: bumping one cancels all in-flight async work tied to
// it (speak audio, guidance steps, recordings) so switching tabs never plays
// stale audio or draws stale red boxes.
var speakGen=0, fbGen=0, fbStepTimer=null, recTimer=null, recDiscarded=false;

var I18N={
  zh:{navFb:'Facebook 发帖',navNotice:'通知翻译',navBank:'隐私护盾',navChat:'语音助手',
      guideBtn:'🎤 一步一步教我',translateBtn:'🌐 翻译这个屏幕',
      chatPh:'输入任何问题，或按🎤说话…',
      step:'步骤',of:'/',tapHere:'点击红框处',
      guideDone:'太棒了！帖子已发布 🎉',
      translating:'ILMU 翻译中…',translateDone:'翻译完成！注意红色的诈骗警告。',
      scamWarn:'警告：疑似诈骗信息！千万不要把 TAC 验证码给任何人，也不要下载 .apk 文件！',
      shieldOn:'隐私护盾已启动',shieldMsg:'检测到银行或密码画面——JomBantu 已暂停读取屏幕，不会上传任何内容。',
      sysHello:'您好！我是 JomBantu 贴心助手 🌸 请问有什么可以帮您？',
      helpFb:'点击「一步一步教我」，红色方框会引导您完成 Facebook 发帖。',
      helpNotice:'点击「翻译这个屏幕」，所有马来文/英文通知会即时翻译成您选的语言。留意诈骗警告！',
      helpBank:'这是模拟银行画面。点击密码栏，隐私护盾会立刻启动。',
      helpChat:'打字或按住🎤说话（ILMU 语音识别）。下方还可以试用本地加密密码保险箱。',
      guideFail:'（使用内置步骤）',listenRec:'正在录音…再按一次停止'},
  bm:{navFb:'Facebook',navNotice:'Terjemah Notis',navBank:'Perisai Privasi',navChat:'Pembantu Suara',
      guideBtn:'🎤 Tunjukkan Langkah demi Langkah',translateBtn:'🌐 Terjemah Skrin',
      chatPh:'Taip soalan anda, atau tekan 🎤 untuk bercakap…',
      step:'Langkah',of:'/',tapHere:'Ketik dalam kotak merah',
      guideDone:'Hebat! Siaran anda telah diterbitkan 🎉',
      translating:'Menterjemah dengan ILMU…',translateDone:'Siap! Perhatikan amaran penipuan berwarna merah.',
      scamWarn:'AMARAN: Mesej penipuan disyaki! JANGAN beri kod TAC kepada sesiapa dan jangan muat turun fail .apk!',
      shieldOn:'Perisai Privasi Aktif',shieldMsg:'Skrin perbankan atau kata laluan dikesan — JomBantu telah berhenti membaca skrin. Tiada apa-apa dihantar.',
      sysHello:'Selamat datang! Saya JomBantu, rakan AI anda 🌸 Apa yang boleh saya bantu?',
      helpFb:'Tekan butang panduan — kotak merah akan membimbing anda menerbitkan siaran Facebook.',
      helpNotice:'Tekan "Terjemah Skrin" — semua notis BM/EN diterjemah serta-merta. Perhatikan amaran penipuan!',
      helpBank:'Ini skrin bank simulasi. Ketik medan kata laluan untuk melihat Perisai Privasi bertindak.',
      helpChat:'Taip atau tekan 🎤 untuk bercakap (ILMU ASR). Cuba juga peti besi kata laluan terenkripsi di bawah.',
      guideFail:'(menggunakan langkah terbina dalam)',listenRec:'Merakam… tekan sekali lagi untuk hantar'},
  en:{navFb:'Facebook Post',navNotice:'Translate',navBank:'Privacy Shield',navChat:'Voice Chat',
      guideBtn:'🎤 Guide Me Step-by-Step',translateBtn:'🌐 Translate Screen',
      chatPh:'Type anything, or tap 🎤 to speak…',
      step:'Step',of:'/',tapHere:'Tap inside the red box',
      guideDone:'Fantastic! Your post is published 🎉',
      translating:'Translating with ILMU…',translateDone:'Done! Note the red scam warning.',
      scamWarn:'WARNING: suspected scam! NEVER share TAC/OTP codes with anyone and do NOT download .apk files!',
      shieldOn:'Privacy Shield is active',shieldMsg:'Banking or password screen detected — JomBantu has paused screen reading. Nothing was sent.',
      sysHello:'Hello! I am JomBantu, your friendly AI companion 🌸 How can I help you today?',
      helpFb:'Tap "Guide Me" — the pulsing red box will walk you through publishing a Facebook post.',
      helpNotice:'Tap "Translate Screen" — every BM/EN notice is translated live. Watch out for the scam warning!',
      helpBank:'This is a simulated bank screen. Tap the password field to see the Privacy Shield activate.',
      helpChat:'Type or tap 🎤 to speak (ILMU speech-to-text). Also try the encrypted password vault below.',
      guideFail:'(using built-in steps)',listenRec:'Recording… tap again to send'}
};
var FALLBACK_STEPS={
  zh:[{target:'composer',instruction:"点击「What's on your mind?」开始写帖子"},{target:'text',instruction:'输入您想分享的内容'},{target:'post',instruction:'点击「Post」按钮发布帖子'}],
  bm:[{target:'composer',instruction:"Ketik \\"What's on your mind?\\" untuk mula menulis"},{target:'text',instruction:'Taip apa yang anda mahu kongsi'},{target:'post',instruction:'Tekan butang "Post" untuk terbitkan'}],
  en:[{target:'composer',instruction:"Tap \\"What's on your mind?\\" to start writing"},{target:'text',instruction:'Type what you would like to share'},{target:'post',instruction:'Tap the "Post" button to publish'}]
};
function t(k){return (I18N[LANG]&&I18N[LANG][k])||I18N.en[k]||k;}
function $(id){return document.getElementById(id);}

/* ---------- language + mode ---------- */
function applyLang(){
  var map={zh:'zh-CN',bm:'ms-MY',en:'en-US'};
  document.querySelectorAll('.langbar button').forEach(function(b){b.classList.toggle('on',b.dataset.lang===LANG);});
  document.querySelectorAll('[data-i18n]').forEach(function(el){el.textContent=t(el.dataset.i18n);});
  $('guideBtn').textContent=t('guideBtn');
  $('translateBtn').textContent=t('translateBtn');
  $('chatInput').placeholder=t('chatPh');
  $('shieldTitle').textContent=t('shieldOn');
  $('shieldMsg').textContent=t('shieldMsg');
  updateHelpTip();
  if(chatHistory.length===0){$('chatLog').textContent='';addMsg('sys',t('sysHello'));}
}
function setMode(m){
  MODE=m;
  // Clean cancellation: discard any in-flight recording, invalidate pending
  // guidance steps and stop audio so nothing from the previous tab leaks over.
  stopRecording(true);
  fbGen++;
  clearTimeout(fbStepTimer); fbStepTimer=null;
  document.querySelectorAll('.navbar button').forEach(function(b){b.classList.toggle('on',b.dataset.mode===m);});
  document.querySelectorAll('.mode-page').forEach(function(p){p.classList.toggle('on',p.id==='page-'+m);});
  hideRedBox(); stopAudio();
  if(m==='fb') resetFb();
  if(m==='bank') armShield();
  updateHelpTip();
}
function updateHelpTip(){
  var key={fb:'helpFb',notice:'helpNotice',bank:'helpBank',chat:'helpChat'}[MODE];
  $('helpTip').textContent=key?t(key):'';
}

/* ---------- ILMU API helpers ---------- */
function apiChat(model,messages){
  return fetch('/v1/chat/completions',{method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({model:model,messages:messages,temperature:0.4})})
    .then(function(r){if(!r.ok)return r.text().then(function(tx){throw new Error('ILMU '+r.status+': '+tx);});return r.json();})
    .then(function(j){return (j.choices&&j.choices[0]&&j.choices[0].message&&j.choices[0].message.content)||'';});
}
function stopAudio(){
  speakGen++; // invalidate any in-flight /v1/audio/speech fetch for this tab
  if(currentAudio){try{currentAudio.pause();}catch(e){} currentAudio=null;}
  if(currentAudioUrl){try{URL.revokeObjectURL(currentAudioUrl);}catch(e){} currentAudioUrl=null;}
  if(window.speechSynthesis){try{speechSynthesis.cancel();}catch(e){}}}
function fallbackSpeak(text){
  try{var u=new SpeechSynthesisUtterance(text);
    u.lang={zh:'zh-CN',bm:'ms-MY',en:'en-US'}[LANG]||'en-US';u.rate=.85;
    speechSynthesis.speak(u);}catch(e){}
}
function speak(text){
  stopAudio();
  var myGen=speakGen; // captured BEFORE the fetch: a later stopAudio() (mode
  // switch) must prevent this audio from ever playing.
  return fetch('/v1/audio/speech',{method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({model:'ilmu-tts-v2.1',input:text,voice:'nova'})})
    .then(function(r){if(!r.ok)throw new Error('tts '+r.status);
      return r.blob().then(function(b){
        if(myGen!==speakGen)return; // tab switched mid-fetch: drop the audio
        currentAudioUrl=URL.createObjectURL(b);
        currentAudio=new Audio(currentAudioUrl);
        // Safari (macOS/iOS) rejects play() until a user gesture; fall back to
        // speechSynthesis instead of failing silently.
        var p=currentAudio.play();
        if(p&&p.catch)p.catch(function(){fallbackSpeak(text);});
      });})
    .catch(function(){ // Web Speech API fallback (zero-latency, offline)
      if(myGen!==speakGen)return;
      fallbackSpeak(text);});
}
function parseJsonBlock(txt){
  var s=txt.indexOf('['),e=txt.lastIndexOf(']');
  if(s>=0&&e>s){try{return JSON.parse(txt.slice(s,e+1));}catch(x){}}
  var o=txt.indexOf('{'),f=txt.lastIndexOf('}');
  if(o>=0&&f>o){try{return JSON.parse(txt.slice(o,f+1));}catch(x){}}
  throw new Error('no JSON in model output');
}
/* ---------- client-side PII redaction (mirrors Android Redactor.scrub) ----------
   Applied BEFORE anything is pushed into chatHistory or sent to the proxy, so
   raw emails / NRIC / TAC codes / long account numbers never leave the browser.
   Order matters: NRIC (dashes) and TAC-adjacent codes are masked before the
   generic 9+ digit rule; short prices and dates are never touched. */
var EMAIL_RE=/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}/g;
// Malaysian NRIC: 6 digits (valid YYMMDD) - 2 place-of-birth digits - 4 digits.
var NRIC_RE=/\\b(\\d{2})(\\d{2})(\\d{2})-\\d{2}-\\d{4}\\b/g;
// TAC/OTP/verification code / 验证码 keyword followed within ~24 chars by 4-8 digits.
var TAC_RE=/((?:\\b(?:tac|otp|kod\\s+pengesahan|verification\\s+code|pin\\s+code)\\b|验证码|密码)[^\\d\\n]{0,24})(\\d{4}(?:\\d{1,4})?)(?=\\D|$)/gi;
// 9+ digit runs (spaces/dashes allowed) — account/card/IBAN numbers.
var LONGNUM_RE=/\\d[\\d\\s-]{8,}\\d/g;
function nricOk(mm,dd){ // valid month 01-12 and day 01-31
  return mm>=1&&mm<=12&&dd>=1&&dd<=31;
}
function redactPii(text){
  text=String(text||'');
  text=text.replace(EMAIL_RE,'[EMAIL]');
  text=text.replace(NRIC_RE,function(m,yy,mm,dd){
    return nricOk(parseInt(mm,10),parseInt(dd,10))?'[IC]':m;
  });
  // TAC/OTP near a keyword: mask only the digits, keep the surrounding words.
  text=text.replace(TAC_RE,function(m,kw,digits){return kw+'••••';});
  text=text.replace(LONGNUM_RE,function(m){
    // Never touch already-redacted placeholders or RM prices.
    if(m.indexOf('[IC]')>=0)return m;
    return '[NUM]';
  });
  return text;
}

/* ---------- MODE 1: Facebook step-by-step guidance ---------- */
function resetFb(){
  fbSteps=null; fbStepIdx=-1;
  $('fbModal').classList.remove('on');
  $('fbTextarea').value='';
  $('publishedPost').style.display='none';
  $('fbDone').classList.remove('on');
  hideRedBox();
}
function startGuidance(){
  resetFb();
  var myFb=++fbGen; // a setMode() bump cancels everything scheduled below
  $('fbStatus').textContent='⏳ ilmu-glm-5.3-flash is planning the steps…';
  var targetName={zh:'Simplified Chinese (中文)',bm:'Bahasa Melayu',en:'English'}[LANG];
  var prompt='You are JomBantu, a step-by-step phone guide for a Malaysian senior. '+
    "The screen is the Facebook app with: a \\"What's on your mind?\\" composer (id \\"composer\\"), a post text field (id \\"text\\") and a blue \\"Post\\" button (id \\"post\\"). "+
    'Task: publish a Facebook post. Return ONLY a JSON array of exactly 3 objects, each {"target":"composer"|"text"|"post","instruction":"..."} '+
    'where instruction is a short, warm, simple guide in '+targetName+' (max 20 words, plain text, no quotes inside).';
  apiChat('ilmu-glm-5.3-flash',[{role:'user',content:prompt}])
    .then(function(c){
      if(myFb!==fbGen||MODE!=='fb')return;
      var arr=parseJsonBlock(c);
      if(!Array.isArray(arr)||arr.length<3)throw new Error('bad steps');
      fbSteps=arr.slice(0,3);
      $('fbStatus').textContent='✅ Steps planned live by ilmu-glm-5.3-flash';
    })
    .catch(function(){
      if(myFb!==fbGen||MODE!=='fb')return;
      fbSteps=FALLBACK_STEPS[LANG]||FALLBACK_STEPS.en;
      $('fbStatus').textContent='⚠️ '+t('guideFail');
    })
    .then(function(){
      if(myFb!==fbGen||MODE!=='fb')return; // switched tabs mid-planning
      fbStepIdx=-1;nextStep();
    });
}
function nextStep(){
  fbStepIdx++;
  if(!fbSteps)return;
  if(MODE!=='fb')return;
  if(fbStepIdx>=fbSteps.length){finishGuidance();return;}
  var st=fbSteps[fbStepIdx];
  var el=$('fbComposerPrompt');
  if(st.target==='text')el=$('fbTextarea');
  if(st.target==='post')el=$('fbPostBtn');
  if(!el){nextStep();return;}
  var expectedIdx=fbStepIdx;
  try{el.scrollIntoView({block:'center',behavior:'smooth'});}catch(e){}
  clearTimeout(fbStepTimer);
  var myFb=fbGen; // nextStep runs for the current guidance session only
  fbStepTimer=setTimeout(function(){
    if(myFb!==fbGen||MODE!=='fb'||fbStepIdx!==expectedIdx)return; // stale step
    drawRedBox(el,
      t('step')+' '+(fbStepIdx+1)+' '+t('of')+' '+fbSteps.length+': '+st.instruction+' — '+t('tapHere'));
  },350);
  speak(st.instruction);
}
function advanceFbStep(){
  if(fbStepIdx===0){$('fbModal').classList.add('on');$('fbTextarea').value='';}
  if(fbStepIdx===1&&$('fbTextarea').value.trim()===''){$('fbTextarea').value={zh:'大家早！今天天气真好，去公园散步真开心 🌻',bm:'Selamat pagi semua! Cuaca hari ini sangat baik, gembira dapat berjalan di taman 🌻',en:'Good morning everyone! Lovely weather for a walk in the park today 🌻'}[LANG];}
  if(fbStepIdx===2){$('fbModal').classList.remove('on');$('pubText').textContent=$('fbTextarea').value||'Hello! 👋';$('publishedPost').style.display='block';}
  nextStep();
}
function drawRedBox(el,label){
  currentFbTarget=el; currentFbLabel=label;
  var layer=$('overlayLayer'), box=$('redbox'), bar=$('stepbar'), body=document.querySelector('.screen-body');
  var br=body.getBoundingClientRect(), r=el.getBoundingClientRect();
  box.style.display='block';
  box.style.left=(r.left-br.left-6)+'px'; box.style.top=(r.top-br.top-6)+'px';
  box.style.width=(r.width+12)+'px'; box.style.height=(r.height+12)+'px';
  box.onclick=function(){
    if(MODE!=='fb')return;
    advanceFbStep();
  };
  bar.style.display='block'; bar.textContent=label;
}
function hideRedBox(){currentFbTarget=null;currentFbLabel='';$('redbox').style.display='none';$('stepbar').style.display='none';}
function finishGuidance(){
  hideRedBox();
  $('fbDone').textContent=t('guideDone');
  $('fbDone').classList.add('on');
  $('fbStatus').textContent='';
  speak({zh:'太棒了！您的帖子已经成功发布！',bm:'Hebat! Siaran anda telah diterbitkan!',en:'Fantastic! Your post has been published!'}[LANG]);
}

/* ---------- MODE 2: translate + scam guard ---------- */
function clearTranslations(){
  document.querySelectorAll('.badge-tr').forEach(function(b){b.remove();});
  $('scamBanner').classList.remove('on');
}
// Unified with the Android app's scam patterns (IlmuApiClient.kt
// detectLocalScamPatterns). NOTE: JS \\b does NOT match between CJK and
// non-CJK characters, so Chinese terms are plain alternations with no \\b.
// Regex literals (not new RegExp(string)) avoid double-escaping \\b inside the template.
var SCAM_SHARE_RE=/(?:(?:\\b(?:tac|otp|verification\\s+code|kod\\s+(?:tac|otp|pengesahan))\\b|验证码)[^.]{0,40}(?:\\b(?:beri|berikan|sebutkan|kongsi|share|provide|send|reveal)\\b|输入|告诉我|告诉|告訴|提供|发给我|转发)|(?:\\b(?:beri|berikan|sebutkan|kongsi|share|provide|send|reveal)\\b|输入|告诉我|告诉|告訴|提供|发给我|转发)[^.]{0,40}(?:\\b(?:tac|otp|verification\\s+code|kod\\s+(?:tac|otp|pengesahan))\\b|验证码))/i;
// .apk links, Macau-scam PDRM/LHDN/Bank Negara concrete threats, PosLaju
// parcel-fee phishing, guaranteed-profit investment/task scams, fake cash
// prizes, and account-suspended / 账户被冻结 threats.
var SCAM_RE=/\\.apk\\b|\\b(?:pdrm|lhdn|bank\\s+negara|polis\\s+diraja)\\b[^.]{0,60}(?:\\b(?:arrest|warrant|freeze|frozen|transfer|tahanan|waran|dibekukan)\\b|冻结|通缉|转账)|(?:pos\\s*laju|parcel|bungkusan|kurier)[\\s\\S]{0,120}?(?:ditahan|held|customs|kastam|bayar|pay)[\\s\\S]{0,120}?(?:pautan|link|http|\\.online|\\.xyz|\\.top|\\.vip|rm\\s*1|rm\\s*2)|(?:稳赚不赔|保本高息|日赚\\s*\\d+|每日返利|兼职刷单|刷单赚钱|点赞赚钱|guaranteed\\s+(?:daily\\s+)?(?:profit|return)s?|risk[- ]?free\\s+(?:profit|return|investment)|pelaburan\\s+(?:pulangan\\s+(?:tinggi|lumayan)|dijamin\\s+untung)|kerja\\s+sambilan\\s+(?:like|tekan|tugasan))|tahniah!?\\s+anda\\s+(?:telah\\s+)?(?:menang|memenangi)|congratulations\\s+you\\s+have\\s+won\\s+(?:a\\s+)?(?:cash|prize|rm\\s|myr|gift|reward|lottery|jackpot)|anda\\s+(?:telah\\s+)?menang\\s+.{0,30}\\b(?:hadiah|wang|tunai|rm\\s*\\d)|akaun\\s+anda\\s+telah\\s+disekat|akaun\\s+(?:dibekukan|disekat)|恭喜中奖|账户被冻结|账号被冻结|your\\s+account\\s+has\\s+been\\s+suspended|account\\s+suspended/i;
var SCAM_AID_KW_RE=/sumbangan\\s+tunai\\s+rahmah|\\bstr\\b|\\bmykasih\\b|\\bsara\\b|bantuan\\s+(?:tunai|kerajaan|rakyat|ewallet)|emadani|ebelia|政府援助金|生活援助|援助金/i;
var SCAM_AID_ACT_RE=/\\b(?:semak|tuntut|tebus|claim|daftar|sahkan|verify|klik|click|tekan|pautan)\\b|领取|点击|登记|申领|查领/i;
var SCAM_LINK_RE=/(?:https?:\\/\\/|www\\.|bit\\.ly\\/|tinyurl\\.com\\/|t\\.me\\/|\\b[a-z0-9-]+\\.(?:xyz|top|online|vip|cc|site|club|click|info|shop)\\b)/i;
var OFFICIAL_GOV_RE=/\\b(?:[a-z0-9-]+\\.)*gov\\.my\\b|mykasih\\.com\\.my/i;
// A negation shortly before the sharing verb ("Do not share", "Jangan
// kongsi", "切勿告诉") marks a legitimate bank reminder, not a scam.
var SCAM_NEG_RE=/(?:do\\s+not|don['’]t|never|jangan|切勿|不要|请勿)[\\s\\S]{0,28}(?:\\b(?:beri|berikan|sebutkan|kongsi|share|provide|send|reveal)\\b|输入|告诉我|告诉|告訴|提供|发给我|转发)/i;
// Clause separators: punctuation plus adversative words — "Do not worry, BUT
// send me your TAC" or "不要怕把验证码发给我" must not be exempted by leading negation.
var CLAUSE_SPLIT_RE=/[,;.!?，；。！？]|\\b(?:but|just|please|however|tetapi|tapi|namun)\\b|但是|不过|请把|把/g;
function looksLikeScam(text){
  text=String(text||'');
  // Line-by-line AND clause-by-clause: a negation in an earlier clause
  // ("Do not worry", "不要告诉别人") must never suppress a sharing request
  // in a later clause of the same line; the negation exemption only applies
  // within the very clause that contains the sharing request.
  var lines=text.split('\\n');
  for(var i=0;i<lines.length;i++){
    var line=lines[i];
    if(SCAM_RE.test(line))return true;
    if(SCAM_AID_KW_RE.test(line)&&SCAM_AID_ACT_RE.test(line)&&SCAM_LINK_RE.test(line)&&!OFFICIAL_GOV_RE.test(line))return true;
    var clauses=line.split(CLAUSE_SPLIT_RE);
    for(var c=0;c<clauses.length;c++){
      var clause=clauses[c];
      if(SCAM_SHARE_RE.test(clause)&&!SCAM_NEG_RE.test(clause))return true;
    }
  }
  return false;
}
var isTranslating=false;
function translateScreen(){
  if(isTranslating)return; // rapid re-clicks must not duplicate badges
  isTranslating=true;
  clearTranslations();
  var lines=[].slice.call(document.querySelectorAll('#page-notice .ln'));
  $('noticeStatus').textContent='⏳ '+t('translating');
  var payload={}; lines.forEach(function(el,i){payload[i+1]=el.getAttribute('data-line');});
  var targetName={zh:'Simplified Chinese (中文)',bm:'Bahasa Melayu',en:'English'}[LANG];
  var prompt='Translate each numbered line into '+targetName+'. Keep numbers and codes like RM 128.50 or dates unchanged. '+
    'Return ONLY a JSON object like {"1":"translation",...} covering every number. Lines: '+JSON.stringify(payload);
  var attempt=function(model){return apiChat(model,[{role:'user',content:prompt}]).then(parseJsonBlock);};
  attempt('ilmu-mini-v3.3')
    .catch(function(){return attempt('ilmu-glm-5.3-flash');})
    .then(function(map){
      lines.forEach(function(el,i){
        var v=map[String(i+1)]||map[i+1];
        if(!v)return;
        var b=document.createElement('span');b.className='badge-tr';b.textContent=v;
        el.parentNode.insertBefore(b,el.nextSibling);
      });
      $('noticeStatus').textContent='✅ '+t('translateDone');
    })
    .catch(function(err){$('noticeStatus').textContent='⚠️ Translation failed: '+err.message;})
    .then(function(){isTranslating=false;});
  scamGuard();
}
function scamGuard(){
  var texts=[].map.call(document.querySelectorAll('#page-notice .ln'),function(el){return el.getAttribute('data-line')||'';}).join('\\n');
  if(looksLikeScam(texts)){
    var banner=$('scamBanner');
    banner.textContent='🚨 '+t('scamWarn');
    banner.classList.add('on');
    speak(t('scamWarn'));
  }
}

/* ---------- MODE 3: privacy shield ---------- */
var shieldArmed=false;
function armShield(){shieldArmed=false;$('shieldOverlay').classList.remove('on');}
function triggerShield(){
  if(shieldArmed)return; shieldArmed=true;
  $('shieldOverlay').classList.add('on');
  speak({zh:'正在输入密码——隐私护盾已启动，我已暂停读取屏幕。',bm:'Kata laluan dikesan — Perisai Privasi aktif, saya telah berhenti membaca skrin.',en:'Password field detected — Privacy Shield is active, I have paused screen viewing.'}[LANG]);
}

/* ---------- MODE 4: chat + ASR + vault ---------- */
function addMsg(role,text){
  var d=document.createElement('div');d.className='msg '+role;d.textContent=text;
  $('chatLog').appendChild(d);
  var body=$('page-chat');body.scrollTop=body.scrollHeight;
}
function removeLastSysMsg(){
  var msgs=$('chatLog').querySelectorAll('.msg.sys');
  if(msgs.length)msgs[msgs.length-1].remove();
}
function sendChat(text){
  text=(text||'').trim(); if(!text)return;
  // Scrub BEFORE storing or sending: raw PII never reaches chatHistory
  // (persisted in this tab) nor the /v1/chat/completions proxy call.
  text=redactPii(text);
  addMsg('user',text); chatHistory.push({role:'user',content:text});
  $('chatInput').value='';
  addMsg('sys','⏳ ilmu-glm-5.3 is thinking…');
  var sys={role:'system',content:'You are JomBantu (贴心助手), a warm, patient AI phone companion for Malaysian seniors. Reply in the SAME language the user uses (Mandarin, Bahasa Melayu, English or Manglish). Keep replies short (under 80 words), warm, simple and encouraging. You may gently remind them to beware of scams if relevant.'};
  var hist=chatHistory.slice(-8);
  apiChat('ilmu-glm-5.3',[sys].concat(hist))
    .then(function(reply){
      removeLastSysMsg();
      chatHistory.push({role:'assistant',content:reply});
      addMsg('bot',reply); speak(reply);
    })
    .catch(function(err){removeLastSysMsg();addMsg('sys','⚠️ '+err.message);});
}
/* microphone: MediaRecorder -> /v1/audio/transcriptions (ilmu-asr-v4.2) */
var mediaRec=null, recChunks=[], recStream=null;
// Central stop path: stops the recorder + all mic tracks, clears the 30s cap
// timer and the .rec button state. When discard is true (mode switch), the
// onstop handler skips transcribing entirely.
function stopRecording(discard){
  var wasActive=Boolean(mediaRec&&mediaRec.state!=='inactive');
  recDiscarded=Boolean(discard);
  if(recTimer){clearTimeout(recTimer);recTimer=null;}
  if(wasActive){try{mediaRec.stop();}catch(e){}}
  if(recStream){try{recStream.getTracks().forEach(function(tr){tr.stop();});}catch(e){} recStream=null;}
  if(mediaRec)try{$('micBtn').classList.remove('rec');}catch(e){}
}
function toggleMic(){
  if(mediaRec&&mediaRec.state==='recording'){stopRecording(false);return;}
  if(!navigator.mediaDevices||!window.MediaRecorder){addMsg('sys','⚠️ Microphone not supported in this browser — please type instead.');return;}
  navigator.mediaDevices.getUserMedia({audio:true})
    .then(function(stream){
      if(MODE!=='chat'){ // user switched tabs while the permission prompt was open
        stream.getTracks().forEach(function(tr){tr.stop();});
        return;
      }
      recStream=stream; recChunks=[]; recDiscarded=false;
      mediaRec=new MediaRecorder(stream);
      mediaRec.ondataavailable=function(e){if(e.data.size)recChunks.push(e.data);};
      mediaRec.onstop=function(){
        try{if(recStream)recStream.getTracks().forEach(function(tr){tr.stop();});}catch(e){}
        $('micBtn').classList.remove('rec');
        removeLastSysMsg(); // clear the 🔴 Recording… bubble
        if(recDiscarded)return; // cancelled by setMode: never transcribe it
        var mime=(mediaRec.mimeType||'audio/webm').toLowerCase();
        // Safari records audio/mp4 — match filename extension to container.
        var ext='audio.webm';
        if(mime.indexOf('mp4')>=0||mime.indexOf('m4a')>=0)ext='audio.m4a';
        else if(mime.indexOf('ogg')>=0)ext='audio.ogg';
        var blob=new Blob(recChunks,{type:mime});
        var fd=new FormData();
        fd.append('model','ilmu-asr-v4.2');
        fd.append('file',blob,ext);
        addMsg('sys','⏳ ilmu-asr-v4.2 is transcribing…');
        fetch('/v1/audio/transcriptions',{method:'POST',body:fd})
          .then(function(r){if(!r.ok)return r.text().then(function(tx){throw new Error('ASR '+r.status+': '+tx);});return r.json();})
          .then(function(j){
            var msgs=$('chatLog').querySelectorAll('.msg.sys');
            if(msgs.length)msgs[msgs.length-1].remove();
            if(recDiscarded||MODE!=='chat')return;
            if(j&&j.text){sendChat(j.text);}
          })
          .catch(function(err){
            var msgs=$('chatLog').querySelectorAll('.msg.sys');
            if(msgs.length)msgs[msgs.length-1].remove();
            addMsg('sys','⚠️ '+err.message);});
      };
      mediaRec.start();
      $('micBtn').classList.add('rec');
      addMsg('sys','🔴 '+t('listenRec'));
      // 30s hard cap: a forgotten recording must never silently overflow the
      // 5 MB proxy limit — stop (and transcribe) at the boundary.
      recTimer=setTimeout(function(){stopRecording(false);},30000);
    })
    .catch(function(){addMsg('sys','⚠️ Could not access the microphone. Please type instead.');});
}
/* vault: WebCrypto AES-256-GCM, 100% local */
function b64(buf){var bytes=new Uint8Array(buf),s='';for(var i=0;i<bytes.length;i++)s+=String.fromCharCode(bytes[i]);return btoa(s);}
function unb64(str){var s=atob(str),bytes=new Uint8Array(s.length);for(var i=0;i<s.length;i++)bytes[i]=s.charCodeAt(i);return bytes;}
var VAULT_WORDS=['angsa','batu','cempaka','durian','embun','flora','gajah','harimau','indah','jagung','kenanga','lebah','matahari','nilam','oren','pantai','quantum','rotan','senja','tembusu','ubi','vanda','wau','xenia','yuran','zebra'];
function genPassword(){
  // 3 words + 4 digits, mirroring the Android passphrase shape
  // (word-word-word-1234) while staying a clearly-labelled browser demo.
  function word(){var a=new Uint32Array(1);crypto.getRandomValues(a);return VAULT_WORDS[a[0]%VAULT_WORDS.length];}
  function digits(){var a=new Uint32Array(1);crypto.getRandomValues(a);return String(a[0]%9000+1000);}
  return word()+'-'+word()+'-'+word()+'-'+digits();
}
function deriveKey(pass,salt){
  var enc=new TextEncoder();
  return crypto.subtle.importKey('raw',enc.encode(pass),'PBKDF2',false,['deriveKey'])
    .then(function(km){return crypto.subtle.deriveKey({name:'PBKDF2',salt:salt,iterations:150000,hash:'SHA-256'},km,{name:'AES-GCM',length:256},false,['encrypt','decrypt']);});
}
function vaultGenerate(){
  var pass=$('vaultPass').value.trim();
  if(!pass){$('vaultOut').classList.add('on');$('vaultOut').textContent='⚠️ Please enter a passphrase first.';return;}
  var plain=genPassword();
  var salt=crypto.getRandomValues(new Uint8Array(16));
  var iv=crypto.getRandomValues(new Uint8Array(12));
  deriveKey(pass,salt)
    .then(function(key){return crypto.subtle.encrypt({name:'AES-GCM',iv:iv},key,new TextEncoder().encode(plain));})
    .then(function(ct){
      vaultCipher={salt:b64(salt),iv:b64(iv),ct:b64(ct)}; vaultPass=plain;
      $('vaultOut').classList.add('on');
      $('vaultOut').textContent='Plain password (just generated): '+plain+
        ' | AES-256-GCM ciphertext: '+vaultCipher.ct;
      $('vaultReveal').disabled=false; $('vaultCopy').disabled=false;
    })
    .catch(function(err){$('vaultOut').classList.add('on');$('vaultOut').textContent='⚠️ '+err;});
}
function vaultReveal(){
  if(!vaultCipher)return;
  deriveKey($('vaultPass').value.trim(),unb64(vaultCipher.salt))
    .then(function(key){return crypto.subtle.decrypt({name:'AES-GCM',iv:unb64(vaultCipher.iv)},key,unb64(vaultCipher.ct));})
    .then(function(pt){
      var plain=new TextDecoder().decode(pt);
      vaultPass=plain; $('vaultCopy').disabled=false; // re-arm Copy on success
      $('vaultOut').classList.add('on');
      $('vaultOut').textContent='🔓 Decrypted locally with your passphrase: '+plain+' — never sent anywhere.';
    })
    .catch(function(){
      // Wrong passphrase: forget the last revealed plaintext so Copy can no
      // longer leak the previously decrypted password.
      vaultPass=null; $('vaultCopy').disabled=true;
      $('vaultOut').classList.add('on');
      $('vaultOut').textContent='⚠️ Wrong passphrase — cannot decrypt (this is the point of encryption!).';});
}
function vaultCopy(){
  if(!vaultPass)return;
  var ok=function(){ $('vaultCopy').textContent='Copied ✓';setTimeout(function(){$('vaultCopy').textContent='Copy';},1500);};
  var fail=function(){ $('vaultCopy').textContent='Copy failed';setTimeout(function(){$('vaultCopy').textContent='Copy';},1500);};
  if(navigator.clipboard&&navigator.clipboard.writeText){navigator.clipboard.writeText(vaultPass).then(ok,fail);}
  else{fail();} // no clipboard API: never claim success
}

/* ---------- health check ---------- */
function healthCheck(){
  var MODELS=['ilmu-glm-5.3','ilmu-glm-5.3-flash','ilmu-mini-v3.3','ilmu-vision-v1.3','ilmu-asr-v4.2','ilmu-tts-v2.1'];
  var box=$('modelBadges'); while(box.firstChild)box.removeChild(box.firstChild);
  MODELS.forEach(function(m){var s=document.createElement('span');s.className='badge';s.textContent=m;s.dataset.model=m;box.appendChild(s);});
  fetch('/api/health').then(function(r){return r.json().catch(function(){return null;});}).then(function(j){
    if(j&&j.ok===true){
      $('healthPill').textContent='✓ ILMU proxy LIVE';
      document.querySelectorAll('#modelBadges .badge').forEach(function(b){
        if(j.models&&j.models.indexOf(b.dataset.model)>=0)b.classList.add('live');
      });
    }else{
      $('healthPill').textContent='⚠ Degraded / Demo Fallback';
    }
  }).catch(function(){$('healthPill').textContent='⚠ Degraded / Demo Fallback';});
}

/* ---------- wire up ---------- */
document.addEventListener('DOMContentLoaded',function(){
  applyLang(); healthCheck();
  document.querySelectorAll('.langbar button').forEach(function(b){b.onclick=function(){LANG=b.dataset.lang;applyLang();};});
  document.querySelectorAll('.navbar button').forEach(function(b){b.onclick=function(){setMode(b.dataset.mode);};});
  $('guideBtn').onclick=startGuidance;
  $('translateBtn').onclick=translateScreen;
  // Seniors naturally tap the real control, not just the red box — advance
  // the step either way (mirrors the touch-passthrough behavior of the APK).
  $('fbComposerPrompt').addEventListener('click',function(){
    if(MODE!=='fb'||!fbSteps||fbStepIdx!==0)return; advanceFbStep();
  });
  $('fbPostBtn').addEventListener('click',function(){
    if(MODE!=='fb'||!fbSteps||fbStepIdx!==2)return; advanceFbStep();
  });
  $('maePassword').addEventListener('focus',triggerShield);
  $('maePassword').addEventListener('input',triggerShield);
  $('sendBtn').onclick=function(){sendChat($('chatInput').value);};
  $('chatInput').addEventListener('keydown',function(e){if(e.key==='Enter')sendChat($('chatInput').value);});
  $('micBtn').onclick=toggleMic;
  $('vaultGen').onclick=vaultGenerate;
  $('vaultReveal').onclick=vaultReveal;
  $('vaultCopy').onclick=vaultCopy;
  $('helpBubble').onclick=function(){$('helpTip').classList.toggle('on');};
  // Keep the pulsing red box glued to its target when the FB page scrolls
  // or the viewport resizes (getBoundingClientRect is viewport-relative).
  function repositionRedBox(){
    if(MODE==='fb'&&currentFbTarget)drawRedBox(currentFbTarget,currentFbLabel);
  }
  window.addEventListener('scroll',repositionRedBox,{passive:true});
  window.addEventListener('resize',repositionRedBox,{passive:true});
  $('page-fb').addEventListener('scroll',repositionRedBox,{passive:true});
});
})();
</script>
</body>
</html>`;
