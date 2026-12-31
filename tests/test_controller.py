"""Host-side tests using regular files, not real hardware.
The runtime module has no test path overrides; tests rewrite a temporary copy.
"""
import os
import json
import zipfile
import time
import hashlib
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "module" / "control.sh"

class Fixture(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.module = self.root / "module"
        self.module.mkdir()
        self.driver = self.root / "sys/devices/platform/i2c-13/13-0025"
        port = self.driver / "typec/port0"
        port.mkdir(parents=True)
        self.typec = self.root / "sys/class/typec"
        self.typec.mkdir(parents=True)
        (self.typec / "port0").symlink_to(port)
        self.battery = self.root / "battery"
        self.battery.write_text("49\n")
        for name, value in (("usb_limit_sink_enable", 0), ("usb_limit_sink_current", 500000),
                            ("usb_limit_source_enable", 0), ("usb_limit_accessory_enable", 0)):
            (self.driver/name).write_text(f"{value}\n")
        self.script = self.module / "control.sh"
        self.source = SOURCE.read_text().replace('PORT="/sys/class/typec/port0"', f'PORT="{self.typec}/port0"')
        self.source = self.source.replace('/sys/devices/*', f'{self.root}/sys/devices/*')
        self.source = self.source.replace('/sys/class/power_supply/battery/capacity', str(self.battery))
        self.source = self.source.replace('$(id -u)', '0')
        self.script.write_text(self.source)
        for name in ("module.prop","service.sh","uninstall.sh","action.sh"):
            shutil.copyfile(SOURCE.parent/name, self.module/name)
        self.partner = self.typec/"port0-partner"
        self.partner.mkdir()
        self.state_dir = self.module/"state"
        self.state_dir.mkdir()
        self.boot = Path("/proc/sys/kernel/random/boot_id").read_text().strip()
        (self.state_dir/"monitor").write_text(f"{self.boot} {os.getpid()}\n")
        self.env = dict(os.environ, PATH=str(self.root)+":"+os.environ["PATH"])
        self.native = self.root/"dumpsys"
        self.log = self.root/"native.log"
        self.native.write_text(f"""#!/bin/sh
echo "$*" >> '{self.log}'
[ "$1 $2 $3 $4 $5" = "-t 4 usb limit-power-transfer port0" ] || exit 1
cd '{self.driver}' || exit 1
case "$6" in
    true) echo 0 >usb_limit_sink_current; echo 1 >usb_limit_sink_enable
          [ ! -f partial ] || exit 1
          echo 1 >usb_limit_source_enable;;
    false) echo 0 >usb_limit_sink_enable
           [ ! -f partial ] || exit 1
           echo 0 >usb_limit_source_enable;;
    *) exit 1;;
esac
""")
        self.native.chmod(0o755)

    def tearDown(self):
        self.temp.cleanup()

    def run_command(self, *args, ok=True):
        p = subprocess.run(["sh", str(self.script), *args], text=True, capture_output=True, env=self.env, timeout=15)
        if ok: self.assertEqual(p.returncode, 0, p.stdout+p.stderr)
        else: self.assertNotEqual(p.returncode, 0, p.stdout+p.stderr)
        return p

    def state(self):
        return dict(line.split("=",1) for line in self.run_command("status").stdout.splitlines())

    def check_mode(self, mode, si, so):
        s=self.state()
        self.assertEqual(s["MODE"],mode)
        self.assertEqual(s["SINK_ENABLE"],str(si))
        self.assertEqual(s["SOURCE_ENABLE"],str(so))
        if si and mode!="custom": self.assertEqual(s["SINK_CURRENT_UA"], "0")
        self.assertEqual((self.driver/"usb_limit_accessory_enable").read_text().strip(),"0")

class ControllerTest(Fixture):
    def test_cycle_all_modes(self):
        self.check_mode("normal",0,0)
        for mode,si,so in [("block-in",1,0),("block-out",0,1),("data-only",1,1),("normal",0,0)]:
            self.run_command("cycle")
            self.check_mode(mode,si,so)

    def test_direct_selection(self):
        self.run_command("set","data-only"); self.check_mode("data-only",1,1)
        self.run_command("set","block-in"); self.check_mode("block-in",1,0)
        self.run_command("set","block-out"); self.check_mode("block-out",0,1)
        self.run_command("set","normal"); self.check_mode("normal",0,0)


    def test_external_vote_preserved(self):
        for mode in ("normal", "block-in", "block-out", "data-only"):
            (self.driver/"usb_limit_sink_enable").write_text("1\n")
            self.run_command("set", mode, ok=False)
            self.run_command("restore")
            self.check_mode("custom",1,0)

    def test_stale_boot_never_restores(self):
        (self.state_dir/"session").write_text("another-boot 1:2 3 active\n")
        (self.state_dir/"remember").write_text("on\n")
        (self.state_dir/"mode").write_text("data-only\n")
        self.run_command("reconcile")
        self.check_mode("normal",0,0)
        self.assertFalse((self.state_dir/"session").exists())
        self.run_command("remember","on",ok=False)

    def test_battery(self):
        for level in ("15","0","invalid","101",""):
            self.battery.write_text("49\n")
            self.run_command("set","data-only")
            self.battery.write_text(level+"\n")
            self.run_command("reconcile")
            self.check_mode("normal",0,0)
            self.run_command("set","block-in",ok=False)
            self.run_command("set","data-only",ok=False)
            self.run_command("set","block-out")
            self.check_mode("block-out",0,1)

    def test_uninstall_restore(self):
        self.run_command("set","data-only")
        (self.module/"remove").touch()
        self.run_command("set","block-in",ok=False)
        subprocess.run(["sh",self.module/"uninstall.sh"],env=self.env,check=True,capture_output=True)
        self.check_mode("normal",0,0)
        self.assertEqual(self.state()["SAVED_MODE"],"normal")

    def test_no_action_for_bad_mode(self):
        self.run_command("set","bad",ok=False)
        self.check_mode("normal",0,0)

    def test_missing_driver_refuses(self):
        (self.driver/"usb_limit_source_enable").unlink()
        self.run_command("set","data-only",ok=False)
        self.assertEqual((self.driver/"usb_limit_sink_enable").read_text().strip(),"0")

    def test_matrix(self):
        modes = ["normal","block-in","block-out","data-only"]
        for a in modes:
            for b in modes:
                self.run_command("set",a)
                self.run_command("set",b)
                self.assertEqual(self.state()["MODE"],b)


    def test_detach_and_rapid_replug(self):
        for rapid in (True, False):
            for mode in ("normal","block-in","block-out","data-only"):
                with self.subTest(rapid=rapid,mode=mode):
                    self.run_command("set",mode)
                    self.partner.rename(self.root/f"old-{mode}-{rapid}")
                    if rapid:
                        self.partner.mkdir()
                    self.run_command("reconcile")
                    if not rapid:
                        self.run_command("cycle",ok=False)
                        self.partner.mkdir()
                    self.run_command("reconcile")
                    self.check_mode("normal",0,0)
                    self.assertEqual(self.state()["SAVED_MODE"],"normal")
                    self.assertIn("USB: Normal",self.description())

    def description(self):
        return (self.module/"module.prop").read_text()

    def test_native_limit_and_external_change(self):
        self.run_command("set","block-out")
        self.assertFalse(self.log.exists())
        self.run_command("set","data-only")
        self.assertIn("port0 true",self.log.read_text())
        self.run_command("set","normal")
        self.assertIn("port0 false",self.log.read_text())
        self.run_command("set","block-in")
        (self.driver/"usb_limit_source_enable").write_text("1\n")
        self.run_command("reconcile")
        self.check_mode("data-only",1,1)
        self.assertEqual(self.state()["SAVED_MODE"],"normal")
        self.run_command("cycle",ok=False)
        self.run_command("restore")
        self.check_mode("data-only",1,1)

    def test_partial_native_reset(self):
        self.run_command("set","data-only")
        (self.driver/"usb_limit_sink_enable").write_text("0\n")
        self.run_command("reconcile")
        self.assertEqual(self.state()["SAVED_MODE"],"block-out")
        self.partner.rmdir()
        self.run_command("reconcile")
        self.check_mode("normal",0,0)

    def test_native_enable_failure(self):
        (self.driver/"partial").touch()
        self.run_command("set","data-only",ok=False)
        self.check_mode("normal",0,0)
        self.assertFalse((self.state_dir/"session").exists())

    def test_release_independent_and_retry(self):
        self.run_command("set","data-only")
        (self.driver/"partial").touch()
        self.script.write_text(self.source.replace("write_node() {",
            'write_node() {\n    [ "$1:$2" != usb_limit_source_enable:0 ] || return 1'))
        self.partner.rmdir()
        self.run_command("reconcile",ok=False)
        self.check_mode("block-out",0,1)
        self.assertEqual(self.state()["SAVED_MODE"],"normal")
        self.assertIn("2 pending",(self.state_dir/"session").read_text())
        self.partner.mkdir()
        self.script.write_text(self.source)
        self.run_command("reconcile")
        self.check_mode("normal",0,0)

    def test_read_error_no_fake_normal(self):
        self.run_command("set","data-only")
        node=self.driver/"usb_limit_source_enable"
        node.unlink()
        self.run_command("reconcile",ok=False)
        self.assertEqual((self.driver/"usb_limit_sink_enable").read_text().strip(),"0")
        self.assertIn("Unknown",self.description())
        self.assertIn("MODE=unknown",self.run_command("status",ok=False).stdout)
        node.write_text("1\n")
        self.run_command("reconcile")
        self.check_mode("normal",0,0)

    def test_status_read_only_description_stable(self):
        prop=self.module/"module.prop"
        self.run_command("set","block-in")
        initial=prop.stat()
        self.run_command("reconcile")
        self.assertEqual(initial.st_ino,prop.stat().st_ino)
        (self.driver/"usb_limit_sink_enable").write_text("0\n")
        self.check_mode("normal",0,0)
        self.assertEqual(initial.st_mtime_ns,prop.stat().st_mtime_ns)
        self.assertTrue((self.state_dir/"session").exists())
        self.run_command("reconcile")
        self.assertIn("USB: Normal",self.description())
        self.assertFalse((self.state_dir/"session").exists())

    def test_fail_closed_on_storage_or_service_failure(self):
        monitor=self.state_dir/"monitor"
        monitor.unlink()
        self.run_command("cycle",ok=False)
        monitor.write_text(f"{self.boot} {os.getpid()}\n")
        self.script.write_text(self.source.replace("save() {","save() {\n    return 1"))
        self.run_command("cycle",ok=False)
        self.check_mode("normal",0,0)

    def test_role_swap_and_functions(self):
        self.run_command("set","block-out")
        port=self.typec/"port0"
        for role in ("source","sink"):
            for function in ("rndis","mtp","ptp","midi","uvc","none"):
                ui={port/"power_role":role,port/"functions":function,
                    port/"data_role":"device" if role=="sink" else "host"}
                for node,value in ui.items():
                    node.write_text(value)
                self.run_command("reconcile")
                self.check_mode("block-out",0,1)
                for node,value in ui.items():
                    self.assertEqual(node.read_text(),value)

    def test_external_change_between_save_and_write(self):
        self.script.write_text(self.source.replace("apply_limit() {",
            'apply_limit() {\n    echo 1 > "$P/usb_limit_source_enable"'))
        self.run_command("set","block-out",ok=False)
        self.run_command("restore")
        self.check_mode("block-out",0,1)
        self.assertEqual(self.state()["SAVED_MODE"],"normal")

    def test_detach_during_native_call(self):
        self.native.write_text(self.native.read_text().replace('true)',
            f"true) rmdir '{self.partner}';"))
        self.run_command("set","data-only",ok=False)
        self.partner.mkdir()
        self.check_mode("normal",0,0)
        self.assertFalse((self.state_dir/"session").exists())

    def test_unavailable_native_call_and_no_false_success(self):
        self.native.write_text("#!/bin/sh\nexit 0\n")
        self.run_command("set","data-only",ok=False)
        self.check_mode("normal",0,0)

    def test_lost_driver_during_recovery(self):
        self.run_command("set","block-out")
        self.partner.rmdir()
        port=self.typec/"port0"
        target=port.resolve()
        port.unlink()
        self.run_command("reconcile",ok=False)
        self.assertIn("Unknown",self.description())
        self.assertIn("pending",(self.state_dir/"session").read_text())
        port.symlink_to(target)
        self.run_command("reconcile")
        self.check_mode("normal",0,0)

    def test_interrupted_write_journal(self):
        self.run_command("set","data-only")
        journal=self.state_dir/"session"
        journal.write_text(journal.read_text().replace("active","pending"))
        self.run_command("reconcile")
        self.check_mode("normal",0,0)
        self.assertFalse(journal.exists())

    def test_concurrent_actions(self):
        with ThreadPoolExecutor(max_workers=2) as pool:
            list(pool.map(lambda _: self.run_command("cycle"), range(2)))
        self.check_mode("block-out",0,1)

    def test_service_disconnect(self):
        service=subprocess.Popen(["sh",self.module/"service.sh"],env=self.env,
                                 stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        try:
            def wait_for(condition):
                end=time.monotonic()+7
                while time.monotonic()<end:
                    if condition():
                        return
                    time.sleep(0.05)
                self.fail("monitor did not reach expected state")
            wait_for(lambda: str(service.pid) in (self.state_dir/"monitor").read_text().split())
            self.run_command("set","block-out")
            self.partner.rmdir()
            wait_for(lambda: "USB: Normal" in self.description())
            self.check_mode("normal",0,0)
        finally:
            service.terminate()
            service.wait(timeout=5)

class PackageTest(Fixture):
    def setUp(self):
        super().setUp()
        dist=SOURCE.parents[1]/"dist"
        self.feed=json.loads((dist/"update.json").read_text())
        name=self.feed["zipUrl"].split("/")[-1]
        with zipfile.ZipFile(dist/name) as z:
            self.assertIsNone(z.testzip())
            for n in z.namelist():
                self.assertEqual(z.read(n),(SOURCE.parent/n).read_bytes())
            z.extractall(self.module)
        self.script.write_text(self.source)

    def test_update(self):
        props=dict(l.split("=",1) for l in (self.module/"module.prop").read_text().splitlines())
        def check(local,feed):
            if not local.get("updateJson"): return "manual"
            return feed["versionCode"]>int(local["versionCode"])
        self.assertEqual(check({"versionCode":"101"},self.feed),"manual")
        self.assertEqual(self.feed["versionCode"],103)
        self.assertTrue(check(dict(props,versionCode="102"),self.feed))
        dist=SOURCE.parents[1]/"dist"
        for line in (dist/"SHA256SUMS").read_text().splitlines():
            digest,name=line.split()
            self.assertEqual(hashlib.sha256((dist/name).read_bytes()).hexdigest(),digest)
        self.assertEqual(props["version"],self.feed["version"])
        self.assertEqual(int(props["versionCode"]),self.feed["versionCode"])
        self.assertFalse(check(props,self.feed))
        self.assertFalse(check(props,dict(versionCode=101)))
        self.assertTrue(check(props,dict(versionCode=int(props["versionCode"])+1)))
        base=props["updateJson"].split("latest/")[0]+"download/v"+props["version"]+"/"
        self.assertEqual(self.feed["zipUrl"],base+"Jimmy-USB-Power-Control-"+props["version"]+".zip")
        self.assertEqual(self.feed["changelog"],base+"changelog.md")

    def test_action(self):
        for mode,i,o in [("block-in",1,0),("block-out",0,1),("data-only",1,1),("normal",0,0)]:
            result=subprocess.run(["sh",self.module/"action.sh"],check=True,capture_output=True,
                                  text=True,env=self.env)
            label={"normal":"Normal","block-in":"Block IN","block-out":"Block OUT","data-only":"Data Only"}[mode]
            self.assertIn("USB="+label,result.stdout)
            prop=(self.module/"module.prop").read_text()
            self.assertIn("USB: "+label,prop)
            metadata=lambda data:[l for l in data.splitlines() if not l.startswith("description=")]
            self.assertEqual(metadata(prop),metadata((SOURCE.parent/"module.prop").read_text()))
            self.check_mode(mode,i,o)

    def test_install(self):
        old=self.root/"old"
        script=(self.module/"customize.sh").read_text().replace("/data/adb/modules/jimmy_usb_power_control/state",str(old)).replace("/sys/",str(self.root)+"/sys/")
        stub="""BOOTMODE=true
ui_print(){ :; }
getprop(){ echo cheetah; }
abort(){ exit 1; }
set_perm(){ :; }
set_perm_recursive(){ :; }
"""
        for name in ("fresh","upgrade"):
            if name == "upgrade":
                old.mkdir()
                (old/"mode").write_text("data-only")
                (old/"remember").write_text("on")
            dest=self.root/name
            dest.mkdir()
            subprocess.run(["sh","-c",stub+script],env=dict(self.env,MODPATH=str(dest)),check=True)
            self.assertFalse((dest/"state").exists())
            self.check_mode("normal",0,0)
        self.assertEqual((old/"remember").read_text(),"on")

if __name__ == "__main__":
    unittest.main(verbosity=2)
