# Talkingtess

Local-first audiovisual assistant. No paid API or external avatar service required by design. Initial milestone: local text conversation via Ollama. Voice cloning, animation and private memory are not yet implemented.

## Run on Windows
Install Python 3.11+ and Ollama from https://ollama.com/download. Start Ollama, then run `ollama pull qwen2.5:7b` (model download requires internet and disk space). Run `python app.py` and open http://127.0.0.1:8765. The launcher binds only to loopback. Do not expose it publicly. Remote access will require authenticated HTTPS access, not a raw port forward.

Set TESS_MODEL to override the model. Hardware acceleration and latency must be tested on the target computer. No ChatGPT account credentials are required.

## Roadmap
1. Local text and latency benchmark.
2. Local speech recognition and reference-conditioned voice synthesis, using authorized private assets.
3. Facial animation backend benchmark on AMD or CPU.
4. Authenticated private mobile interface and streaming.
5. Opt-in editable memory.

Keep reference photos, voice samples, personal history and credentials out of this public repository. Do not upload assets to external providers without permission.
