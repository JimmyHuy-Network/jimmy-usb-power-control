"""Host-side tests using regular files, not real hardware.
The runtime module has no test path overrides; tests rewrite a temporary copy.
"""
import os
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

    def tearDown(self):
        self.temp.cleanup()

    def run_command(self, *args, ok=True):
        p = subprocess.run(["sh", str(self.script), *args], text=True, capture_output=True)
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
        if si: self.assertEqual(s["SINK_CURRENT_UA"], "0")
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

    def test_nonzero_current_vote_is_replaced(self):
        (self.driver/"usb_limit_sink_enable").write_text("1\n")
        self.assertEqual(self.state()["MODE"],"custom")
        self.run_command("set","block-in")
        self.check_mode("block-in",1,0)

    def test_boot_default_does_not_write(self):
        self.run_command("set","block-in")
        self.run_command("remember","off")
        # Simulate kernel's default after a reboot.
        (self.driver/"usb_limit_sink_enable").write_text("0\n")
        self.run_command("boot-restore")
        self.check_mode("normal",0,0)

    def test_boot_restore_opt_in(self):
        self.run_command("set","data-only")
        self.run_command("remember","on")
        self.assertEqual(self.state()["REMEMBER"],"on")
        (self.driver/"usb_limit_sink_enable").write_text("0\n")
        (self.driver/"usb_limit_source_enable").write_text("0\n")
        self.run_command("boot-restore")
        self.check_mode("data-only",1,1)

    def test_boot_low_battery_skip(self):
        self.run_command("set","data-only")
        self.run_command("remember","on")
        (self.driver/"usb_limit_sink_enable").write_text("0\n")
        (self.driver/"usb_limit_source_enable").write_text("0\n")
        self.battery.write_text("15\n")
        p=self.run_command("boot-restore")
        self.assertIn("skipped",p.stdout)
        self.check_mode("normal",0,0)

    def test_uninstall_restore(self):
        self.run_command("set","data-only")
        self.run_command("remember","on")
        (self.module/"remove").touch()
        self.run_command("set","block-in",ok=False)
        self.run_command("restore")
        self.check_mode("normal",0,0)
        self.assertEqual(self.state()["REMEMBER"],"off")

    def test_no_action_for_bad_mode(self):
        self.run_command("set","bad",ok=False)
        self.check_mode("normal",0,0)

    def test_missing_driver_refuses(self):
        (self.driver/"usb_limit_source_enable").unlink()
        self.run_command("set","data-only",ok=False)
        self.assertEqual((self.driver/"usb_limit_sink_enable").read_text().strip(),"0")

    def test_rollback_after_source_write_failure(self):
        self.script.write_text(self.source.replace('write_node() {',
            'write_node() {\n    if [ "$1:$2" = usb_limit_source_enable:1 ]; then return 1; fi'))
        p=self.run_command("set","data-only",ok=False)
        self.assertIn("Mode change failed",p.stderr)
        self.check_mode("normal",0,0)
        self.assertEqual(self.state()["SINK_CURRENT_UA"],"500000")

    def test_matrix(self):
        modes = ["normal","block-in","block-out","data-only"]
        for a in modes:
            for b in modes:
                self.run_command("set",a)
                self.run_command("set",b)
                self.assertEqual(self.state()["MODE"],b)

    def test_restore_storage_failure(self):
        self.run_command("set","data-only")
        self.run_command("remember","on")
        self.script.write_text(self.source.replace("write_pref() {","write_pref() {\n    return 1"))
        self.run_command("restore",ok=False)
        self.check_mode("normal",0,0)

    def test_normal_invalid_state_directory(self):
        self.run_command("set","data-only")
        self.run_command("remember","on")
        path=self.module/"state/mode"
        path.unlink()
        path.mkdir()
        self.run_command("set","normal",ok=False)
        self.check_mode("normal",0,0)
        self.assertEqual(self.state()["REMEMBER"],"off")

    def test_release_independent(self):
        self.run_command("set","data-only")
        self.script.write_text(self.source.replace("write_node() {",
            'write_node() {\n    if [ "$1:$2" = usb_limit_source_enable:0 ]; then return 1; fi'))
        self.run_command("restore",ok=False)
        self.check_mode("block-out",0,1)

    def test_simulated_unplug(self):
        self.run_command("set","data-only")
        self.run_command("remember","on")
        for n in ("sink","source"):
            (self.driver/("usb_limit_"+n+"_enable")).write_text("0\n")
        self.check_mode("normal",0,0)
        self.assertEqual(self.state()["SAVED_MODE"],"data-only")

import json
import zipfile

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
        self.assertGreater(self.feed["versionCode"],101)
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
            subprocess.run(["sh",str(self.module/"action.sh")],check=True,capture_output=True)
            self.check_mode(mode,i,o)

    def test_install(self):
        old=self.root/"old"
        old.mkdir()
        script=(self.module/"customize.sh").read_text().replace("/data/adb/modules/jimmy_usb_power_control/state",str(old)).replace("/sys/",str(self.root)+"/sys/")
        stub="""BOOTMODE=true
ui_print(){ :; }
getprop(){ echo cheetah; }
abort(){ exit 1; }
set_perm(){ :; }
set_perm_recursive(){ :; }
"""
        for mode,opt,expected in [(None,None,None),("data-only","on","on"),("block-in","off","off"),("normal","bad","off"),("bad","on",None)]:
            if mode:
                (old/"mode").write_text(mode)
                (old/"remember").write_text(opt)
                (old/"lock").mkdir(exist_ok=True)
            dest=self.root/str(mode)
            dest.mkdir()
            subprocess.run(["sh","-c",stub+script],env=dict(os.environ,MODPATH=str(dest)),check=True)
            state=dest/"state"
            if expected:
                self.assertEqual((state/"remember").read_text().strip(),expected)
                self.assertEqual((state/"mode").read_text().strip(),mode)
                self.assertFalse((state/"lock").exists())
            else: self.assertFalse(state.exists())
            self.check_mode("normal",0,0)

if __name__ == "__main__":
    unittest.main(verbosity=2)
