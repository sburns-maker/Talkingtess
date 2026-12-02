# TalkingTess

Experimental local-first personal audiovisual assistant. Local inference has no per-call service fees. Not a production-ready release.

## Windows guided setup
Download the repository and the authorized TalkingTess-local-assets.zip separately; place the ZIP next to install.cmd. Double-click install.cmd. The script offers to install missing Python 3.11 and Ollama prerequisites with Windows Package Manager, imports and validates the canonical assets, downloads the local model, runs mocked regression checks and a real local inference benchmark, then offers speech and optional ChatGPT setup. A restart or manual prerequisite installation may be needed. Use start.cmd for subsequent launches. See [first-install guide](docs/first-install.md). The canonical portrait and WAV are required; speech is enabled only after the actual two-pass synthesis and transcription preflight succeeds. The optional speech package pins do not constitute a complete dependency lock. The optional ChatGPT SDK needs Git and Node 22.12+. Review SDK licensing and plan usage before connecting. Do not enable extra credit spending unless you intend it.

## Implemented features
Local Ollama chat with recent conversation history; editable persistent notes; original portraits and voice reference; experimental local CPU speech synthesis and microphone transcription; persistent audio worker; optional automatic transcript submission; stopping audio at the start of a new turn; optional muted avatar motion clips (idle/listening/thinking/speaking, up to four per state). Missing clips fall back to still portrait motion. Clips are not synchronized lip motion. All local storage is unencrypted; keep it on a private Windows account. Server binds to loopback only.

Optional personal ChatGPT sign-in uses a pinned official SDK, Windows DPAPI protected credentials, dynamic registration and an explicit provider choice. Cloud requests send the current message and optionally up to 18 prior ChatGPT turns when explicitly enabled. Local Ollama history and memory notes remain separate. No API-key fallback. This integration is experimental and has not yet been authenticated or tested on Windows. Use ChatGPT Settings > Usage to manage allowance and any additional credits.

## Optional experimental features
Local camera snapshots via an installed Ollama vision model; a separate Tailscale Serve identity-gated mobile voice/text gateway with portrait, motion clips and separate saved history; offline talking-video rendering using a separately installed SadTalker CPU environment; and a playback stop gate that suppresses late audio/video. None is a validated real-time video-call feature. See docs/experimental-video-mobile.md. No mobile endpoint is activated by installation. After desktop acceptance, use start-mobile.cmd for guided private phone access; see docs/mobile-setup.md.

## What is not implemented
Live photorealistic lip sync, full-duplex speech interruption or server-side cancellation, live mobile video calls, continuous camera awareness, automatic updates, calendar/email tools and commercial sales deployment. See docs/acceptance.md and docs/remote-and-business.md. Do not expose the local HTTP server or Ollama port. Do not commit secrets or personal data. Only distribute assets and models with appropriate rights.

## Checks
Run python -m unittest discover -s tests -v, node --test chatgpt/adapter.test.mjs and node tests/check-ui.mjs. Mocked tests do not validate real inference, voice quality or GPU acceleration. Run python diagnostics.py for a nonsecret readiness report.
