import json, os, platform, time, urllib.request, subprocess
MODEL = os.environ.get("TESS_MODEL", "qwen2.5:7b")
print("OS:", platform.platform(), "CPU:", platform.processor())
if platform.system() == "Windows":
    subprocess.run(["powershell","-NoProfile","-Command","Get-CimInstance Win32_VideoController | Select-Object Name,DriverVersion; Get-CimInstance Win32_ComputerSystem | Select-Object TotalPhysicalMemory"],check=False)
payload = {"model":MODEL,"prompt":"Say hello in one short sentence.","stream":False,"options":{"num_predict":32}}
req = urllib.request.Request("http://127.0.0.1:11434/api/generate",data=json.dumps(payload).encode(),headers={"Content-Type":"application/json"})
start=time.monotonic()
with urllib.request.urlopen(req,timeout=300) as res:
    data=json.load(res)
if not data.get("done") or not data.get("response"): raise RuntimeError("Incomplete inference")
print("Elapsed seconds:",round(time.monotonic()-start,2))
n=data.get("eval_count",0); d=data.get("eval_duration",0)
if d: print("Generation tokens/sec:",round(n/(d/1e9),2))
subprocess.run(["ollama","ps"],check=False)
