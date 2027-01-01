package io.jimmy.usbpower;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class RootClientTest {
    @Test public void statusUsesDriverModeAndIgnoresSavedMode() {
        List<String> commands = new ArrayList<>();
        RootClient.Result result = RootClient.transact(command -> {
            commands.add(command);
            return ok(report("block-out", "0", "500000", "1") + "SAVED_MODE=data-only\n");
        }, null);
        assertEquals(Arrays.asList("status"), commands);
        assertEquals(RootClient.Mode.BLOCK_OUT, result.state.mode);
        assertEquals("500000", result.state.sinkCurrent);
        assertFalse(result.confirmed);
    }

    @Test public void allFourModesGoThroughAllowlistedSetAndIndependentStatus() {
        for (RootClient.Mode mode : RootClient.Mode.values()) {
            if (!mode.selectable()) continue;
            List<String> commands = new ArrayList<>();
            RootClient.Result result = RootClient.transact(command -> {
                commands.add(command);
                if (command.startsWith("set ")) return ok("MODE=unknown\n");
                String sink = mode == RootClient.Mode.BLOCK_IN || mode == RootClient.Mode.DATA_ONLY ? "1" : "0";
                String source = mode == RootClient.Mode.BLOCK_OUT || mode == RootClient.Mode.DATA_ONLY ? "1" : "0";
                return ok(report(mode.value, sink, "0", source));
            }, mode);
            assertEquals(Arrays.asList("set " + mode.value, "status"), commands);
            assertEquals(mode, result.state.mode);
            assertTrue(result.confirmed);
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void customModeCannotBeSentToRoot() {
        RootClient.transact(command -> { throw new AssertionError(command); }, RootClient.Mode.CUSTOM);
    }

    @Test public void malformedStatusAndUnknownModeStayUnknown() {
        for (String output : Arrays.asList(
                "MODE=normal\nSAVED_MODE=normal",
                report("unknown", "0", "0", "0"),
                report("remember", "0", "0", "0"),
                report("normal", "0", "?", "1"),
                report("normal", "0", "0", "0") + "MODE=normal\n")) {
            RootClient.Result result = RootClient.transact(command -> ok(output), null);
            assertEquals(RootClient.Mode.UNKNOWN, result.state.mode);
            assertEquals(RootClient.Problem.DRIVER, result.problem);
        }
        assertEquals(RootClient.Mode.CUSTOM, RootClient.parseStatus(report("custom", "1", "500000", "1")).mode);
    }

    @Test public void failedSetStillReadsAndShowsActualState() {
        RootClient.Result result = RootClient.transact(command -> command.equals("status")
                ? ok(report("normal", "0", "0", "0"))
                : new RootClient.Reply(RootClient.Problem.DRIVER, ""), RootClient.Mode.DATA_ONLY);
        assertEquals(RootClient.Mode.NORMAL, result.state.mode);
        assertEquals(RootClient.Problem.CHANGE_FAILED, result.problem);
        assertFalse(result.confirmed);
    }

    @Test public void failedReadbackNeverUsesSetOutput() {
        RootClient.Result result = RootClient.transact(command -> command.equals("status")
                ? new RootClient.Reply(RootClient.Problem.DRIVER, "")
                : ok(report("data-only", "1", "0", "1")), RootClient.Mode.DATA_ONLY);
        assertEquals(RootClient.Mode.UNKNOWN, result.state.mode);
        assertFalse(result.confirmed);
    }

    @Test public void mismatchedReadbackAndTimedOutSetAreUnconfirmed() {
        for (RootClient.Problem change : Arrays.asList(RootClient.Problem.NONE, RootClient.Problem.TIMEOUT)) {
            RootClient.Result result = RootClient.transact(command -> command.equals("status")
                    ? ok(report("block-in", "1", "0", "0"))
                    : new RootClient.Reply(change, ""), RootClient.Mode.DATA_ONLY);
            assertEquals(RootClient.Mode.BLOCK_IN, result.state.mode);
            assertEquals(change == RootClient.Problem.TIMEOUT ? change : RootClient.Problem.READBACK_MISMATCH,
                    result.problem);
            assertFalse(result.confirmed);
        }
    }

    @Test public void rootModuleAndDriverErrorsKeepOutputPrivate() {
        String driver = "USB_POWER_ROOT_OK\n" + report("normal", "0", "0", "0");
        assertEquals(RootClient.Problem.ROOT, RootClient.classify(1, "user or root manager output").problem);
        assertEquals(RootClient.Problem.MODULE, RootClient.classify(91, driver).problem);
        assertEquals(RootClient.Problem.DRIVER, RootClient.classify(1, driver).problem);
        assertEquals("", RootClient.classify(1, driver).output);
        assertEquals(RootClient.Problem.NONE, RootClient.classify(0, driver).problem);
    }

    @Test public void lockFailureExplainsModuleProblemAndStillShowsDriverReadback() {
        RootClient.Reply blocked = RootClient.classify(1,
                "USB_POWER_ROOT_OK\nflock: flock: Bad file descriptor\nUSB controller busy\n");
        RootClient.Result result = RootClient.transact(command -> command.equals("status")
                ? ok(report("normal", "0", "0", "0")) : blocked, RootClient.Mode.BLOCK_OUT);
        assertEquals(RootClient.Problem.MODULE_BUSY, result.problem);
        assertEquals(RootClient.Mode.NORMAL, result.state.mode);
        assertEquals("", blocked.output);
        assertFalse(result.confirmed);
    }

    @Test public void explicitAccessUsesOneReadOnlyRequestAndVerifiesUidAndDriver() {
        List<String> commands = new ArrayList<>();
        RootClient.Access access = RootClient.requestAccess(command -> {
            commands.add(command);
            return RootClient.classify(0, "USB_POWER_ROOT_OK\n" + report("normal", "0", "0", "0"));
        });
        assertEquals(1, commands.size());
        assertTrue(commands.get(0).contains("control.sh status"));
        assertFalse(commands.get(0).contains("set-port-roles"));
        assertTrue(access.granted);
        assertEquals(RootClient.Mode.NORMAL, access.driver.state.mode);
    }

    @Test public void deniedMissingTimeoutAndRevokedRootNeverEnableDriver() {
        RootClient.Reply[] failures = {
                RootClient.classify(1, "Permission denied"),
                RootClient.classify(90, ""),
                new RootClient.Reply(RootClient.Problem.NO_SU, ""),
                new RootClient.Reply(RootClient.Problem.TIMEOUT, "")
        };
        for (RootClient.Reply failure : failures) {
            RootClient.Access access = RootClient.requestAccess(command -> failure);
            assertFalse(access.granted);
            assertEquals(RootClient.Mode.UNKNOWN, access.driver.state.mode);
            assertEquals(failure.problem, access.driver.problem);
        }
        assertEquals(RootClient.Problem.ROOT, RootClient.transact(command ->
                RootClient.classify(1, "Permission revoked"), RootClient.Mode.NORMAL).problem);
    }

    @Test public void retryCanGrantRootWhileMissingModuleKeepsModesDisabled() {
        RootClient.Access first = RootClient.requestAccess(command -> RootClient.classify(1, "Denied"));
        RootClient.Access retry = RootClient.requestAccess(command ->
                RootClient.classify(91, "USB_POWER_ROOT_OK\n"));
        assertFalse(first.granted);
        assertTrue(retry.granted);
        assertEquals(RootClient.Problem.MODULE, retry.driver.problem);
        assertEquals(RootClient.Mode.UNKNOWN, retry.driver.state.mode);
    }

    private static RootClient.Reply ok(String output) {
        return new RootClient.Reply(RootClient.Problem.NONE, output);
    }

    private static String report(String mode, String sink, String current, String source) {
        return "MODE=" + mode + "\nSINK_ENABLE=" + sink + "\nSINK_CURRENT_UA=" + current
                + "\nSOURCE_ENABLE=" + source + "\n";
    }
}
