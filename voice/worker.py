"""Persistent local speech and transcription worker, JSON-lines over stdin/stdout."""
import contextlib, json, pathlib, sys
tts = stt = None
def execute(req):
    global tts, stt
    if req["op"] == "speak":
        import torchaudio
        from chatterbox.tts import ChatterboxTTS
        if tts is None: tts = ChatterboxTTS.from_pretrained(device="cpu")
        audio = tts.generate(req["text"], audio_prompt_path=req["reference"])
        torchaudio.save(req["output"], audio.cpu(), tts.sr, encoding="PCM_S", bits_per_sample=16)
        return {}
    if req["op"] == "transcribe":
        from faster_whisper import WhisperModel
        if stt is None: stt = WhisperModel("base.en", device="cpu", compute_type="int8")
        segments, _ = stt.transcribe(req["input"], beam_size=1, vad_filter=True)
        return {"text":" ".join(s.text.strip() for s in segments).strip()}
    raise ValueError("Unknown operation")
for line in sys.stdin:
    try:
        with contextlib.redirect_stdout(sys.stderr):
            result = execute(json.loads(line))
        print(json.dumps({"ok":True, **result}), flush=True)
    except Exception:
        print(json.dumps({"ok":False,"error":"Local audio engine failed; check dependencies and model downloads."}), flush=True)
