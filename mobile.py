"""Experimental separate local-only mobile text gateway behind Tailscale Serve."""
import os,json,threading,urllib.request,pathlib,hmac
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
class Handler(BaseHTTPRequestHandler):
    def response(self,status,data,mime="application/json"):
        if mime=="application/json": data=json.dumps(data).encode()
        self.send_response(status);self.send_header("Content-Type",mime);self.send_header("Cache-Control","no-store");self.send_header("X-Content-Type-Options","nosniff");self.send_header("X-Frame-Options","DENY");self.send_header("Content-Length",str(len(data)));self.end_headers();self.wfile.write(data)
    def authorized(self,post=False):
        return allowed(self.headers,self.server.login,self.server.origin,post)
    def do_GET(self):
        if not self.authorized(): return self.response(403,{"error":"Tailnet identity required"})
        if self.path=="/": return self.response(200,(ROOT/"mobile.html").read_bytes(),"text/html; charset=utf-8")
        return self.response(404,{"error":"Not found"})
    def do_POST(self):
        if not self.authorized(True): return self.response(403,{"error":"Identity or origin denied"})
        if self.path!="/chat" or self.headers.get_content_type()!="application/json": return self.response(404,{"error":"Not found"})
        if not LOCK.acquire(False): return self.response(409,{"error":"Busy"})
        try:
            n=int(self.headers.get("Content-Length","0"))
            if not 0<n<=65536: raise ValueError()
            data=json.loads(self.rfile.read(n))
            self.response(200,{"reply":ask(data["messages"])})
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
    print("Mobile gateway on loopback 8766. Use Tailscale Serve, never Funnel.")
    server.serve_forever()
if __name__=="__main__": main()
