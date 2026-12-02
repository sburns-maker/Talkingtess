"""Read-only local readiness report; no credentials, requests or model downloads."""
import importlib.util,json,os,pathlib,platform,shutil,sys,wave
ROOT=pathlib.Path(__file__).resolve().parent
def report():
    private=ROOT/"private"
    ref=private/"tess-reference.wav"
    seconds=None
    if ref.is_file():
        try:
            with wave.open(str(ref),"rb") as r: seconds=round(r.getnframes()/r.getframerate(),2)
        except (wave.Error,EOFError,OSError): pass
    return {"python":platform.python_version(),"platform":platform.system(),"free_disk_gb":round(shutil.disk_usage(ROOT).free/1024**3,1),
        "ollama_available":shutil.which("ollama") is not None,"node_available":shutil.which("node") is not None,
        "voice_environment":(ROOT/".venv-voice"/("Scripts/python.exe" if os.name=="nt" else "bin/python")).is_file(),
        "portrait_present":(private/"tess-portrait.webp").is_file(),"reference_duration_seconds":seconds,
        "chatgpt_sdk_built":(private/"siwc-devkit/packages/local/dist/index.js").is_file(),
        "motion_clips":sum(1 for p in private.glob("tess-*.mp4") if p.is_file())}
if __name__=="__main__": print(json.dumps(report(),indent=2))
