"""Import only the four expected canonical assets, without overwriting silently."""
import argparse, pathlib, shutil, zipfile, tempfile, wave
ALLOWED=("tess-portrait.webp","tess-scrubs.webp","tess-jacket.webp","tess-reference.wav")
ROOT=pathlib.Path(__file__).resolve().parent
def install(source,dest,replace=False):
    dest.mkdir(exist_ok=True)
    with zipfile.ZipFile(source) as z, tempfile.TemporaryDirectory() as td:
        stage=pathlib.Path(td)
        for name in ALLOWED:
            info=z.getinfo("private/"+name)
            if not 0<info.file_size<=20*1024*1024: raise ValueError("Asset size invalid")
            if (dest/name).exists() and not replace: raise FileExistsError("Existing asset: "+name)
            p=stage/name
            with z.open(info) as f,p.open("wb") as out: shutil.copyfileobj(f,out)
            if name.endswith(".webp"):
                with p.open("rb") as f: header=f.read(12)
                if header[:4]!=b"RIFF" or header[8:12]!=b"WEBP": raise ValueError("Invalid image format")
            else:
                with wave.open(str(p),"rb") as w:
                    if not 1<=w.getnframes()/w.getframerate()<=120: raise ValueError("Invalid voice duration")
        for name in ALLOWED: shutil.copyfile(stage/name,dest/name)
if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("archive",type=pathlib.Path)
    p.add_argument("--replace",action="store_true")
    a=p.parse_args()
    install(a.archive,ROOT/"private",a.replace)
    print("Canonical assets imported.")
