package io.jimmy.usbpower;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class UsbRoles {
    private static final String PARTNER = "stat -L -c '%d:%i' /sys/class/typec/port0-partner";
    private static final String TYPE_C = "/sys/class/typec/port0/";
    private static final String PARTNER_PD = "/sys/class/typec/port0-partner/supports_usb_power_delivery";
    static final String PORT_MANAGER_FILTER = "usb_port_manager() { "
            + "prefix=; found=; section=; "
            + "while IFS= read -r line; do "
            + "if [ -z \"$found\" ]; then "
            + "case \"$line\" in *'port_manager={') "
            + "prefix=${line%'port_manager={'}; "
            + "case \"$prefix\" in *[![:blank:]]*) continue;; esac; found=1;; esac; "
            + "else "
            + "section=\"$section\n$line\"; "
            + "[ \"${#section}\" -le 2800 ] || return 1; "
            + "if [ \"$line\" = \"$prefix}\" ]; then printf '%s\\n' \"$section\"; return 0; fi; "
            + "fi; done; return 1; }; ";
    static final String PROBE = "before=$(" + PARTNER + " 2>/dev/null); "
            + PORT_MANAGER_FILTER
            + "ports=$(dumpsys -t 2 usb ports 2>/dev/null); "
            + "case \"$ports\" in *'usb_ports='*) ;; *) ports=$(dumpsys -t 3 usb 2>/dev/null | usb_port_manager);; esac; "
            + "if [ \"${#ports}\" -le 2800 ]; then printf '%s\\n' \"$ports\"; fi; "
            + "power=$(cat " + TYPE_C + "power_role 2>/dev/null); "
            + "data=$(cat " + TYPE_C + "data_role 2>/dev/null); "
            + "pd=$(cat " + PARTNER_PD + " 2>/dev/null); "
            + "after=$(" + PARTNER + " 2>/dev/null); "
            + "if [ -n \"$before\" ] && [ \"$before\" = \"$after\" ]; then "
            + "printf '%s\\n' \"USB_POWER_PARTNER=$after\" \"USB_POWER_POWER=$power\" "
            + "\"USB_POWER_DATA=$data\" \"USB_POWER_PD=$pd\"; fi";
    private static final Pattern ACTIVE_ROLE = Pattern.compile("\\[([a-z-]+)\\]");
    private static final Pattern ROLE_PAIR = Pattern.compile(
            "(?m)^[ \\t]*(?:role_combinations=)?\\{[ \\t]*\\r?\\n"
            + "[ \\t]*power_role=(source|sink|no-power)\\r?\\n"
            + "[ \\t]*data_role=(host|device|no-data)\\r?\\n[ \\t]*\\}");

    enum Power {
        SOURCE("source", "Source"), SINK("sink", "Sink"), UNKNOWN("", "Unknown");

        final String value;
        final String label;

        Power(String value, String label) {
            this.value = value;
            this.label = label;
        }

        Power opposite() {
            if (this == SOURCE) return SINK;
            if (this == SINK) return SOURCE;
            return UNKNOWN;
        }
    }

    enum Data {
        HOST("host", "Host"), DEVICE("device", "Device"), UNKNOWN("", "Unknown");

        final String value;
        final String label;

        Data(String value, String label) {
            this.value = value;
            this.label = label;
        }

        Data opposite() {
            if (this == HOST) return DEVICE;
            if (this == DEVICE) return HOST;
            return UNKNOWN;
        }
    }

    enum Outcome { CONFIRMED, UNSUPPORTED, CONNECTION_CHANGED, FAILED, TIMEOUT, ROOT, BATTERY }

    static final class Port {
        static final Port UNKNOWN = new Port(Power.UNKNOWN, Data.UNKNOWN, "", false, false, false, false, false);

        final Power power;
        final Data data;
        final String partner;
        final boolean canSwap;
        final boolean canSwapData;
        final boolean capabilitiesKnown;
        final boolean canBecomeSourceHost;
        final boolean canBecomeSinkDevice;

        Port(Power power, Data data, String partner, boolean canSwap, boolean canSwapData, boolean capabilitiesKnown,
             boolean canBecomeSourceHost, boolean canBecomeSinkDevice) {
            this.power = power;
            this.data = data;
            this.partner = partner;
            this.canSwap = canSwap;
            this.canSwapData = canSwapData;
            this.capabilitiesKnown = capabilitiesKnown;
            this.canBecomeSourceHost = canBecomeSourceHost;
            this.canBecomeSinkDevice = canBecomeSinkDevice;
        }

        boolean supportsCoupled(Power target, Data targetData) {
            return target == Power.SOURCE && targetData == Data.HOST && canBecomeSourceHost
                    || target == Power.SINK && targetData == Data.DEVICE && canBecomeSinkDevice;
        }

        boolean sameConnection(Port other) {
            return !partner.isEmpty() && partner.equals(other.partner);
        }
    }

    interface Runner {
        RootClient.Reply run(String command, int timeoutSeconds);
    }

    private UsbRoles() {}

    static Port read(Runner runner) {
        RootClient.Reply reply = runner.run(PROBE, 7);
        return reply.problem == RootClient.Problem.NONE ? parse(reply.output) : Port.UNKNOWN;
    }

    static Outcome swap(Runner runner, Port confirmed, Power target, boolean supportedDevice) {
        if (!supportedDevice || !confirmed.canSwap || target == Power.UNKNOWN
                || target != confirmed.power.opposite()) {
            return Outcome.UNSUPPORTED;
        }
        return swapPair(runner, confirmed, target, confirmed.data, "", false);
    }

    static Outcome swapData(Runner runner, Port confirmed, Data target, boolean supportedDevice) {
        if (!supportedDevice || !confirmed.canSwapData || target == Data.UNKNOWN
                || target != confirmed.data.opposite()) {
            return Outcome.UNSUPPORTED;
        }
        return swapPair(runner, confirmed, confirmed.power, target, "", false);
    }

    static Outcome swapDirection(Runner runner, Port confirmed, Power power, Data data, String safeguards) {
        if (!confirmed.capabilitiesKnown || power == confirmed.power || power == Power.UNKNOWN
                || data == Data.UNKNOWN) return Outcome.UNSUPPORTED;
        return swapPair(runner, confirmed, power, data, safeguards, true);
    }

    private static Outcome swapPair(Runner runner, Port confirmed, Power power, Data data,
                                    String safeguards, boolean direction) {
        RootClient.Reply preflight = runner.run(PROBE, 7);
        if (preflight.problem == RootClient.Problem.TIMEOUT) return Outcome.TIMEOUT;
        if (preflight.problem == RootClient.Problem.ROOT) return Outcome.ROOT;
        if (preflight.problem != RootClient.Problem.NONE) return Outcome.FAILED;

        Port current = parse(preflight.output);
        if (!current.sameConnection(confirmed) || current.power != confirmed.power
                || current.data != confirmed.data) {
            return Outcome.CONNECTION_CHANGED;
        }
        boolean coupled = power != confirmed.power && data != confirmed.data;
        boolean supported = coupled ? direction && current.supportsCoupled(power, data)
                : data == confirmed.data ? current.canSwap : current.canSwapData;
        if (!supported) return Outcome.UNSUPPORTED;

        String requirePd = coupled ? "[ \"$(cat " + PARTNER_PD + " 2>/dev/null)\" = yes ] || exit 92; " : "";
        RootClient.Reply change = runner.run(safeguards + requirePd + swapCommand(current, power, data), 7);
        if (change.problem == RootClient.Problem.BATTERY) return Outcome.BATTERY;
        if (change.problem == RootClient.Problem.TIMEOUT) return Outcome.TIMEOUT;
        if (change.problem == RootClient.Problem.ROOT) return Outcome.ROOT;
        if (change.problem != RootClient.Problem.NONE) return Outcome.FAILED;

        RootClient.Reply readback = runner.run("sleep 1; " + PROBE, 8);
        if (readback.problem == RootClient.Problem.TIMEOUT) return Outcome.TIMEOUT;
        if (readback.problem == RootClient.Problem.ROOT) return Outcome.ROOT;
        if (readback.problem != RootClient.Problem.NONE) return Outcome.FAILED;
        Port after = parse(readback.output);
        if (!after.sameConnection(confirmed)) return Outcome.CONNECTION_CHANGED;
        return (!direction || after.capabilitiesKnown) && after.power == power && after.data == data
                ? Outcome.CONFIRMED : Outcome.FAILED;
    }

    private static String swapCommand(Port port, Power power, Data data) {
        return samePartnerAndRoles(port)
                + "exec dumpsys -t 4 usb set-port-roles port0 " + power.value + " " + data.value;
    }

    static String samePartnerAndRoles(Port port) {
        // Validate trusted input again at the boundary of the root shell.
        if (!port.partner.matches("[0-9]{1,20}:[0-9]{1,20}")
                || port.power == Power.UNKNOWN || port.data == Data.UNKNOWN) {
            throw new IllegalArgumentException("Unknown USB attachment or roles");
        }
        return "[ \"$(" + PARTNER + " 2>/dev/null)\" = '" + port.partner + "' ] || exit 92; "
                + requireRole("power_role", port.power.value)
                + requireRole("data_role", port.data.value);
    }

    private static String requireRole(String node, String role) {
        return "read -r active < /sys/class/typec/port0/" + node + " || exit 92; "
                + "case \"$active\" in '" + role + "'|*'[" + role + "]'*) ;; *) exit 92;; esac; ";
    }

    static Port parse(String dump) {
        String partner = field(dump, "USB_POWER_PARTNER");
        if (!partner.matches("[0-9]{1,20}:[0-9]{1,20}")) return Port.UNKNOWN;
        if (!"false".equals(field(dump, "is_simulation_active"))) return fallback(dump, partner);
        String port = block(dump, "usb_ports", "{", "}");
        if (port.isEmpty()) {
            // AOSP groups repeated fields into an array. Require one unambiguous port.
            String ports = block(dump, "usb_ports", "[", "]");
            port = block(ports, "", "{", "}");
        }
        if (!"port0".equals(field(block(port, "port", "{", "}"), "id"))) return fallback(dump, partner);
        String status = block(port, "status", "{", "}");
        if (!"true".equals(field(status, "connected"))) return fallback(dump, partner);
        String combinations = block(status, "role_combinations", "[", "]");
        String direct = block(status, "role_combinations", "{", "}");
        status = status.replace(combinations, "").replace(direct, "");
        String powerRole = field(status, "power_role");
        String dataRole = field(status, "data_role");
        Power power = power(powerRole);
        Data data = data(dataRole);
        if (power == Power.UNKNOWN || data == Data.UNKNOWN) return fallback(dump, partner);
        boolean supportsPower = false;
        boolean supportsData = false;
        boolean sourceHost = false;
        boolean sinkDevice = false;
        Matcher pair = ROLE_PAIR.matcher(combinations.isEmpty() ? "role_combinations={\n" + direct + "}\n"
                : combinations);
        while (pair.find()) {
            sourceHost |= "source".equals(pair.group(1)) && "host".equals(pair.group(2));
            sinkDevice |= "sink".equals(pair.group(1)) && "device".equals(pair.group(2));
            if (power.opposite().value.equals(pair.group(1)) && data.value.equals(pair.group(2))) {
                supportsPower = true;
            }
            if (power.value.equals(pair.group(1)) && data.opposite().value.equals(pair.group(2))) {
                supportsData = true;
            }
        }
        boolean canSwap = supportsPower && "true".equals(field(port, "can_change_power_role"));
        boolean canSwapData = supportsData && "true".equals(field(port, "can_change_data_role"));
        boolean modeCanChange = "true".equals(field(port, "can_change_mode"));
        boolean bothCanChange = "true".equals(field(port, "can_change_power_role"))
                && "true".equals(field(port, "can_change_data_role"));
        boolean coupledAllowed = "yes".equals(field(dump, "USB_POWER_PD")) && (modeCanChange || bothCanChange);
        return new Port(power, data, partner, canSwap, canSwapData, true,
                coupledAllowed && sourceHost, coupledAllowed && sinkDevice);
    }

    private static Port fallback(String dump, String partner) {
        Power power = power(activeRole(field(dump, "USB_POWER_POWER")));
        Data data = data(activeRole(field(dump, "USB_POWER_DATA")));
        return new Port(power, data, partner, false, false, false, false, false);
    }

    private static String activeRole(String value) {
        Matcher match = ACTIVE_ROLE.matcher(value);
        if (!match.find()) return value;
        String role = match.group(1);
        return match.find() ? "" : role;
    }

    private static Power power(String value) {
        if ("source".equals(value)) return Power.SOURCE;
        if ("sink".equals(value)) return Power.SINK;
        return Power.UNKNOWN;
    }

    private static Data data(String value) {
        if ("host".equals(value)) return Data.HOST;
        if ("device".equals(value)) return Data.DEVICE;
        return Data.UNKNOWN;
    }

    private static String field(String text, String name) {
        Matcher match = Pattern.compile("(?m)^[ \\t]*" + name + "=([^\\r\\n]+)$").matcher(text);
        if (!match.find()) return "";
        String value = match.group(1).trim();
        return match.find() ? "" : value;
    }

    private static String block(String text, String name, String start, String end) {
        String prefix = name.isEmpty() ? "" : name + "=";
        Matcher match = Pattern.compile("(?ms)^([ \\t]*)" + prefix + Pattern.quote(start)
                + "[ \\t]*\\r?\\n(.*?)^\\1" + Pattern.quote(end) + "[ \\t]*\\r?$").matcher(text);
        if (!match.find()) return "";
        String body = match.group(2);
        return match.find() ? "" : body;
    }
}
