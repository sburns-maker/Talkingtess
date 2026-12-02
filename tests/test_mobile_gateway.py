import io,json,pathlib,tempfile,threading,unittest,urllib.request,urllib.error
from unittest.mock import patch
import mobile,app
class GatewayTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.private=patch.object(app,"PRIVATE",pathlib.Path(self.tmp.name))
        self.private.start()
        self.server=mobile.ThreadingHTTPServer(("127.0.0.1",0),mobile.Handler)
        self.server.login="owner@example.test"
        self.server.origin="https://device.example.ts.net:8443"
        self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start()
        self.base="http://127.0.0.1:"+str(self.server.server_port)
    def tearDown(self):
        self.server.shutdown();self.server.server_close();self.thread.join();self.private.stop();self.tmp.cleanup()
    def call(self,path,data=None,login="owner@example.test",origin=None):
        headers={"Tailscale-User-Login":login}
        if data is not None: headers.update({"Content-Type":"application/json","Origin":origin or self.server.origin})
        req=urllib.request.Request(self.base+path,data=json.dumps(data).encode() if data is not None else None,headers=headers)
        return urllib.request.urlopen(req,timeout=5)
    def denied(self,path,data=None,login="owner@example.test",origin=None,status=403):
        with self.assertRaises(urllib.error.HTTPError) as e: self.call(path,data,login,origin)
        self.assertEqual(e.exception.code,status)
    def test_identity(self):
        self.denied("/history",login="wrong")
        self.denied("/speak",{"text":"hello"},origin="https://wrong.example")
    def test_forbidden_routes(self):
        for path in ("/cloud/status","/history/chatgpt","/memory","/vision","/../private/history.sqlite"):
            self.denied(path,status=404)
            self.denied(path,{},status=404)
    def test_mobile_history_isolated(self):
        with patch.object(mobile,"ask",return_value="Hi"):
            with self.call("/chat",{"text":"Hello"}) as r: self.assertEqual(json.load(r)["reply"],"Hi")
        with self.call("/history") as r: self.assertEqual(len(json.load(r)),2)
        self.assertEqual(app.history(),[])
        with self.call("/clear",{}) as r: self.assertTrue(json.load(r)["ok"])
        self.assertEqual(mobile.history(),[])
    def test_proxy_strips_extra_fields(self):
        with patch.object(mobile,"desktop_request",return_value=(200,b"wav",{"Content-Type":"audio/wav"})) as p:
            with self.call("/speak",{"text":"Hello","provider":"chatgpt","secret":"x"}) as r: self.assertEqual(r.read(),b"wav")
            p.assert_called_once_with("/speak","POST",{"text":"Hello"},None)
    def test_status_redacts_desktop_fields(self):
        body=json.dumps({"voice":True,"chatgpt":True,"model":"private","portrait":True}).encode()
        with patch.object(mobile,"desktop_request",return_value=(200,body,{})):
            with self.call("/status") as r:
                s=json.load(r);self.assertTrue(s["voice"]);self.assertNotIn("chatgpt",s);self.assertNotIn("model",s)
if __name__=="__main__": unittest.main()
