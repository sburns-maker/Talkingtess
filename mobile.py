"""Private local-only mobile audiovisual gateway behind Tailscale Serve."""
import os,json,threading,urllib.request,urllib.error,pathlib,hmac,sqlite3,re,contextlib
import app
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from urllib.parse import urlsplit
ROOT=pathlib.Path(__file__).resolve().parent
LOCK=threading.Lock()
def allowed(headers,login,origin,post=False):
    return bool(login and origin and hmac.compare_digest(headers.get("Tailscale-User-Login","").encode(),login.encode()) and (not post or headers.get("Origin")==origin))
def ask(messages):
    if not isinstance(messages,list) or not 1<=len(messages)<=12 or any(not isinstance(m,dict) or m.get("role") not in ("user","assistant") or not isinstance(m.get("content"),str) or not 0<len(m["content"])<=2000 for m in messages) or messages[-1]["role"]!="user": raise ValueError("Invalid conversation")
    clean=[{"role":m["role"],"content":m["content"]} for m in messages]
    payload={"model":os.getenv("TESS_MODEL","qwen2.5:7b"),"stream":False,"messages":[{"role":"system","content":"You are Tess, a warm, witty AI assistant. You are in a separate mobile session. You have no access to desktop memory or tools."}]+clean,"options":{"num_predict":256}}
    req=urllib.request.Request("http://127.0.0.1:11434/api/chat",data=json.dumps(payload).encode(),headers={"Content-Type":"application/json"})
    with urllib.request.urlopen(req,timeout=180) as r: return json.load(r)["message"]["content"]
@contextlib.contextmanager
def database():
    app.PRIVATE.mkdir(exist_ok=True)
    c=sqlite3.connect(app.PRIVATE/"mobile-history.sqlite")
    try:
        with c:
            c.execute("CREATE TABLE IF NOT EXISTS messages(id INTEGER PRIMARY KEY, role TEXT, content TEXT)")
            yield c
    finally: c.close()
def history():
    with database() as c:
        return [{"role":r,"content":t} for r,t in reversed(c.execute("SELECT role,content FROM messages ORDER BY id DESC LIMIT 20").fetchall())]
def mobile_reply(text):
    if not isinstance(text,str) or not 0<len(text.strip())<=2000: raise ValueError("Invalid text")
    answer=ask(history()[-10:]+[{"role":"user","content":text.strip()}])
    if not isinstance(answer,str) or not answer.strip(): raise ValueError("Empty reply")
    answer=answer[:2000]
    with database() as c:
        c.executemany("INSERT INTO messages(role,content) VALUES (?,?)",[("user",text.strip()),("assistant",answer)])
    return answer
def route(path,method):
    if method=="GET":
        if path in ("/status","/portrait","/reference"): return path
        if re.fullmatch(r"/avatar/(idle|listening|thinking|speaking)/[0-3]",path): return path
    if method=="POST" and path in ("/speak","/transcribe","/render"): return path
    return None
def desktop_request(path,method,data=None,range_header=None):
    target=route(path,method)
    if target is None: raise ValueError("Route denied")
    headers={"Content-Type":"application/json"} if method=="POST" else {}
    if range_header and method=="GET": headers["Range"]=range_header
    req=urllib.request.Request("http://127.0.0.1:8765"+target,data=json.dumps(data).encode() if method=="POST" else None,headers=headers,method=method)
    try: response=urllib.request.urlopen(req,timeout=1000 if path=="/render" else 350)
    except urllib.error.HTTPError as e: response=e
    with response as r:
        body=r.read(64*1024*1024+1)
        if len(body)>64*1024*1024: raise ValueError("Response too large")
        return r.status,body,r.headers
class Handler(BaseHTTPRequestHandler):
    def response(self,status,data,mime="application/json"):
        if mime=="application/json": data=json.dumps(data).encode()
        self.send_response(status);self.send_header("Content-Type",mime);self.send_header("Referrer-Policy","no-referrer");self.send_header("Permissions-Policy","camera=(), microphone=(self)");self.send_header("Cache-Control","no-store");self.send_header("X-Content-Type-Options","nosniff");self.send_header("X-Frame-Options","DENY");self.send_header("Content-Length",str(len(data)));self.end_headers();self.wfile.write(data)
    def authorized(self,post=False):
        return allowed(self.headers,self.server.login,self.server.origin,post)
    def do_GET(self):
        if not self.authorized(): return self.response(403,{"error":"Tailnet identity required"})
        if self.path=="/": return self.response(200,(ROOT/"mobile.html").read_bytes(),"text/html; charset=utf-8")
        static={"/mobile.js":("mobile.js","text/javascript; charset=utf-8"),"/avatar.js":("avatar.js","text/javascript; charset=utf-8"),"/manifest.webmanifest":("mobile.webmanifest","application/manifest+json"),"/icon.svg":("mobile-icon.svg","image/svg+xml")}
        if self.path in static:
            name,mime=static[self.path]
            return self.response(200,(ROOT/name).read_bytes(),mime)
        if self.path=="/history": return self.response(200,history())
        if route(self.path,"GET"): return self.proxy("GET")
        return self.response(404,{"error":"Not found"})
    def proxy(self,method,data=None):
        try:
            status,body,headers=desktop_request(self.path,method,data,self.headers.get("Range"))
            if self.path=="/status" and status==200:
                s=json.loads(body)
                return self.response(200,{k:s.get(k) for k in ("voice","portrait","reference","microphone","clips","render")})
            self.send_response(status)
            for key in ("Content-Type","Content-Range","Accept-Ranges"):
                if headers.get(key): self.send_header(key,headers[key])
            self.send_header("Cache-Control","no-store");self.send_header("X-Content-Type-Options","nosniff");self.send_header("Content-Length",str(len(body)));self.end_headers()
            try: self.wfile.write(body)
            except (BrokenPipeError,ConnectionResetError): pass
        except (OSError,ValueError,KeyError): return self.response(503,{"error":"Desktop Tess is unavailable. Start Tess on your PC."})
    def do_POST(self):
        if not self.authorized(True): return self.response(403,{"error":"Identity or origin denied"})
        if self.path not in ("/chat","/clear","/speak","/transcribe","/render") or self.headers.get_content_type()!="application/json": return self.response(404,{"error":"Not found"})
        if not LOCK.acquire(False): return self.response(409,{"error":"Busy"})
        try:
            n=int(self.headers.get("Content-Length","0"))
            if not 0<n<=(12*1024*1024 if self.path=="/transcribe" else 65536): raise ValueError()
            data=json.loads(self.rfile.read(n))
            if not isinstance(data,dict): raise ValueError()
            if self.path=="/chat": return self.response(200,{"reply":mobile_reply(data.get("text"))})
            if self.path=="/clear":
                with database() as c: c.execute("DELETE FROM messages")
                return self.response(200,{"ok":True})
            if self.path=="/transcribe":
                if not isinstance(data.get("audio"),str): raise ValueError()
                return self.proxy("POST",{"audio":data["audio"]})
            text=data.get("text")
            if not isinstance(text,str) or not 0<len(text.strip())<=(500 if self.path=="/render" else 1000): raise ValueError()
            return self.proxy("POST",{"text":text})
        except (ValueError,KeyError,TypeError): self.response(400,{"error":"Invalid conversation"})
        except OSError: self.response(503,{"error":"Local model unavailable"})
        finally: LOCK.release()
def main():
    login=os.getenv("TESS_MOBILE_LOGIN","").strip()
    origin=os.getenv("TESS_MOBILE_ORIGIN","").strip()
    u=urlsplit(origin)
    if not login or u.scheme!="https" or not u.hostname or not u.hostname.endswith(".ts.net") or u.path or u.query or u.fragment or u.username or u.password: raise SystemExit("Set exact tailnet login and HTTPS .ts.net origin first.")
    server=ThreadingHTTPServer(("127.0.0.1",8766),Handler)
    server.login,server.origin=login,origin
    print("Mobile audiovisual gateway on loopback 8766. Use Tailscale Serve, never Funnel.")
    server.serve_forever()
if __name__=="__main__": main()
