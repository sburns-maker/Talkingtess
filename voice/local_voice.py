"""Generate local reference-conditioned speech. No external inference service."""
import argparse, pathlib, time, wave
def main():
    p=argparse.ArgumentParser()
    p.add_argument("--reference",required=True,type=pathlib.Path)
    p.add_argument("--output",required=True,type=pathlib.Path)
    p.add_argument("--text",required=True)
    a=p.parse_args()
    if not a.reference.is_file(): p.error("Canonical WAV reference missing")
    if not a.text.strip() or len(a.text)>1000: p.error("Use 1–1000 characters")
    if a.output.exists(): p.error("Refusing to overwrite output")
    import torch
    import torchaudio
    from chatterbox.tts import ChatterboxTTS
    started=time.monotonic()
    # CPU baseline; AMD acceleration must be independently validated.
    model=ChatterboxTTS.from_pretrained(device="cpu")
    audio=model.generate(a.text,audio_prompt_path=str(a.reference))
    a.output.parent.mkdir(parents=True,exist_ok=True)
    torchaudio.save(str(a.output),audio.cpu(),model.sr)
    with wave.open(str(a.output),"rb") as f:
        duration=f.getnframes()/f.getframerate()
    print("Audio seconds:",round(duration,2),"Elapsed:",round(time.monotonic()-started,2))
if __name__=="__main__": main()
