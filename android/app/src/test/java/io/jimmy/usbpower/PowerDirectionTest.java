package io.jimmy.usbpower;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class PowerDirectionTest {
    private static final UsbRoles.Power SOURCE = UsbRoles.Power.SOURCE;
    private static final UsbRoles.Power SINK = UsbRoles.Power.SINK;
    private static final UsbRoles.Data DEVICE = UsbRoles.Data.DEVICE;
    private static final UsbRoles.Data HOST = UsbRoles.Data.HOST;
    private static final RootClient.Mode NORMAL = RootClient.Mode.NORMAL;
    private static final RootClient.Mode BLOCK_IN = RootClient.Mode.BLOCK_IN;
    private static final RootClient.Mode BLOCK_OUT = RootClient.Mode.BLOCK_OUT;

    @Test public void appPlansBothDirectionsAndVerifiesRoleBeforeSettingLimits() {
        Fake input = new Fake(port(SINK, DEVICE, true, false));
        Fake output = new Fake(port(SOURCE, HOST, true, false));
        checkIndependent(input, BLOCK_IN, SOURCE, DEVICE);
        checkIndependent(output, BLOCK_OUT, SINK, HOST);
    }

    @Test public void alreadyTargetUsesModuleWithoutSendingSwap() {
        Fake f = new Fake(port(SINK, DEVICE, false, false));
        PowerDirection.Plan plan = PowerDirection.prepare(f, BLOCK_OUT, true);
        assertEquals(PowerDirection.Kind.ALREADY, plan.kind);
        assertEquals(PowerDirection.Outcome.CONFIRMED, PowerDirection.apply(f, plan).outcome);
        assertEquals(0, f.swaps);
        assertEquals(1, f.limits);
    }

    @Test public void unsupportedAndLowBatteryPreventAnyWrite() {
        Fake incapable = new Fake(port(SINK, DEVICE, false, false));
        Fake low = new Fake(port(SINK, DEVICE, true, true));
        low.safe = false;
        checkBlocked(incapable, PowerDirection.Kind.UNSUPPORTED);
        checkBlocked(low, PowerDirection.Kind.BATTERY);

        low.safe = true;
        PowerDirection.Plan plan = PowerDirection.prepare(low, BLOCK_IN, true);
        low.safe = false;
        assertEquals(PowerDirection.Outcome.BATTERY, PowerDirection.apply(low, plan).outcome);
        assertEquals(0, low.swaps + low.limits);
    }

    @Test public void coupledPlanIdentifiesTheDataChangeAndOnlyExecutesAfterConfirmation() {
        Fake f = new Fake(port(SINK, DEVICE, false, true));
        PowerDirection.Plan plan = PowerDirection.prepare(f, BLOCK_IN, true);
        assertEquals(PowerDirection.Kind.COUPLED, plan.kind);
        assertEquals(HOST, plan.data);
        assertEquals(0, f.swaps + f.limits);
        PowerDirection.Result result = PowerDirection.apply(f, plan);
        assertEquals(PowerDirection.Outcome.CONFIRMED, result.outcome);
        assertEquals(SOURCE, result.port.power);
        assertEquals(HOST, result.port.data);
    }

    @Test public void rejectsReconnectAndDriverChangesBeforeTouchingRoles() {
        Fake f = new Fake(port(SINK, DEVICE, true, false));
        PowerDirection.Plan plan = PowerDirection.prepare(f, BLOCK_IN, true);
        f.current = port(SINK, DEVICE, "12:3", true, false);
        assertEquals(PowerDirection.Outcome.CONNECTION_CHANGED, PowerDirection.apply(f, plan).outcome);
        f.current = plan.port;
        f.mode = BLOCK_OUT;
        assertEquals(PowerDirection.Outcome.DRIVER_CHANGED, PowerDirection.apply(f, plan).outcome);
        assertEquals(0, f.swaps + f.limits);
    }

    @Test public void roleFailuresDoNotSetLimitsOrReportSuccess() {
        for (UsbRoles.Outcome failure : new UsbRoles.Outcome[] {
                UsbRoles.Outcome.ROOT, UsbRoles.Outcome.TIMEOUT, UsbRoles.Outcome.FAILED,
                UsbRoles.Outcome.UNSUPPORTED, UsbRoles.Outcome.CONNECTION_CHANGED}) {
            Fake f = new Fake(port(SINK, DEVICE, true, false));
            f.swapResult = failure;
            PowerDirection.Plan plan = PowerDirection.prepare(f, BLOCK_IN, true);
            PowerDirection.Result result = PowerDirection.apply(f, plan);
            assertEquals(PowerDirection.Outcome.ROLE_FAILED, result.outcome);
            assertEquals(failure, result.roleFailure);
            assertEquals(NORMAL, result.driver.state.mode);
            assertEquals(0, f.limits);
        }
    }

    @Test public void reportsModeFailureAndVerifiesRoleAgainAfterSet() {
        Fake failed = new Fake(port(SINK, DEVICE, true, false));
        failed.failLimit = true;
        PowerDirection.Result attempted = PowerDirection.apply(failed,
                PowerDirection.prepare(failed, BLOCK_IN, true));
        assertEquals(PowerDirection.Outcome.LIMIT_FAILED, attempted.outcome);
        assertEquals(SOURCE, attempted.port.power);
        assertEquals(NORMAL, attempted.driver.state.mode);
        assertEquals(1, failed.swaps);

        Fake wrongRole = new Fake(port(SINK, DEVICE, true, false));
        wrongRole.mismatchAfterSwap = true;
        PowerDirection.Plan plan = PowerDirection.prepare(wrongRole, BLOCK_IN, true);
        assertEquals(PowerDirection.Outcome.CONNECTION_CHANGED, PowerDirection.apply(wrongRole, plan).outcome);
        assertEquals(0, wrongRole.limits);

        Fake lostAfterLimit = new Fake(port(SINK, DEVICE, true, false));
        lostAfterLimit.disconnectAfterLimit = true;
        assertEquals(PowerDirection.Outcome.CONNECTION_CHANGED, PowerDirection.apply(lostAfterLimit,
                PowerDirection.prepare(lostAfterLimit, BLOCK_IN, true)).outcome);
        assertEquals(1, lostAfterLimit.swaps);
    }

    private static void checkIndependent(Fake f, RootClient.Mode mode, UsbRoles.Power power, UsbRoles.Data data) {
        PowerDirection.Plan plan = PowerDirection.prepare(f, mode, true);
        assertEquals(PowerDirection.Kind.INDEPENDENT, plan.kind);
        assertEquals(0, f.swaps + f.limits);
        PowerDirection.Result result = PowerDirection.apply(f, plan);
        assertEquals(PowerDirection.Outcome.CONFIRMED, result.outcome);
        assertEquals(power, result.port.power);
        assertEquals(data, result.port.data);
        assertEquals(mode, result.driver.state.mode);
        assertEquals(1, f.swaps);
        assertEquals(1, f.limits);
    }

    private static void checkBlocked(Fake f, PowerDirection.Kind expected) {
        PowerDirection.Plan plan = PowerDirection.prepare(f, BLOCK_IN, true);
        assertEquals(expected, plan.kind);
        assertTrue(!plan.canProceed());
        assertEquals(PowerDirection.Outcome.UNSUPPORTED, PowerDirection.apply(f, plan).outcome);
        assertEquals(0, f.swaps + f.limits);
    }

    private static UsbRoles.Port port(UsbRoles.Power power, UsbRoles.Data data, boolean independent, boolean coupled) {
        return port(power, data, "12:2", independent, coupled);
    }

    private static UsbRoles.Port port(UsbRoles.Power power, UsbRoles.Data data, String partner,
                                     boolean independent, boolean coupled) {
        return new UsbRoles.Port(power, data, partner, independent, false, true, coupled, coupled);
    }

    private static final class Fake implements PowerDirection.Backend {
        UsbRoles.Port current;
        RootClient.Mode mode = NORMAL;
        int swaps;
        int limits;
        boolean safe = true;
        boolean failLimit;
        boolean mismatchAfterSwap;
        boolean disconnectAfterLimit;
        UsbRoles.Outcome swapResult = UsbRoles.Outcome.CONFIRMED;

        Fake(UsbRoles.Port current) { this.current = current; }

        @Override public RootClient.Result status() { return result(RootClient.Problem.NONE, false); }
        @Override public UsbRoles.Port port() { return current; }
        @Override public boolean batterySafe() { return safe; }

        @Override public UsbRoles.Outcome swap(PowerDirection.Plan plan, UsbRoles.Port existing) {
            assertEquals(mode, plan.initial);
            swaps++;
            if (swapResult == UsbRoles.Outcome.CONFIRMED && !mismatchAfterSwap) {
                current = PowerDirectionTest.port(plan.target, plan.data, existing.partner, true, true);
            }
            return swapResult;
        }

        @Override public RootClient.Result limit(PowerDirection.Plan plan, UsbRoles.Port existing) {
            assertEquals(plan.target, existing.power);
            assertEquals(plan.data, existing.data);
            assertEquals(plan.initial, mode);
            limits++;
            if (failLimit) return result(RootClient.Problem.CHANGE_FAILED, false);
            mode = plan.requested;
            if (disconnectAfterLimit) current = UsbRoles.Port.UNKNOWN;
            return result(RootClient.Problem.NONE, true);
        }

        private RootClient.Result result(RootClient.Problem problem, boolean confirmed) {
            return new RootClient.Result(new RootClient.State(mode, "0", "0", "0"), problem, confirmed);
        }
    }
}
