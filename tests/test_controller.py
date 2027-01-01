"""Host-side tests using regular files, not real hardware.
The runtime module has no test path overrides; tests rewrite a temporary copy.
"""
import os
import fcntl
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
                    self.assertIn("USB snapshot: Normal",self.description())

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
        p=self.run_command("set","data-only",ok=False)
        self.assertIn("Partial Android limit",p.stderr)
        self.assertNotIn("Trying missing",p.stdout)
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
        self.assertIn("USB snapshot: Normal",self.description())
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
        self.run_command("set","data-only")
        self.check_mode("data-only",1,1)
        self.partner.rmdir()
        self.run_command("reconcile")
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
            wait_for(lambda: "USB snapshot: Normal" in self.description())
            # Force a stale on-disk snapshot without changing driver flags.
            (self.module/"module.prop").write_text(
                self.description().replace("USB snapshot: Normal","USB snapshot: Block OUT"))
            wait_for(lambda: "USB snapshot: Normal" in self.description())
            self.check_mode("normal",0,0)
        finally:
            service.terminate()
            service.wait(timeout=5)

class LockTest(Fixture):
    def wrapper(self, body):
        lock = self.root / "flock"
        lock.write_text(body)
        lock.chmod(0o755)

    def test_private_descriptors(self):
        # Emulate a shell that keeps descriptors 8/9 private across exec.
        real = shutil.which("flock", path=self.env["PATH"])
        self.assertIsNotNone(real)
        self.wrapper(f"""#!/usr/bin/env python3
import os, sys
os.closerange(3, 256)
os.execv({real!r}, ["flock", *sys.argv[1:]])
""")
        (self.driver/"usb_limit_sink_current").write_text("0\n")
        self.check_mode("normal", 0, 0)
        self.run_command("set", "block-out")
        self.check_mode("block-out", 0, 1)
        self.run_command("set", "normal")
        self.check_mode("normal", 0, 0)
        subprocess.run(["sh", self.module/"action.sh"], env=self.env,
                       check=True, capture_output=True, timeout=10)
        self.check_mode("block-in", 1, 0)

    def test_lock_error_is_fatal_before_cleanup_or_action(self):
        self.run_command("set", "block-out")
        self.partner.rmdir()
        self.wrapper("#!/bin/sh\necho 'flock: flock: Bad file descriptor' >&2\nexit 1\n")
        for args in (("set","normal"), ("cycle",), ("reconcile",), ("restore",), ("monitor",)):
            result = self.run_command(*args, ok=False)
            self.assertEqual(result.stderr.count("Bad file descriptor"), 1)
            self.assertNotIn("busy", result.stderr)
            self.check_mode("block-out", 0, 1)
            self.assertTrue((self.state_dir/"session").exists())
        self.assertFalse(self.log.exists())
        (self.root/"flock").unlink()
        self.run_command("reconcile")
        self.check_mode("normal", 0, 0)

    def test_cli_holds_lock_until_action_can_run(self):
        entered = self.root/"entered"
        resume = self.root/"resume"
        self.script.write_text(self.source.replace("apply_limit() {", f"""apply_limit() {{
    if [ "$cmd" = set ]; then
        touch '{entered}'
        while [ ! -e '{resume}' ]; do sleep 0.05; done
    fi"""))
        cli = subprocess.Popen(["sh", self.script, "set", "block-out"],
                               env=self.env, stdout=subprocess.DEVNULL)
        try:
            for _ in range(100):
                if entered.exists():
                    break
                time.sleep(0.05)
            self.assertTrue(entered.exists())
            with (self.state_dir/"control.lock").open("r+") as lock:
                with self.assertRaises(BlockingIOError):
                    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            with subprocess.Popen(["sh", self.module/"action.sh"], env=self.env,
                                  stdout=subprocess.DEVNULL) as action:
                try:
                    time.sleep(0.2)
                    self.assertIsNone(action.poll())
                    self.check_mode("normal", 0, 0)
                finally:
                    resume.touch()
                self.assertEqual(cli.wait(timeout=5), 0)
                self.assertEqual(action.wait(timeout=10), 0)
            self.check_mode("data-only", 1, 1)
        finally:
            resume.touch()
            cli.wait(timeout=5)

    def test_single_monitor_and_kernel_unlock(self):
        def start():
            return subprocess.Popen(["sh", self.module/"service.sh"], env=self.env,
                                    stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

        for _ in range(2):
            service = start()
            try:
                for _ in range(100):
                    if str(service.pid) in (self.state_dir/"monitor").read_text().split():
                        break
                    time.sleep(0.05)
                self.assertIn(str(service.pid), (self.state_dir/"monitor").read_text().split())
                other = self.run_command("monitor", ok=False)
                self.assertIn("monitor busy", other.stderr)
                self.assertIn(str(service.pid), (self.state_dir/"monitor").read_text().split())
            finally:
                service.kill()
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
        self.assertEqual(self.feed["versionCode"],105)
        self.assertTrue(check(dict(props,versionCode="104"),self.feed))
        self.assertTrue(check(dict(props,versionCode="103"),self.feed))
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
            self.assertIn("USB snapshot: "+label,prop)
            metadata=lambda data:[l for l in data.splitlines() if not l.startswith("description=")]
            self.assertEqual(metadata(prop),metadata((SOURCE.parent/"module.prop").read_text()))
            self.check_mode(mode,i,o)

    def action(self, ok=True):
        p = subprocess.run(["sh", self.module/"action.sh"], capture_output=True,
                           text=True, env=self.env, timeout=15)
        self.assertEqual(p.returncode == 0, ok, p.stdout+p.stderr)
        return p

    def test_action_unsupported_command(self):
        # Android may list only reset commands or return success for a no-op.
        for rc in (0, 127):
            with self.subTest(rc=rc):
                self.native.write_text(f"#!/bin/sh\necho 'dumpsys usb reset'\nexit {rc}\n")
                self.action()
                self.action()
                self.check_mode("block-out", 0, 1)
                self.assertEqual(self.state()["SINK_CURRENT_UA"], "0")
                source = self.driver/"usb_limit_source_enable"
                stamp = source.stat().st_mtime_ns
                p = self.action()
                self.assertIn("Before: Block OUT", p.stdout)
                self.assertIn(f"Android exit {rc}", p.stdout)
                self.assertIn("After: Data Only", p.stdout)
                self.assertEqual(stamp, source.stat().st_mtime_ns)
                self.check_mode("data-only", 1, 1)
                self.assertEqual(self.state()["SAVED_MODE"], "data-only")
                self.action()
                self.check_mode("normal", 0, 0)

    def test_delayed_android_readback(self):
        self.run_command("set", "block-out")
        self.native.write_text(f"""#!/bin/sh
cd '{self.driver}' || exit 1
(sleep 0.25; echo 0 > usb_limit_sink_current; echo 1 > usb_limit_sink_enable) >/dev/null 2>&1 &
""")
        p = self.action()
        self.assertIn("confirmed by driver", p.stdout)
        self.assertNotIn("Trying missing", p.stdout)
        self.check_mode("data-only", 1, 1)

    def test_lost_source_during_wait(self):
        self.run_command("set", "block-out")
        self.native.write_text(f"""#!/bin/sh
echo 0 > '{self.driver}/usb_limit_source_enable'
""")
        p = self.action(ok=False)
        self.assertIn("cleared during Data Only", p.stderr)
        self.assertNotIn("Trying missing", p.stdout)
        self.check_mode("normal", 0, 0)

    def test_fallback_write_failure_keeps_existing_limit(self):
        self.run_command("set", "block-out")
        self.native.write_text("#!/bin/sh\nexit 1\n")
        self.script.write_text(self.source.replace("write_node() {",
            'write_node() {\n    [ "$1:$2" != usb_limit_sink_enable:1 ] || return 1'))
        p = self.action(ok=False)
        self.assertIn("Cannot enable sink", p.stderr)
        self.assertIn("After: Block OUT", p.stdout)
        self.assertEqual(self.state()["SAVED_MODE"], "block-out")
        self.check_mode("block-out", 0, 1)
        self.partner.rmdir()
        self.run_command("reconcile")
        self.check_mode("normal", 0, 0)

    def test_fallback_partial_write_cleanup(self):
        self.native.write_text("#!/bin/sh\nexit 127\n")
        self.script.write_text(self.source.replace("write_node() {",
            'write_node() {\n    [ "$1:$2" != usb_limit_source_enable:1 ] || return 1'))
        p = self.run_command("set", "data-only", ok=False)
        self.assertIn("Cannot enable source", p.stderr)
        self.check_mode("normal", 0, 0)
        self.assertFalse((self.state_dir/"session").exists())

    def test_external_current_during_native_request(self):
        self.run_command("set", "block-out")
        self.native.write_text(f"""#!/bin/sh
cd '{self.driver}' || exit 1
echo 250000 > usb_limit_sink_current
echo 1 > usb_limit_sink_enable
""")
        p = self.action(ok=False)
        self.assertIn("External current limit changed", p.stderr)
        self.assertNotIn("Trying missing", p.stdout)
        self.check_mode("custom", 1, 1)
        self.assertEqual(self.state()["SINK_CURRENT_UA"], "250000")
        self.assertEqual(self.state()["SAVED_MODE"], "normal")

    def test_fallback_power_and_role_guards(self):
        self.native.write_text("#!/bin/sh\nexit 127\n")
        port = self.typec/"port0"
        values = {"power_role":"source", "data_role":"device", "functions":"rndis"}
        for name, value in values.items():
            (port/name).write_text(value)
        self.run_command("set", "block-out")
        self.action()
        self.check_mode("data-only", 1, 1)
        self.battery.write_text("15\n")
        self.run_command("reconcile")
        self.check_mode("normal", 0, 0)
        for name, value in values.items():
            self.assertEqual((port/name).read_text(), value)

    def test_fallback_cancelled_on_detach_or_low_battery(self):
        for command in (f"rmdir '{self.partner}'", f"echo 10 > '{self.battery}'"):
            with self.subTest(command=command):
                self.partner.mkdir(exist_ok=True)
                self.run_command("set", "block-out")
                self.native.write_text(f"#!/bin/sh\n{command}\nexit 1\n")
                p = self.action(ok=False)
                self.assertNotIn("Trying missing", p.stdout)
                self.assertEqual(self.state()["SINK_ENABLE"], "0")
                if not self.partner.exists():
                    self.check_mode("normal", 0, 0)

    def test_card_write_failure_preserves_status_and_metadata(self):
        prop = self.module/"module.prop"
        self.run_command("reconcile")
        cached = prop.read_bytes()
        self.script.write_text(self.source.replace('mv -f "$tmp" "$prop"', "false"))
        p = self.action()
        self.assertIn("Card update failed", p.stderr)
        self.assertIn("After: Block IN", p.stdout)
        self.assertEqual(prop.read_bytes(), cached)
        self.check_mode("block-in", 1, 0)
        self.script.write_text(self.source)
        self.run_command("reconcile")
        self.assertIn("USB snapshot: Block IN", prop.read_text())
        self.assertNotEqual(cached, prop.read_bytes())

    def test_card_snapshot_and_read_only_diagnostic(self):
        self.run_command("reconcile")
        prop = self.module/"module.prop"
        cached = prop.read_text()
        self.action()
        self.action()
        self.assertIn("USB snapshot: Normal", cached)
        self.assertIn("USB snapshot: Block OUT", prop.read_text())
        before = prop.stat().st_mtime_ns
        self.check_mode("block-out", 0, 1)
        self.assertEqual(prop.stat().st_mtime_ns, before)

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
