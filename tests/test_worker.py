import pathlib
import sys
import tempfile
import unittest
from voice.client import Worker

class WorkerTests(unittest.TestCase):
    def test_utf8_timeout_and_restart(self):
        with tempfile.TemporaryDirectory() as tmp:
            script=pathlib.Path(tmp)/"echo_worker.py"
            script.write_text('import sys,json,time\nfor line in sys.stdin:\n    req=json.loads(line)\n    if req.get("sleep"): time.sleep(3)\n    print(json.dumps({"ok":True,"text":req.get("text")}),flush=True)\n',encoding="utf-8")
            worker=Worker(sys.executable,script)
            try:
                self.assertEqual(worker.request({"text":"Tess — café"})["text"],"Tess — café")
                with self.assertRaises(RuntimeError):
                    worker.request({"sleep":True},timeout=.1)
                self.assertIsNone(worker.proc)
                self.assertEqual(worker.request({"text":"recovered"})["text"],"recovered")
            finally:
                worker.close()
            self.assertIsNone(worker.proc)

if __name__=="__main__":
    unittest.main()
