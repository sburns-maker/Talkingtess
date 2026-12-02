# TalkingTess

Local-first personal AI assistant. No paid API required for the local runtime.

## Windows quick start
Install Python 3.11 (with launcher) and Ollama from their official sites. Download or clone this repository, then double-click install.cmd. Setup pulls the configured local model, runs an inference benchmark, and offers optional local voice dependencies. First downloads require internet and disk space. Use start.ps1 for subsequent launches (PowerShell). Open http://127.0.0.1:8765.

Put the canonical portrait at private/tess-portrait.webp and approved reference audio at private/tess-reference.wav. These files are deliberately ignored by Git. See docs/voice.md. Speech synthesis is CPU-first and keeps the model loaded in a worker after the first request; it is experimental, not real-time. Voice weights may download at first use.

## Features and limits
- Local model chat and recent conversation context, persisted in unencrypted local SQLite; clear history via UI.
- Original portrait and reference audio playback, optional locally synthesized replies.
- Loopback-only HTTP server with Host and Origin checks. Not suitable for public exposure or shared machines. No remote access yet.
- ChatGPT plan provider adapter exists, but official sign-in SDK and UI are NOT integrated. No paid fallback.
- Push-to-record microphone input and local transcription, with transcript review before sending.
- Optional muted motion clips for idle, listening, thinking and speaking; use private/tess-idle.mp4 or private/tess-idle-1.mp4 through -3.mp4, and equivalent names for other states. No generated lip synchronization. Missing clips fall back to portrait motion.
- Live facial animation, streaming and mobile authentication are not implemented.
- Windows and target AMD performance are not yet validated.
- Use only assets with appropriate reproduction and distribution rights.

Run python -m unittest discover -s tests and node --test chatgpt/adapter.test.mjs for local mocked checks. No actual model inference is asserted by these tests.

## Cost controls
Local model and voice inference have no per-call service fees; hardware, storage, internet and power are separate. Keep API credentials and personal data out of Git. Do not expose the Ollama port.
