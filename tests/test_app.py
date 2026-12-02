import io, json, pathlib, tempfile, threading, unittest, urllib.request, urllib.error
from unittest.mock import patch
import app
import avatar
class LocalRuntimeTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.private=pathlib.Path(self.temp.name)
        self.patch=patch.object(app,"PRIVATE",self.private)
        self.patch.start()
        self.server=app.ThreadingHTTPServer(("127.0.0.1",0),app.Handler)
        self.thread=threading.Thread(target=self.server.serve_forever,daemon=True)
        self.thread.start()
        self.base="http://127.0.0.1:"+str(self.server.server_port)
    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()
        self.patch.stop()
        self.temp.cleanup()
    def request(self,path,data=None,host="127.0.0.1:8765",origin=None):
        headers={"Host":host}
        if origin: headers["Origin"]=origin
        if data is not None: headers["Content-Type"]="application/json"
        req=urllib.request.Request(self.base+path,data=None if data is None else json.dumps(data).encode(),headers=headers)
        with urllib.request.urlopen(req,timeout=5) as r:
            return json.load(r)
    def test_status(self):
        self.assertFalse(self.request("/status")["portrait"])
    def test_wrong_host(self):
        with self.assertRaises(urllib.error.HTTPError) as e: self.request("/status",host="other.example")
        self.assertEqual(e.exception.code,403)
    def test_wrong_origin(self):
        with self.assertRaises(urllib.error.HTTPError) as e: self.request("/clear",{},origin="https://other.example")
        self.assertEqual(e.exception.code,403)
    def test_history_and_clear(self):
        fake=io.BytesIO(b'{"message":{"content":"Hello there"}}')
        with patch.object(app.urllib.request,"urlopen",return_value=fake):
            self.assertEqual(app.reply("Hello"),"Hello there")
        self.assertEqual(self.request("/history"),[{"role":"user","content":"Hello"},{"role":"assistant","content":"Hello there"}])
        self.assertTrue(self.request("/clear",{})["ok"])
        self.assertEqual(self.request("/history"),[])
    def test_invalid_request(self):
        with self.assertRaises(urllib.error.HTTPError) as e: self.request("/chat",{"text":123})
        self.assertEqual(e.exception.code,400)
    def test_clip_allowlist(self):
        (self.private/"tess-idle.mp4").write_bytes(b"fixture")
        self.assertEqual(avatar.clip(self.private,"idle").name,"tess-idle.mp4")
        self.assertIsNone(avatar.clip(self.private,"../secret"))
        self.assertIsNone(avatar.clip(self.private,"speaking"))
        self.assertIn("idle",self.request("/status")["clips"])
    def test_numbered_clip_range(self):
        (self.private/"tess-idle-1.mp4").write_bytes(b"0123456789")
        self.assertIn(1,self.request("/status")["clips"]["idle"])
        req=urllib.request.Request(self.base+"/avatar/idle/1",headers={"Host":"127.0.0.1:8765","Range":"bytes=2-4"})
        with urllib.request.urlopen(req,timeout=5) as r:
            self.assertEqual(r.status,206)
            self.assertEqual(r.read(),b"234")
        req=urllib.request.Request(self.base+"/avatar/idle/1",headers={"Host":"127.0.0.1:8765","Range":"bytes=20-"})
        with self.assertRaises(urllib.error.HTTPError) as e: urllib.request.urlopen(req,timeout=5)
        self.assertEqual(e.exception.code,416)
if __name__=="__main__": unittest.main()
