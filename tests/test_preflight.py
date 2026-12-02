import pathlib
import tempfile
import unittest
import wave
import preflight

def make_wav(path):
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(8000)
        w.writeframes(b"\0\0" * 8000)

class FakeWorker:
    def request(self, data, timeout):
        if data["op"] == "speak":
            make_wav(data["output"])
            return {}
        return {"text": "hello"}

class PreflightTests(unittest.TestCase):
    def test_assets_and_mock_speech(self):
        with tempfile.TemporaryDirectory() as t:
            p = pathlib.Path(t)
            (p / "tess-portrait.webp").write_bytes(b"RIFF0000WEBP")
            make_wav(p / "tess-reference.wav")
            self.assertEqual(preflight.assets(p)["reference_seconds"], 1)
            result = preflight.check_speech(p, FakeWorker())
            self.assertEqual(result["warm_audio_seconds"], 1)
    def test_bad_portrait(self):
        with tempfile.TemporaryDirectory() as t:
            p = pathlib.Path(t)
            (p / "tess-portrait.webp").write_bytes(b"invalid")
            with self.assertRaises(ValueError):
                preflight.assets(p)
    def test_empty_wav(self):
        with tempfile.TemporaryDirectory() as t:
            p = pathlib.Path(t) / "empty.wav"
            with wave.open(str(p), "wb") as w:
                w.setnchannels(1)
                w.setsampwidth(2)
                w.setframerate(8000)
            with self.assertRaises(ValueError):
                preflight.check_wav(p)

if __name__ == "__main__":
    unittest.main()
