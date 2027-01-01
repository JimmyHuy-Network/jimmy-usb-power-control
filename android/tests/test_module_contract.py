"""Check the app's CLI contract against the repository's simulated USB driver."""
import importlib.util
from pathlib import Path
import unittest

REPO = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("module_fixture", REPO / "tests" / "test_controller.py")
module_fixture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module_fixture)


class AppContractTest(module_fixture.Fixture):
    def test_status_set_and_readback(self):
        expected = (
            ("normal", "0", "0"),
            ("block-in", "1", "0"),
            ("block-out", "0", "1"),
            ("data-only", "1", "1"),
            ("normal", "0", "0"),
        )

        for mode, sink, source in expected:
            with self.subTest(mode=mode):
                self.run_command("set", mode)
                state = self.state()
                self.assertEqual(state["MODE"], mode)
                self.assertEqual(state["SINK_ENABLE"], sink)
                self.assertEqual(state["SOURCE_ENABLE"], source)
                self.assertRegex(state["SINK_CURRENT_UA"], r"^[0-9]{1,20}$")

    def test_status_does_not_apply_saved_mode(self):
        self.assertEqual(self.state()["MODE"], "normal")
        self.assertFalse(self.log.exists())
        self.assertFalse((self.state_dir / "session").exists())

    def test_driver_failure_does_not_report_saved_mode_as_actual(self):
        self.run_command("set", "block-in")
        (self.driver / "usb_limit_source_enable").unlink()
        status = self.run_command("status", ok=False)
        self.assertIn("MODE=unknown", status.stdout)
        self.assertIn("SAVED_MODE=block-in", status.stdout)


if __name__ == "__main__":
    unittest.main()
