package io.jimmy.usbpower;

final class PowerDirection {
    enum Kind { ALREADY, INDEPENDENT, COUPLED, UNKNOWN, UNSUPPORTED, BATTERY }
    enum Outcome { CONFIRMED, CONNECTION_CHANGED, DRIVER_CHANGED, ROLE_FAILED, LIMIT_FAILED, BATTERY, UNSUPPORTED }

    static final class Plan {
        final RootClient.Mode requested;
        final RootClient.Mode initial;
        final UsbRoles.Port port;
        final UsbRoles.Power target;
        final UsbRoles.Data data;
        final Kind kind;

        Plan(RootClient.Mode requested, RootClient.Mode initial, UsbRoles.Port port,
             UsbRoles.Power target, UsbRoles.Data data, Kind kind) {
            this.requested = requested;
            this.initial = initial;
            this.port = port;
            this.target = target;
            this.data = data;
            this.kind = kind;
        }

        boolean canProceed() {
            return kind == Kind.ALREADY || kind == Kind.INDEPENDENT || kind == Kind.COUPLED;
        }
    }

    static final class Result {
        final Outcome outcome;
        final UsbRoles.Outcome roleFailure;
        final RootClient.Result driver;
        final UsbRoles.Port port;

        Result(Outcome outcome, UsbRoles.Outcome roleFailure, RootClient.Result driver, UsbRoles.Port port) {
            this.outcome = outcome;
            this.roleFailure = roleFailure;
            this.driver = driver;
            this.port = port;
        }
    }

    interface Backend {
        RootClient.Result status();
        UsbRoles.Port port();
        boolean batterySafe();
        UsbRoles.Outcome swap(Plan plan, UsbRoles.Port current);
        RootClient.Result limit(Plan plan, UsbRoles.Port current);
    }

    static final Backend NATIVE = new Backend() {
        @Override public RootClient.Result status() { return RootClient.readStatus(); }
        @Override public UsbRoles.Port port() { return UsbRoles.read(RootClient::executeShell); }
        @Override public boolean batterySafe() { return RootClient.batteryAllowsBlockIn(); }
        @Override public UsbRoles.Outcome swap(Plan plan, UsbRoles.Port current) {
            return UsbRoles.swapDirection(RootClient::executeShell, current, plan.target, plan.data,
                    RootClient.directionSafeguards(plan.initial, plan.requested));
        }
        @Override public RootClient.Result limit(Plan plan, UsbRoles.Port current) {
            return RootClient.setDirectionLimit(plan.requested, plan.initial, current);
        }
    };

    private PowerDirection() {}

    static Plan prepare(Backend backend, RootClient.Mode requested, boolean nativeDevice) {
        if (requested != RootClient.Mode.BLOCK_IN && requested != RootClient.Mode.BLOCK_OUT) {
            throw new IllegalArgumentException("Expected an explicit Block IN or Block OUT request");
        }
        RootClient.Result driver = backend.status();
        UsbRoles.Port port = backend.port();
        UsbRoles.Power target = requested == RootClient.Mode.BLOCK_IN
                ? UsbRoles.Power.SOURCE : UsbRoles.Power.SINK;
        UsbRoles.Data data = port.data;
        Kind kind;
        if (driver.problem != RootClient.Problem.NONE || !driver.state.mode.selectable()
                || !port.capabilitiesKnown || port.partner.isEmpty()) {
            kind = Kind.UNKNOWN;
        } else if (requested == RootClient.Mode.BLOCK_IN && !backend.batterySafe()) {
            kind = Kind.BATTERY;
        } else if (port.power == target) {
            kind = Kind.ALREADY;
        } else if (!nativeDevice) {
            kind = Kind.UNSUPPORTED;
        } else if (port.canSwap) {
            kind = Kind.INDEPENDENT;
        } else {
            UsbRoles.Data coupled = target == UsbRoles.Power.SOURCE ? UsbRoles.Data.HOST : UsbRoles.Data.DEVICE;
            if (port.data != coupled && port.supportsCoupled(target, coupled)) {
                data = coupled;
                kind = Kind.COUPLED;
            } else {
                kind = Kind.UNSUPPORTED;
            }
        }
        return new Plan(requested, driver.state.mode, port, target, data, kind);
    }

    static Result apply(Backend backend, Plan confirmed) {
        RootClient.Result driver = backend.status();
        UsbRoles.Port port = backend.port();
        if (!confirmed.canProceed()) return new Result(Outcome.UNSUPPORTED, null, driver, port);
        if (!matches(confirmed.port, port, confirmed.port.power, confirmed.port.data)) {
            return new Result(Outcome.CONNECTION_CHANGED, null, driver, port);
        }
        if (driver.problem != RootClient.Problem.NONE || driver.state.mode != confirmed.initial) {
            return new Result(Outcome.DRIVER_CHANGED, null, driver, port);
        }
        if (confirmed.requested == RootClient.Mode.BLOCK_IN && !backend.batterySafe()) {
            return new Result(Outcome.BATTERY, null, driver, port);
        }
        if (confirmed.kind != Kind.ALREADY) {
            if (!(confirmed.kind == Kind.COUPLED ? port.supportsCoupled(confirmed.target, confirmed.data) : port.canSwap)) {
                return new Result(Outcome.UNSUPPORTED, null, driver, port);
            }
            UsbRoles.Outcome switched = backend.swap(confirmed, port);
            port = backend.port();
            if (switched == UsbRoles.Outcome.BATTERY) {
                return new Result(Outcome.BATTERY, switched, backend.status(), port);
            }
            if (switched != UsbRoles.Outcome.CONFIRMED) {
                return new Result(Outcome.ROLE_FAILED, switched, backend.status(), port);
            }
        }
        if (!matches(confirmed.port, port, confirmed.target, confirmed.data)) {
            return new Result(Outcome.CONNECTION_CHANGED, null, backend.status(), port);
        }

        // Keep the previous limits until the new role is observed. Never issue a rollback swap.
        driver = backend.limit(confirmed, port);
        UsbRoles.Port after = backend.port();
        if (driver.problem == RootClient.Problem.BATTERY) return new Result(Outcome.BATTERY, null, driver, after);
        if (!driver.confirmed || driver.state.mode != confirmed.requested) {
            return new Result(Outcome.LIMIT_FAILED, null, driver, after);
        }
        if (!matches(confirmed.port, after, confirmed.target, confirmed.data)) {
            return new Result(Outcome.CONNECTION_CHANGED, null, driver, after);
        }
        return new Result(Outcome.CONFIRMED, null, driver, after);
    }

    private static boolean matches(UsbRoles.Port original, UsbRoles.Port current,
                                   UsbRoles.Power power, UsbRoles.Data data) {
        return original.sameConnection(current) && current.capabilitiesKnown
                && current.power == power && current.data == data;
    }
}
