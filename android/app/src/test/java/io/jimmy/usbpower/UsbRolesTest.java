package io.jimmy.usbpower;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class UsbRolesTest {
    private static final String PARTNER = "112:221";
    private static final String CONNECTED = dump("sink", "device", "source", "device", PARTNER, true);

    @Test public void startupOrRefreshOnlyReads() {
        List<String> commands = new ArrayList<>();
        UsbRoles.Port state = UsbRoles.read((command, timeout) -> {
            commands.add(command);
            return ok(CONNECTED);
        });
        assertEquals(UsbRoles.Power.SINK, state.power);
        assertEquals(UsbRoles.Data.DEVICE, state.data);
        assertTrue(state.canSwap);
        assertEquals(1, commands.size());
        assertTrue(commands.get(0).contains("dumpsys -t 4 usb ports"));
        assertFalse(commands.get(0).contains("set-port-roles"));
    }

    @Test public void swapOnlyUsesCurrentDataRoleAndConfirmsReadback() {
        List<String> commands = new ArrayList<>();
        UsbRoles.Outcome result = UsbRoles.swap((command, timeout) -> {
            commands.add(command);
            if (commands.size() == 1) return ok(CONNECTED);
            if (commands.size() == 2) return ok("");
            return ok(dump("source", "device", "sink", "device", PARTNER, true));
        }, UsbRoles.parse(CONNECTED), UsbRoles.Power.SOURCE, true);
        assertEquals(UsbRoles.Outcome.CONFIRMED, result);
        assertEquals(3, commands.size());
        assertTrue(commands.get(1).endsWith("usb set-port-roles port0 source device"));
        assertTrue(commands.get(1).contains("'" + PARTNER + "'"));
        assertFalse(commands.get(0).contains("set-port-roles"));
        assertFalse(commands.get(2).contains("set-port-roles"));
    }

    @Test public void unsupportedOrMissingConnectionNeverSendsSwap() {
        for (String input : new String[]{
                dump("sink", "device", "source", "host", PARTNER, true),
                dump("sink", "device", "source", "device", PARTNER, false),
                dump("sink", "device", "source", "device", "", true),
                dump("sink", "device", "source", "device", "1:2;invalid", true),
                CONNECTED.replace("connected=true", "connected=false"),
                CONNECTED.replace("is_simulation_active=false", "is_simulation_active=true")}) {
            assertEquals(UsbRoles.Outcome.UNSUPPORTED,
                    UsbRoles.swap((c, t) -> { throw new AssertionError(c); },
                            UsbRoles.parse(input), UsbRoles.Power.SOURCE, true));
        }
        assertEquals(UsbRoles.Outcome.UNSUPPORTED,
                UsbRoles.swap((c, t) -> { throw new AssertionError(c); },
                        UsbRoles.parse(CONNECTED), UsbRoles.Power.UNKNOWN, true));
        assertEquals(UsbRoles.Outcome.UNSUPPORTED,
                UsbRoles.swap((c, t) -> { throw new AssertionError(c); },
                        UsbRoles.parse(CONNECTED), UsbRoles.Power.SOURCE, false));
    }

    @Test public void reconnectOrExternalRoleChangeAfterConfirmationAborts() {
        for (String changed : new String[]{
                CONNECTED.replace(PARTNER, "112:222"),
                dump("source", "device", "sink", "device", PARTNER, true),
                dump("sink", "host", "source", "host", PARTNER, true)}) {
            assertEquals(UsbRoles.Outcome.CONNECTION_CHANGED, UsbRoles.swap((command, timeout) -> {
                assertFalse(command.contains("set-port-roles"));
                return ok(changed);
            }, UsbRoles.parse(CONNECTED), UsbRoles.Power.SOURCE, true));
        }
    }

    @Test public void timeoutOrRootDeniedDuringPreflightNeverSendsSwap() {
        for (RootClient.Problem problem : new RootClient.Problem[]{RootClient.Problem.TIMEOUT, RootClient.Problem.ROOT}) {
            assertEquals(problem == RootClient.Problem.ROOT ? UsbRoles.Outcome.ROOT : UsbRoles.Outcome.TIMEOUT,
                    UsbRoles.swap((command, timeout) -> {
                        assertFalse(command.contains("set-port-roles"));
                        return new RootClient.Reply(problem, "");
                    }, UsbRoles.parse(CONNECTED), UsbRoles.Power.SOURCE, true));
        }
    }

    @Test public void readbackDetectsChangedDataRoleAndDoesNotRetry() {
        List<String> commands = new ArrayList<>();
        UsbRoles.Outcome result = UsbRoles.swap((command, timeout) -> {
            commands.add(command);
            if (commands.size() == 1) return ok(CONNECTED);
            if (commands.size() == 2) return ok("");
            return ok(dump("source", "host", "sink", "host", PARTNER, true));
        }, UsbRoles.parse(CONNECTED), UsbRoles.Power.SOURCE, true);
        assertEquals(UsbRoles.Outcome.FAILED, result);
        assertEquals(3, commands.size());
    }

    @Test public void transportFailureDuringSwapDoesNotRetry() {
        List<String> commands = new ArrayList<>();
        UsbRoles.Outcome result = UsbRoles.swap((command, timeout) -> {
            commands.add(command);
            return commands.size() == 1 ? ok(CONNECTED) : new RootClient.Reply(RootClient.Problem.DRIVER, "");
        }, UsbRoles.parse(CONNECTED), UsbRoles.Power.SOURCE, true);
        assertEquals(UsbRoles.Outcome.FAILED, result);
        assertEquals(2, commands.size());
    }

    @Test public void bracketedKernelRolesAreReadOnlyFallbackWithoutUsbServicePort() {
        String fallback = "USB_POWER_PARTNER=112:221\nUSB_POWER_POWER=source [sink]\nUSB_POWER_DATA=host [device]\n";
        UsbRoles.Port state = UsbRoles.parse(fallback);
        assertEquals(UsbRoles.Power.SINK, state.power);
        assertEquals(UsbRoles.Data.DEVICE, state.data);
        assertFalse(state.canSwap);
        assertEquals(UsbRoles.Outcome.UNSUPPORTED, UsbRoles.swap((command, timeout) -> {
            throw new AssertionError(command);
        }, state, UsbRoles.Power.SOURCE, true));
        assertEquals(UsbRoles.Power.UNKNOWN, UsbRoles.parse(fallback.substring(fallback.indexOf('\n') + 1)).power);
    }

    @Test public void dataToggleUsesNativeCommandOnceInBothDirectionsWithoutChangingPower() {
        for (UsbRoles.Data current : new UsbRoles.Data[]{UsbRoles.Data.HOST, UsbRoles.Data.DEVICE}) {
            UsbRoles.Data target = current.opposite();
            String before = dataDump(current, target, true);
            List<String> commands = new ArrayList<>();
            UsbRoles.Outcome outcome = UsbRoles.swapData((command, timeout) -> {
                commands.add(command);
                if (commands.size() == 1) return ok(before);
                if (commands.size() == 2) return ok("");
                return ok(dataDump(target, current, true));
            }, UsbRoles.parse(before), target, true);
            assertEquals(UsbRoles.Outcome.CONFIRMED, outcome);
            assertEquals(3, commands.size());
            assertTrue(commands.get(1).endsWith("set-port-roles port0 sink " + target.value));
            assertFalse(commands.get(0).contains("set-port-roles"));
            assertFalse(commands.get(2).contains("set-port-roles"));
        }
    }

    @Test public void readOnlyFallbackAndCoupledDataSwapsNeverWrite() {
        String before = dataDump(UsbRoles.Data.DEVICE, UsbRoles.Data.HOST, true);
        for (String snapshot : new String[] {
                before.replace("can_change_data_role=true", "can_change_data_role=false"),
                before.replace("          power_role=sink\n          data_role=host",
                        "          power_role=source\n          data_role=host"),
                "USB_POWER_PARTNER=112:221\nUSB_POWER_POWER=source [sink]\nUSB_POWER_DATA=host [device]\n"}) {
            UsbRoles.Port port = UsbRoles.parse(snapshot);
            assertFalse(port.canSwapData);
            assertEquals(UsbRoles.Outcome.UNSUPPORTED, UsbRoles.swapData((command, timeout) -> {
                throw new AssertionError(command);
            }, port, UsbRoles.Data.HOST, true));
        }
    }

    @Test public void disconnectDuringPreflightDoesNotSendNativeSwap() {
        UsbRoles.Port shown = UsbRoles.parse(dataDump(UsbRoles.Data.DEVICE, UsbRoles.Data.HOST, true));
        assertEquals(UsbRoles.Outcome.CONNECTION_CHANGED, UsbRoles.swapData((command, timeout) -> {
            assertFalse(command.contains("set-port-roles"));
            return ok("");
        }, shown, UsbRoles.Data.HOST, true));
    }

    @Test public void readbackRejectsUnexpectedPowerChange() {
        String before = dataDump(UsbRoles.Data.DEVICE, UsbRoles.Data.HOST, true);
        List<String> commands = new ArrayList<>();
        UsbRoles.Outcome result = UsbRoles.swapData((command, timeout) -> {
            commands.add(command);
            if (commands.size() == 1) return ok(before);
            if (commands.size() == 2) return ok("");
            return ok(dataDump(UsbRoles.Data.HOST, UsbRoles.Data.DEVICE, true).replace("power_role=sink", "power_role=source"));
        }, UsbRoles.parse(before), UsbRoles.Data.HOST, true);
        assertEquals(UsbRoles.Outcome.FAILED, result);
        assertEquals(3, commands.size());
    }

    private static String dataDump(UsbRoles.Data current, UsbRoles.Data target, boolean changeable) {
        return dump("sink", current.value, "sink", target.value, PARTNER, false)
                .replace("    can_change_power_role=false\n",
                        "    can_change_power_role=false\n    can_change_data_role=" + changeable + "\n");
    }

    private static RootClient.Reply ok(String text) {
        return new RootClient.Reply(RootClient.Problem.NONE, text);
    }

    private static String dump(String power, String data, String target, String targetData,
                               String partner, boolean canChange) {
        return "{\n"
                + "  is_simulation_active=false\n"
                + "  usb_ports={\n"
                + "    port={\n      id=port0\n    }\n"
                + "    status={\n"
                + "      connected=true\n"
                + "      power_role=" + power + "\n"
                + "      data_role=" + data + "\n"
                + "      role_combinations=[\n"
                + "        {\n          power_role=" + power + "\n          data_role=" + data + "\n        }\n"
                + "        {\n          power_role=" + target + "\n          data_role=" + targetData + "\n        }\n"
                + "      ]\n"
                + "    }\n    can_change_power_role=" + canChange + "\n  }\n}\n"
                + "USB_POWER_PARTNER=" + partner + "\n";
    }
}
