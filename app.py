"""Minimal loopback-only local Ollama chat prototype; Python standard library."""
import json, os, urllib.request, urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MODEL = os.environ.get("TESS_MODEL", "qwen2.5:7b")
PAGE = """<!doctype html><html><meta name="viewport" content="width=device-width,initial-scale=1"><title>Talkingtess</title><style>body{background:#151824;color:#f5f4fa;font:17px system-ui;max-width:680px;margin:40px auto;padding:20px}textarea,button{font:inherit;padding:12px;border-radius:10px}textarea{width:90%;background:#252a3b;color:white}button{background:#8c82dc;color:white;border:0}pre{white-space:pre-wrap}</style><h1>Tess</h1><p>Local AI prototype · no paid API</p><pre id="log"></pre><form id="f"><textarea id="msg" required placeholder="Talk to Tess"></textarea><br><button id="send">Send</button></form><script>let messages=[];const f=document.querySelector('#f'),m=document.querySelector('#msg'),l=document.querySelector('#log'),b=document.querySelector('#send');f.onsubmit=async e=>{e.preventDefault();const t=m.value.trim();if(!t)return;b.disabled=true;m.value='';messages.push({role:'user',content:t});l.textContent+='You: '+t+'\\n';try{const r=await fetch('/chat',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({messages:messages.slice(-20)})});const j=await r.json();if(!r.ok)throw Error(j.error);messages.push({role:'assistant',content:j.reply});l.textContent+='Tess: '+j.reply+'\\n\\n';}catch(e){l.textContent+='Error: '+e.message+'\\n';messages.pop();}finally{b.disabled=false}};</script></html>"""
class Handler(BaseHTTPRequestHandler):
    def respond(self, status, content, kind):
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(content)))
        self.end_headers()
        self.wfile.write(content)
    def output(self, status, data):
        self.respond(status, json.dumps(data).encode(), "application/json")
    def do_GET(self):
        if self.path == "/": self.respond(200, PAGE.encode(), "text/html; charset=utf-8")
        else: self.output(404, {"error":"Not found"})
    def do_POST(self):
        if self.path != "/chat": return self.output(404, {"error":"Not found"})
        if self.headers.get("Origin") not in (None,"http://127.0.0.1:8765","http://localhost:8765"):
            return self.output(403, {"error":"Origin not permitted"})
        if self.headers.get_content_type() != "application/json":
            return self.output(415, {"error":"JSON required"})
        try:
            n = int(self.headers.get("Content-Length","0"))
            if not 0 < n <= 65536: raise ValueError()
            msgs = json.loads(self.rfile.read(n))["messages"]
            if not isinstance(msgs,list) or not 0 < len(msgs) <= 20: raise ValueError()
            if any(not isinstance(m,dict) or m.get("role") not in ("user","assistant") or not isinstance(m.get("content"),str) or len(m["content"])>8000 for m in msgs): raise ValueError()
        except (ValueError, KeyError, TypeError):
            return self.output(400, {"error":"Invalid messages"})
        payload = {"model":MODEL,"stream":False,"messages":[{"role":"system","content":"You are Tess, a warm, witty AI assistant. Be conversational, accurate, and transparent about your capabilities."}]+msgs}
        req=urllib.request.Request("http://127.0.0.1:11434/api/chat",data=json.dumps(payload).encode(),headers={"Content-Type":"application/json"})
        try:
            with urllib.request.urlopen(req,timeout=180) as res:
                answer=json.load(res)["message"]["content"]
            self.output(200,{"reply":answer})
        except (OSError,ValueError,KeyError):
            self.output(503,{"error":"Local model unavailable. Check Ollama and installed model."})
if __name__=="__main__":
    print("Talkingtess: http://127.0.0.1:8765")
    ThreadingHTTPServer(("127.0.0.1",8765),Handler).serve_forever()
