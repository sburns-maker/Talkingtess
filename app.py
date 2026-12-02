"""Local Talkingtess runtime; optional personal ChatGPT plan provider."""
from contextlib import contextmanager
import json, os, pathlib, sqlite3, subprocess, sys, tempfile, threading, urllib.request, base64, binascii
from voice.client import Worker
import avatar, memory, shutil, vision, render
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
ROOT=pathlib.Path(__file__).resolve().parent
PRIVATE=ROOT/"private"
MODEL=os.getenv("TESS_MODEL","qwen2.5:7b")
HOSTS=("127.0.0.1:8765","localhost:8765")
LOCK=threading.Lock()
AVATAR_STATES=("idle","listening","thinking","speaking")
def avatar_clips():
    return {state:([0] if (PRIVATE/f"tess-{state}.mp4").is_file() else [])+[i for i in range(1,4) if (PRIVATE/f"tess-{state}-{i}.mp4").is_file()] for state in AVATAR_STATES}
@contextmanager
def db(provider="local"):
    if provider not in ("local","chatgpt"): raise ValueError("Unknown provider")
    PRIVATE.mkdir(exist_ok=True)
    c=sqlite3.connect(PRIVATE/("history.sqlite" if provider=="local" else "cloud-history.sqlite"))
    try:
        with c:
            c.execute("CREATE TABLE IF NOT EXISTS messages(id INTEGER PRIMARY KEY, role TEXT, content TEXT)")
            yield c
    finally:
        c.close()
def history(provider="local"):
    with db(provider) as c:
        return [{"role":r,"content":t} for r,t in reversed(c.execute("SELECT role,content FROM messages ORDER BY id DESC LIMIT 20").fetchall())]
def cloud_ready():
    return os.name=="nt" and shutil.which("node") is not None and (PRIVATE/"siwc-devkit/packages/local/dist/index.js").is_file()
def cloud(op, **kwargs):
    if not cloud_ready(): raise RuntimeError("ChatGPT SDK not installed")
    req={"op":op,**kwargs}
    try:
        res=subprocess.run(["node",str(ROOT/"chatgpt/host.mjs")],input=json.dumps(req),text=True,encoding="utf-8",capture_output=True,timeout=300,check=True)
        result=json.loads(res.stdout)
        if not result.get("ok"): raise RuntimeError("ChatGPT authorization or plan usage failed. Check Settings > Usage; local AI is available.")
        return result["value"]
    except (subprocess.SubprocessError,ValueError,KeyError) as e:
        raise RuntimeError("ChatGPT connection unavailable") from e
def reply(text,provider="local",model=None,include_cloud_history=False):
    messages=[{"role":"system","content":"You are Tess, a warm, witty AI assistant. Be accurate and transparent about your capabilities. Do not invent real-world actions or personal memories. Keep spoken answers conversational and concise. "+memory.context(PRIVATE)}]+history()+[{"role":"user","content":text}]
    if provider=="chatgpt":
        # Never send local history or notes; prior cloud turns require explicit opt-in.
        if not isinstance(model,str) or not model: raise ValueError("Choose a ChatGPT model")
        prior=history("chatgpt")[-18:] if include_cloud_history is True else []
        answer=cloud("reply",model=model,messages=prior+[{"role":"user","content":text}])["reply"]
    elif provider=="local":
        payload={"model":MODEL,"stream":False,"messages":messages,"options":{"num_predict":256}}
        req=urllib.request.Request("http://127.0.0.1:11434/api/chat",data=json.dumps(payload).encode(),headers={"Content-Type":"application/json"})
        with urllib.request.urlopen(req,timeout=180) as res:
            answer=json.load(res)["message"]["content"]
    else: raise ValueError("Unknown provider")
    if not isinstance(answer,str) or not answer.strip(): raise ValueError("Empty reply")
    with db(provider) as c:
        c.executemany("INSERT INTO messages(role,content) VALUES (?,?)",[("user",text),("assistant",answer)])
    return answer
def voice_python():
    return ROOT/".venv-voice"/("Scripts/python.exe" if os.name=="nt" else "bin/python")
def voice_ready():
    return voice_python().is_file() and (PRIVATE/"tess-reference.wav").is_file() and (PRIVATE/"voice-ready.json").is_file()
AUDIO = Worker(voice_python(), ROOT/"voice/worker.py")
def synthesize(text):
    if not voice_ready(): raise RuntimeError("Voice not configured")
    with tempfile.TemporaryDirectory() as tmp:
        out=pathlib.Path(tmp)/"speech.wav"
        AUDIO.request({"op":"speak","reference":str(PRIVATE/"tess-reference.wav"),"output":str(out),"text":text})
        return out.read_bytes()
def transcribe(encoded):
    if not voice_ready(): raise RuntimeError("Audio preflight has not passed")
    raw=base64.b64decode(encoded,validate=True)
    if not 0<len(raw)<=8*1024*1024: raise ValueError("Invalid audio size")
    with tempfile.TemporaryDirectory() as tmp:
        p=pathlib.Path(tmp)/"recording.webm"
        p.write_bytes(raw)
        return AUDIO.request({"op":"transcribe","input":str(p)})["text"]
class Handler(BaseHTTPRequestHandler):
    def respond(self,status,data,mime):
        self.send_response(status)
        self.send_header("Content-Type",mime)
        self.send_header("Cache-Control","no-store")
        self.send_header("X-Content-Type-Options","nosniff")
        self.send_header("Content-Length",str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    def output(self,status,data):
        self.respond(status,json.dumps(data).encode(),"application/json")
    def allowed(self):
        return self.headers.get("Host") in HOSTS and self.headers.get("Origin") in (None,*("http://"+h for h in HOSTS))
    def video(self,p):
        size=p.stat().st_size
        if not 0<size<=64*1024*1024: return self.output(413,{"error":"Invalid video size"})
        start,end=0,size-1
        requested=self.headers.get("Range")
        if requested:
            try:
                unit,span=requested.split("=",1)
                a,b=span.split("-",1)
                if unit!="bytes" or not (a or b): raise ValueError()
                if a: start=int(a); end=min(int(b),size-1) if b else size-1
                else: start=max(0,size-int(b))
                if not 0<=start<=end<size: raise ValueError()
            except ValueError:
                self.send_response(416); self.send_header("Content-Range",f"bytes */{size}"); self.send_header("Content-Length","0"); self.end_headers(); return
        self.send_response(206 if requested else 200)
        self.send_header("Content-Type","video/mp4")
        self.send_header("Cache-Control","no-store")
        self.send_header("Accept-Ranges","bytes")
        if requested: self.send_header("Content-Range",f"bytes {start}-{end}/{size}")
        self.send_header("Content-Length",str(end-start+1)); self.end_headers()
        with p.open("rb") as f:
            f.seek(start); remaining=end-start+1
            try:
                while remaining:
                    chunk=f.read(min(65536,remaining))
                    if not chunk: break
                    self.wfile.write(chunk); remaining-=len(chunk)
            except (BrokenPipeError,ConnectionResetError): pass
    def do_GET(self):
        if not self.allowed(): return self.output(403,{"error":"Local access only"})
        if self.path in ("/avatar.js","/camera.js","/playback.js"): return self.respond(200,(ROOT/self.path[1:]).read_bytes(),"text/javascript; charset=utf-8")
        for state,indices in avatar_clips().items():
            for i in indices:
                if self.path==f"/avatar/{state}/{i}": return self.video(PRIVATE/(f"tess-{state}-{i}.mp4" if i else f"tess-{state}.mp4"))
        routes={"/":(ROOT/"ui.html","text/html; charset=utf-8"),"/portrait":(PRIVATE/"tess-portrait.webp","image/webp"),"/reference":(PRIVATE/"tess-reference.wav","audio/wav")}
        if self.path in routes:
            p,mime=routes[self.path]
            if p.is_file(): return self.respond(200,p.read_bytes(),mime)
        if self.path.startswith("/motion/"):
            p=avatar.clip(PRIVATE,self.path.removeprefix("/motion/"))
            if p is not None: return self.video(p)
        if self.path=="/status": return self.output(200,{"voice":voice_ready(),"portrait":(PRIVATE/"tess-portrait.webp").is_file(),"reference":(PRIVATE/"tess-reference.wav").is_file(),"model":MODEL,"microphone":voice_ready(),"clips":avatar_clips(),"chatgpt":cloud_ready(),"render":render.configured(PRIVATE),"vision_model":vision.MODEL,"application":"TalkingTess"})
        if self.path=="/memory": return self.output(200,memory.list_notes(PRIVATE))
        if self.path=="/history": return self.output(200,history())
        if self.path=="/history/chatgpt": return self.output(200,history("chatgpt"))
        return self.output(404,{"error":"Not found"})
    def do_POST(self):
        if not self.allowed(): return self.output(403,{"error":"Local access only"})
        if self.headers.get_content_type()!="application/json": return self.output(415,{"error":"JSON required"})
        try:
            n=int(self.headers.get("Content-Length","0"))
            if not 0<n<=(12*1024*1024 if self.path in ("/transcribe","/vision") else 65536): raise ValueError()
            data=json.loads(self.rfile.read(n))
            if not isinstance(data,dict): raise ValueError()
            text=data.get("text","")
            if not isinstance(text,str) or len(text)>8000: raise ValueError()
        except (ValueError,TypeError): return self.output(400,{"error":"Invalid request"})
        if not LOCK.acquire(blocking=False): return self.output(409,{"error":"Another request is running"})
        try:
            if self.path=="/memory/add": return self.output(200,{"id":memory.add(PRIVATE,text)})
            if self.path=="/memory/remove":
                memory.remove(PRIVATE,data.get("id")); return self.output(200,{"ok":True})
            if self.path in ("/cloud/status","/cloud/connect","/cloud/models","/cloud/disconnect"):
                return self.output(200,cloud(self.path.rsplit("/",1)[1]))
            if self.path=="/vision": return self.output(200,{"reply":vision.inspect_image(data.get("image"),text)})
            if self.path=="/render" and 0<len(text.strip())<=500:
                if not render.configured(PRIVATE): return self.output(503,{"error":"Offline renderer not configured"})
                return self.respond(200,render.generate(PRIVATE,synthesize(text)),"video/mp4")
            if self.path=="/transcribe":
                encoded=data.get("audio")
                if not isinstance(encoded,str): return self.output(400,{"error":"Audio required"})
                return self.output(200,{"text":transcribe(encoded)})
            if self.path=="/clear":
                with db(data.get("provider","local")) as c: c.execute("DELETE FROM messages")
                return self.output(200,{"ok":True})
            if self.path=="/chat" and text.strip(): return self.output(200,{"reply":reply(text,data.get("provider","local"),data.get("model"),data.get("include_cloud_history") is True)})
            if self.path=="/speak" and 0<len(text.strip())<=1000: return self.respond(200,synthesize(text),"audio/wav")
            return self.output(400,{"error":"Invalid operation"})
        except ValueError:
            return self.output(400,{"error":"Invalid input or configuration"})
        except RuntimeError as e:
            return self.output(503,{"error":str(e) if str(e).startswith("ChatGPT") else "Local engine unavailable or failed."})
        except (OSError,KeyError,TypeError,subprocess.SubprocessError):
            return self.output(503,{"error":"Local engine unavailable or failed. Check installation and reference assets."})
        finally: LOCK.release()
if __name__=="__main__":
    print("Talkingtess: http://127.0.0.1:8765")
    ThreadingHTTPServer(("127.0.0.1",8765),Handler).serve_forever()
