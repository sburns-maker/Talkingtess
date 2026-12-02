"""First-install asset and speech checks. No external inference API."""
import argparse
import json
import pathlib
import tempfile
import time
import wave
from voice.client import Worker

ROOT = pathlib.Path(__file__).resolve().parent

def check_wav(path):
    with wave.open(str(path), "rb") as audio:
        frames = audio.getnframes()
        rate = audio.getframerate()
        if rate <= 0 or frames <= 0 or not audio.readframes(1):
            raise ValueError("Empty or invalid WAV")
        seconds = frames / rate
        if not 0 < seconds <= 120:
            raise ValueError("Unexpected WAV duration")
        return round(seconds, 3)

def assets(private):
    portrait = private / "tess-portrait.webp"
    with portrait.open("rb") as f:
        header = f.read(12)
    if header[:4] != b"RIFF" or header[8:12] != b"WEBP":
        raise ValueError("Canonical portrait must be WebP")
    return {"portrait": True, "reference_seconds": check_wav(private / "tess-reference.wav")}

def check_speech(private, worker):
    ref = private / "tess-reference.wav"
    check_wav(ref)
    with tempfile.TemporaryDirectory() as tmp:
        result = {}
        for stage in ("first", "warm"):
            out = pathlib.Path(tmp) / (stage + ".wav")
            start = time.monotonic()
            worker.request({"op": "speak", "text": "Hello. It is lovely to see you.", "reference": str(ref), "output": str(out)}, timeout=600)
            result[stage + "_synthesis_seconds"] = round(time.monotonic() - start, 2)
            result[stage + "_audio_seconds"] = check_wav(out)
        start = time.monotonic()
        response = worker.request({"op": "transcribe", "input": str(ref)}, timeout=600)
        if not isinstance(response.get("text"), str) or not response["text"].strip():
            raise ValueError("Reference transcription was empty")
        result["transcription_seconds"] = round(time.monotonic() - start, 2)
        return result

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--speech", action="store_true")
    args = parser.parse_args()
    private = ROOT / "private"
    report = assets(private)
    if args.speech:
        import os
        python = ROOT / ".venv-voice" / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
        worker = Worker(python, ROOT / "voice/worker.py")
        try:
            report.update(check_speech(private, worker))
        finally:
            worker.close()
    print(json.dumps(report, indent=2))

if __name__ == "__main__":
    main()
