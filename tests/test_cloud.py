import pathlib,tempfile,unittest
from unittest.mock import patch
import app,memory
class CloudTests(unittest.TestCase):
    def test_does_not_send_local_context(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(app,"PRIVATE",pathlib.Path(tmp)):
            memory.add(app.PRIVATE,"private reference")
            with app.db() as c: c.execute("INSERT INTO messages(role,content) VALUES (?,?)",("user","private history"))
            with patch.object(app,"cloud",return_value={"reply":"hi"}) as call:
                self.assertEqual(app.reply("hello","chatgpt","test"),"hi")
                call.assert_called_once_with("reply",model="test",messages=[{"role":"user","content":"hello"}])
    def test_no_silent_fallback(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(app,"PRIVATE",pathlib.Path(tmp)):
            with patch.object(app,"cloud",side_effect=RuntimeError("limit")),patch.object(app.urllib.request,"urlopen") as local:
                with self.assertRaises(RuntimeError): app.reply("hello","chatgpt","test")
                local.assert_not_called()
                self.assertEqual(app.history(),[])
if __name__=="__main__": unittest.main()
