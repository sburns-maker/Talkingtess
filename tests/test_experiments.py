import base64,io,json,os,pathlib,tempfile,unittest
from unittest.mock import patch
import vision,mobile,render
class VisionTests(unittest.TestCase):
    def test_snapshot_only_to_loopback(self):
        encoded=base64.b64encode(b"\xff\xd8\xfffixture").decode()
        with patch.object(vision.urllib.request,"urlopen",return_value=io.BytesIO(b'{"message":{"content":"test"}}')) as call:
            self.assertEqual(vision.inspect_image(encoded,"Describe"),"test")
            req=call.call_args.args[0]
            self.assertEqual(req.full_url,"http://127.0.0.1:11434/api/chat")
            self.assertEqual(json.loads(req.data)["messages"][-1]["images"],[encoded])
    def test_invalid_image(self):
        with patch.object(vision.urllib.request,"urlopen") as call:
            for x in ["bad!",base64.b64encode(b"bad").decode(),None]:
                with self.assertRaises(ValueError): vision.inspect_image(x,"Describe")
            call.assert_not_called()
class MobileTests(unittest.TestCase):
    def test_identity_and_origin(self):
        origin="https://device.example.ts.net"; login="owner@example.com"
        h={"Tailscale-User-Login":login,"Origin":origin}
        self.assertTrue(mobile.allowed(h,login,origin,True))
        self.assertFalse(mobile.allowed({},login,origin))
        self.assertFalse(mobile.allowed({**h,"Origin":"https://other.example"},login,origin,True))
        self.assertFalse(mobile.allowed({**h,"Tailscale-User-Login":"other@example.com"},login,origin))
    def test_model_role_validation(self):
        with patch.object(mobile.urllib.request,"urlopen") as call:
            for messages in [[],[{"role":"system","content":"x"}],[{"role":"assistant","content":"x"}]]:
                with self.assertRaises(ValueError): mobile.ask(messages)
            call.assert_not_called()
    def test_local_only_request(self):
        with patch.object(mobile.urllib.request,"urlopen",return_value=io.BytesIO(b'{"message":{"content":"reply"}}')) as call:
            self.assertEqual(mobile.ask([{"role":"user","content":"hello","images":["ignored"]}]),"reply")
            req=call.call_args.args[0]
            self.assertEqual(req.full_url,"http://127.0.0.1:11434/api/chat")
            self.assertEqual(json.loads(req.data)["messages"][-1],{"role":"user","content":"hello"})
class RendererTests(unittest.TestCase):
    def test_disabled_by_default(self):
        with tempfile.TemporaryDirectory() as tmp,patch.dict(os.environ,{"TESS_SADTALKER_ROOT":"","TESS_SADTALKER_PYTHON":""}):
            self.assertFalse(render.configured(pathlib.Path(tmp)))
            with self.assertRaises(RuntimeError): render.generate(pathlib.Path(tmp),b"")
if __name__=="__main__": unittest.main()
