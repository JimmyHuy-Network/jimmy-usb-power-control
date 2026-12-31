import hashlib, json, os, shutil, zipfile
from pathlib import Path

root = Path("module")
props = dict(line.split("=",1) for line in (root/"module.prop").read_text().splitlines())
v = props["version"]
tag = "v"+v
repo = "JimmyHuy-Network/jimmy-usb-power-control"
base = f"https://github.com/{repo}/releases/"
assert props["id"] == "jimmy_usb_power_control"
assert props["updateJson"] == base+"latest/download/update.json"
assert os.getenv("GITHUB_REF_NAME",tag) == tag
assert os.getenv("GITHUB_REPOSITORY",repo) == repo
out = Path("dist")
out.mkdir(exist_ok=True)
archive = out/f"Jimmy-USB-Power-Control-{v}.zip"
names = "action.sh control.sh customize.sh module.prop service.sh uninstall.sh".split()
with zipfile.ZipFile(archive,"w") as z:
    for name in names:
        data = (root/name).read_bytes()
        assert b"\r" not in data
        info = zipfile.ZipInfo(name)
        info.create_system = 3
        info.external_attr = (0o100755 if name.endswith(".sh") else 0o100644)<<16
        z.writestr(info,data)
url = base+"download/"+tag+"/"
meta = dict(version=v,versionCode=int(props["versionCode"]),zipUrl=url+archive.name,changelog=url+"changelog.md")
(out/"update.json").write_text(json.dumps(meta,indent=2)+"\n")
shutil.copyfile("changelog.md",out/"changelog.md")
(out/"SHA256SUMS").write_text("".join(hashlib.sha256(p.read_bytes()).hexdigest()+"  "+p.name+"\n"
    for p in (archive,out/"changelog.md",out/"update.json")))
