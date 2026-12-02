"""Bounded worker calls; restart after timeout or process failure."""
import json, pathlib, queue, subprocess, threading, atexit
class Worker:
    def __init__(self, python, script):
        self.python, self.script = str(python), str(script)
        self.proc = None
        self.lock = threading.Lock()
        atexit.register(self.close)
    def close(self):
        if self.proc is not None:
            proc = self.proc
            self.proc = None
            try:
                if proc.poll() is None: proc.kill()
                proc.wait()
            finally:
                if proc.stdin: proc.stdin.close()
                if proc.stdout: proc.stdout.close()
    def request(self, data, timeout=300):
        with self.lock:
            if self.proc is None or self.proc.poll() is not None:
                self.close()
                self.proc = subprocess.Popen([self.python,"-X","utf8",self.script],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,text=True,encoding="utf-8")
            proc=self.proc
            result=queue.Queue()
            try:
                proc.stdin.write(json.dumps(data)+"\n")
                proc.stdin.flush()
                threading.Thread(target=lambda:result.put(proc.stdout.readline()),daemon=True).start()
                response=json.loads(result.get(timeout=timeout))
                if not response.get("ok"): raise RuntimeError(response.get("error","Audio failed"))
                return response
            except (OSError, ValueError, queue.Empty, RuntimeError) as e:
                self.close()
                raise RuntimeError("Audio worker unavailable") from e
