"""Optional offline SadTalker clip rendering, never a real-time claim."""
import os,pathlib,tempfile,subprocess,wave
def configured(private):
    root=os.getenv("TESS_SADTALKER_ROOT","")
    python=os.getenv("TESS_SADTALKER_PYTHON","")
    return bool(root and python and pathlib.Path(root).is_absolute() and pathlib.Path(python).is_absolute() and (pathlib.Path(root)/"inference.py").is_file() and pathlib.Path(python).is_file() and (private/"tess-render.png").is_file())
def generate(private,audio):
    if not configured(private): raise RuntimeError("Offline renderer is not configured")
    root=pathlib.Path(os.environ["TESS_SADTALKER_ROOT"])
    python=pathlib.Path(os.environ["TESS_SADTALKER_PYTHON"])
    with tempfile.TemporaryDirectory() as temp:
        folder=pathlib.Path(temp)
        wav=folder/"speech.wav";wav.write_bytes(audio)
        with wave.open(str(wav),"rb") as w:
            if not 0<w.getnframes()/w.getframerate()<=30: raise ValueError("Video reply exceeds 30 seconds")
        results=folder/"output";results.mkdir()
        subprocess.run([str(python),str(root/"inference.py"),"--cpu","--driven_audio",str(wav),"--source_image",str(private/"tess-render.png"),"--result_dir",str(results),"--preprocess","full","--size","256"],cwd=root,check=True,timeout=600,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        candidates=list(results.glob("*.mp4"))
        if len(candidates)!=1: raise RuntimeError("Renderer did not produce one clip")
        p=candidates[0]
        if not 12<=p.stat().st_size<=64*1024*1024: raise RuntimeError("Invalid clip size")
        with p.open("rb") as f:
            if f.read(12)[4:8]!=b"ftyp": raise RuntimeError("Not a valid MP4 container")
        return p.read_bytes()
