"""Explicit snapshot-only local vision. No storage, cloud requests or background camera."""
import base64,json,urllib.request,os
MODEL=os.getenv("TESS_VISION_MODEL","gemma3:4b")
def inspect_image(encoded,prompt):
    if not isinstance(encoded,str) or len(encoded)>3*1024*1024: raise ValueError("Invalid image")
    raw=base64.b64decode(encoded,validate=True)
    if not 0<len(raw)<=2*1024*1024 or not raw.startswith(b"\xff\xd8\xff"): raise ValueError("JPEG snapshot required")
    if not isinstance(prompt,str) or not 0<len(prompt.strip())<=1000: raise ValueError("Invalid question")
    body={"model":MODEL,"stream":False,"messages":[{"role":"system","content":"You are Tess. Describe only what is visibly supported; admit uncertainty. Do not identify real people."},{"role":"user","content":prompt,"images":[encoded]}],"options":{"num_predict":256}}
    req=urllib.request.Request("http://127.0.0.1:11434/api/chat",data=json.dumps(body).encode(),headers={"Content-Type":"application/json"})
    with urllib.request.urlopen(req,timeout=180) as response: answer=json.load(response)["message"]["content"]
    if not isinstance(answer,str) or not answer.strip(): raise ValueError("Empty vision response")
    return answer
