"""Local-only Talkingtess runtime. No paid API calls."""
import json, os, pathlib, sqlite3, subprocess, sys, tempfile, threading, urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
ROOT=pathlib.Path(__file__).resolve().parent
PRIVATE=ROOT/"private"
MODEL=os.getenv("TESS_MODEL","qwen2.5:7b")
HOSTS=("127.0.0.1:8765","localhost:8765")
LOCK=threading.Lock()
def db():
    PRIVATE.mkdir(exist_ok=True)
    c=sqlite3.connect(PRIVATE/"history.sqlite")
    c.execute("CREATE TABLE IF NOT EXISTS messages(id INTEGER PRIMARY KEY, role TEXT, content TEXT)")
    return c
def history():
    with db() as c:
        return [{"role":r,"content":t} for r,t in reversed(c.execute("SELECT role,content FROM messages ORDER BY id DESC LIMIT 20").fetchall())]
def reply(text):
    messages=[{"role":"system","content":"You are Tess, a warm, witty AI assistant. Be accurate and transparent about your capabilities. Do not invent real-world actions or personal memories."}]+history()+[{"role":"user","content":text}]
    payload={"model":MODEL,"stream":False,"messages":messages,"options":{"num_predict":256}}
    req=urllib.request.Request("http://127.0.0.1:11434/api/chat",data=json.dumps(payload).encode(),headers={"Content-Type":"application/json"})
    with urllib.request.urlopen(req,timeout=180) as res:
        answer=json.load(res)["message"]["content"]
    if not isinstance(answer,str) or not answer.strip(): raise ValueError("Empty reply")
    with db() as c:
        c.executemany("INSERT INTO messages(role,content) VALUES (?,?)",[("user",text),("assistant",answer)])
    return answer
def voice_python():
    return ROOT/".venv-voice"/("Scripts/python.exe" if os.name=="nt" else "bin/python")
def voice_ready():
    return voice_python().is_file() and (PRIVATE/"tess-reference.wav").is_file()
def synthesize(text):
    if not voice_ready(): raise RuntimeError("Voice not configured")
    with tempfile.TemporaryDirectory() as tmp:
        out=pathlib.Path(tmp)/"speech.wav"
        subprocess.run([str(voice_python()),str(ROOT/"voice/local_voice.py"),"--reference",str(PRIVATE/"tess-reference.wav"),"--output",str(out),"--text",text],check=True,timeout=300,capture_output=True)
        return out.read_bytes()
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
    def do_GET(self):
        if not self.allowed(): return self.output(403,{"error":"Local access only"})
        routes={"/":(ROOT/"ui.html","text/html; charset=utf-8"),"/portrait":(PRIVATE/"tess-portrait.webp","image/webp"),"/reference":(PRIVATE/"tess-reference.wav","audio/wav")}
        if self.path in routes:
            p,mime=routes[self.path]
            if p.is_file(): return self.respond(200,p.read_bytes(),mime)
        if self.path=="/status": return self.output(200,{"voice":voice_ready(),"portrait":(PRIVATE/"tess-portrait.webp").is_file(),"reference":(PRIVATE/"tess-reference.wav").is_file(),"model":MODEL})
        if self.path=="/history": return self.output(200,history())
        return self.output(404,{"error":"Not found"})
    def do_POST(self):
        if not self.allowed(): return self.output(403,{"error":"Local access only"})
        if self.headers.get_content_type()!="application/json": return self.output(415,{"error":"JSON required"})
        try:
            n=int(self.headers.get("Content-Length","0"))
            if not 0<n<=16384: raise ValueError()
            data=json.loads(self.rfile.read(n))
            if not isinstance(data,dict): raise ValueError()
            text=data.get("text","")
            if not isinstance(text,str) or len(text)>8000: raise ValueError()
        except (ValueError,TypeError): return self.output(400,{"error":"Invalid request"})
        if not LOCK.acquire(blocking=False): return self.output(409,{"error":"Another request is running"})
        try:
            if self.path=="/clear":
                with db() as c: c.execute("DELETE FROM messages")
                return self.output(200,{"ok":True})
            if self.path=="/chat" and text.strip(): return self.output(200,{"reply":reply(text)})
            if self.path=="/speak" and 0<len(text.strip())<=1000: return self.respond(200,synthesize(text),"audio/wav")
            return self.output(400,{"error":"Invalid operation"})
        except (OSError,ValueError,KeyError,RuntimeError,subprocess.SubprocessError):
            return self.output(503,{"error":"Local engine unavailable or failed. Check installation and reference assets."})
        finally: LOCK.release()
if __name__=="__main__":
    print("Talkingtess: http://127.0.0.1:8765")
    ThreadingHTTPServer(("127.0.0.1",8765),Handler).serve_forever()
