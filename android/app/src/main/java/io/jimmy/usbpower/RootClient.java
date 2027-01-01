package io.jimmy.usbpower;

import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class RootClient {
    private static final String CONTROL = "/data/adb/modules/jimmy_usb_power_control/control.sh";
    private static final String ROOT_MARKER = "USB_POWER_ROOT_OK";
    private static final int MODULE_MISSING = 91;
    private static final String BATTERY_GUARD = "read -r capacity < /sys/class/power_supply/battery/capacity || exit 94; "
            + "case \"$capacity\" in ''|*[!0-9]*) exit 94;; esac; "
            + "[ \"$capacity\" -gt 15 ] && [ \"$capacity\" -le 100 ] || exit 94; ";
    private static final int OUTPUT_LIMIT = 4096;
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static final Transport ROOT = RootClient::execute;
    private static final String ACCESS_READBACK = "if [ -r " + CONTROL + " ]; then sh " + CONTROL
            + " status; driver_result=$?; else driver_result=" + MODULE_MISSING + "; fi; "
            + UsbRoles.PROBE + "; exit \"$driver_result\"";
    private static volatile Mode visibleMode = Mode.UNKNOWN;

    enum Mode {
        NORMAL("normal", "Normal", "Cho phép nhận và cấp nguồn"),
        BLOCK_IN("block-in", "Block IN", "Chặn nhận nguồn"),
        BLOCK_OUT("block-out", "Block OUT", "Chặn cấp nguồn"),
        DATA_ONLY("data-only", "Data Only", "Giới hạn nguồn hai chiều"),
        CUSTOM("custom", "Android changed", ""),
        UNKNOWN("unknown", "Unknown", "");

        final String value;
        final String label;
        final String description;

        Mode(String value, String label, String description) {
            this.value = value;
            this.label = label;
            this.description = description;
        }

        boolean selectable() {
            return this != CUSTOM && this != UNKNOWN;
        }
    }

    enum Problem {
        NONE(""),
        ROOT("Không có quyền root. Có thể quyền đã bị từ chối hoặc thu hồi."),
        NO_SU("Không tìm thấy hoặc không chạy được su. Kiểm tra trình quản lý root."),
        MODULE("Không tìm thấy module Jimmy USB Power Control trong Magisk."),
        DRIVER("Không đọc được trạng thái driver USB."),
        TIMEOUT("Yêu cầu hết thời gian chờ. Kiểm tra quyền root và thử lại."),
        MODULE_BUSY("Module đang bận hoặc lỗi khóa điều khiển USB. Hãy cập nhật module Magisk."),
        CONNECT_USB("Module yêu cầu kết nối thiết bị USB trước."),
        BATTERY("Module yêu cầu pin trên 15% để chặn nhận nguồn."),
        EXTERNAL_LIMIT("Android đang quản lý giới hạn USB. Kiểm tra Cài đặt USB."),
        SERVICE("Dịch vụ module hoặc kết nối USB không sẵn sàng."),
        CHANGE_FAILED("Module không xác nhận thao tác. Kiểm tra kết nối USB và trạng thái hiện tại."),
        READBACK_MISMATCH("Driver báo chế độ khác với chế độ đã chọn. Kiểm tra trạng thái hiện tại.");

        final String message;

        Problem(String message) {
            this.message = message;
        }
    }

    static final class State {
        static final State UNKNOWN = new State(Mode.UNKNOWN, "", "", "");

        final Mode mode;
        final String sinkEnabled;
        final String sinkCurrent;
        final String sourceEnabled;

        State(Mode mode, String sinkEnabled, String sinkCurrent, String sourceEnabled) {
            this.mode = mode;
            this.sinkEnabled = sinkEnabled;
            this.sinkCurrent = sinkCurrent;
            this.sourceEnabled = sourceEnabled;
        }
    }

    static final class Result {
        final State state;
        final Problem problem;
        final boolean confirmed;

        Result(State state, Problem problem, boolean confirmed) {
            this.state = state;
            this.problem = problem;
            this.confirmed = confirmed;
        }
    }

    static final class Reply {
        final Problem problem;
        final String output;
        final boolean rootVerified;

        Reply(Problem problem, String output) {
            this(problem, output, false);
        }

        Reply(Problem problem, String output, boolean rootVerified) {
            this.problem = problem;
            this.output = output;
            this.rootVerified = rootVerified;
        }
    }

    static final class Access {
        final Result driver;
        final UsbRoles.Port port;
        final boolean granted;

        Access(Result driver, UsbRoles.Port port, boolean granted) {
            this.driver = driver;
            this.port = port;
            this.granted = granted;
        }
    }

    interface AccessCallback {
        void complete(Access result);
    }

    interface Callback {
        void complete(Result result);
    }

    interface Transport {
        Reply run(String command);
    }

    private RootClient() {}

    static void requestAccess(AccessCallback callback) {
        Handler main = new Handler(Looper.getMainLooper());
        WORK.execute(() -> {
            Access access = probeAccess(command -> executeShell(command, 60));
            main.post(() -> callback.complete(access));
        });
    }

    static Access probeAccess(Transport transport) {
        Reply reply = transport.run(ACCESS_READBACK);
        Result driver = transact(command -> reply, null);
        boolean granted = reply.rootVerified;
        UsbRoles.Port port = granted ? UsbRoles.parse(reply.output) : UsbRoles.Port.UNKNOWN;
        return new Access(driver, port, granted);
    }

    static void setVisibleMode(Mode mode) {
        visibleMode = mode;
    }

    static Mode visibleMode() {
        return visibleMode;
    }

    static void set(Mode mode, Callback callback) {
        if (mode == null || !mode.selectable()) {
            throw new IllegalArgumentException("Mode is not selectable");
        }
        submit(mode, callback);
    }

    private static void submit(Mode requested, Callback callback) {
        Handler main = new Handler(Looper.getMainLooper());
        WORK.execute(() -> {
            Result result = transact(ROOT, requested);
            main.post(() -> callback.complete(result));
        });
    }

    static Result transact(Transport transport, Mode requested) {
        Reply change = null;
        if (requested != null) {
            if (!requested.selectable()) {
                throw new IllegalArgumentException("Mode is not selectable");
            }
            change = transport.run("set " + requested.value);
            if (change.problem == Problem.ROOT || change.problem == Problem.NO_SU || change.problem == Problem.MODULE) {
                return new Result(State.UNKNOWN, change.problem, false);
            }
        }

        Reply status = transport.run("status");
        if (status.problem != Problem.NONE) {
            return new Result(State.UNKNOWN, status.problem, false);
        }

        State state = parseStatus(status.output);
        if (state.mode == Mode.UNKNOWN) {
            return new Result(state, Problem.DRIVER, false);
        }
        if (change == null) {
            return new Result(state, Problem.NONE, false);
        }
        if (change.problem == Problem.TIMEOUT) {
            return new Result(state, Problem.TIMEOUT, false);
        }
        if (change.problem != Problem.NONE) {
            Problem problem = change.problem == Problem.DRIVER ? Problem.CHANGE_FAILED : change.problem;
            return new Result(state, problem, false);
        }
        if (state.mode != requested) {
            return new Result(state, Problem.READBACK_MISMATCH, false);
        }
        return new Result(state, Problem.NONE, true);
    }

    static State parseStatus(String output) {
        Map<String, String> fields = new HashMap<>();
        for (String line : output.split("\\r?\\n")) {
            int separator = line.indexOf('=');
            if (separator < 0) continue;
            String key = line.substring(0, separator);
            switch (key) {
                case "MODE":
                case "SINK_ENABLE":
                case "SOURCE_ENABLE":
                case "SINK_CURRENT_UA":
                    if (fields.put(key, line.substring(separator + 1)) != null) {
                        return State.UNKNOWN;
                    }
                    break;
                default:
                    break;
            }
        }

        String reported = fields.get("MODE");
        String sink = fields.get("SINK_ENABLE");
        String source = fields.get("SOURCE_ENABLE");
        String current = fields.get("SINK_CURRENT_UA");
        if (!isFlag(sink) || !isFlag(source) || current == null || !current.matches("[0-9]{1,20}")) {
            return State.UNKNOWN;
        }

        for (Mode mode : Mode.values()) {
            if (mode != Mode.UNKNOWN && mode.value.equals(reported)) {
                return new State(mode, sink, current, source);
            }
        }
        return State.UNKNOWN;
    }

    private static boolean isFlag(String value) {
        return "0".equals(value) || "1".equals(value);
    }

    private static boolean hasRootMarker(String output) {
        return output.startsWith(ROOT_MARKER + "\n") || output.contains("\n" + ROOT_MARKER + "\n");
    }

    static Reply classify(int exitCode, String output) {
        if (!hasRootMarker(output)) {
            return new Reply(Problem.ROOT, "");
        }
        if (exitCode == 94) return new Reply(Problem.BATTERY, "", true);
        if (exitCode == MODULE_MISSING) {
            return new Reply(Problem.MODULE, "", true);
        }
        if (output.length() >= OUTPUT_LIMIT) return new Reply(Problem.DRIVER, "", true);
        if (exitCode != 0) {
            for (String line : output.split("\\r?\\n")) {
                switch (line) {
                    case "USB controller busy":
                        return new Reply(Problem.MODULE_BUSY, "", true);
                    case "Connect USB first":
                        return new Reply(Problem.CONNECT_USB, "", true);
                    case "Charging can only be blocked above 15% battery.":
                        return new Reply(Problem.BATTERY, "", true);
                    case "External USB limit detected. Check Android first.":
                        return new Reply(Problem.EXTERNAL_LIMIT, "", true);
                    case "USB session changed or service unavailable. Check connection and reboot.":
                        return new Reply(Problem.SERVICE, "", true);
                    default:
                        break;
                }
            }
            return new Reply(Problem.DRIVER, "", true);
        }
        return new Reply(Problem.NONE, output, true);
    }

    static boolean batteryAllowsBlockIn() {
        return executeShell(BATTERY_GUARD + "true", 5).problem == Problem.NONE;
    }

    static String guardMode(Mode expected) {
        if (!expected.selectable()) throw new IllegalArgumentException("Unconfirmed USB mode");
        return "driver=$(sh " + CONTROL + " status) || exit 92; "
                + "printf '%s\\n' \"$driver\" | grep -Fxq 'MODE=" + expected.value + "' || exit 92; ";
    }

    static String directionSafeguards(Mode initial, Mode requested) {
        return guardMode(initial) + (requested == Mode.BLOCK_IN ? BATTERY_GUARD : "");
    }

    static Result setDirectionLimit(Mode requested, Mode initial, UsbRoles.Port port) {
        return transact(command -> {
            if (!command.startsWith("set ")) return execute(command);
            return executeShell(directionSafeguards(initial, requested) + UsbRoles.samePartnerAndRoles(port)
                    + "exec sh " + CONTROL + " " + command, 15);
        }, requested);
    }

    static Result readStatus() {
        return transact(ROOT, null);
    }

    static void background(Runnable task) {
        WORK.execute(task);
    }

    private static Reply execute(String command) {
        return executeShell("[ -r " + CONTROL + " ] || exit " + MODULE_MISSING
                + "; exec sh " + CONTROL + " " + command, 35);
    }

    static Reply executeShell(String command, int timeoutSeconds) {
        Process process;
        try {
            process = new ProcessBuilder("su", "-c",
                    "[ \"$(id -u)\" = 0 ] || exit 90; printf '%s\\n' " + ROOT_MARKER
                    + "; " + command)
                    .redirectErrorStream(true).start();
        } catch (IOException | SecurityException e) {
            return new Reply(Problem.NO_SU, "");
        }

        FutureTask<String> output = new FutureTask<>(() -> collect(process.getInputStream()));
        Thread reader = new Thread(output, "usb-power-output");
        reader.setDaemon(true);
        reader.start();
        try {
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                return new Reply(Problem.TIMEOUT, "");
            }
            return classify(process.exitValue(), output.get(2, TimeUnit.SECONDS));
        } catch (TimeoutException e) {
            return new Reply(Problem.TIMEOUT, "");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Reply(Problem.TIMEOUT, "");
        } catch (ExecutionException e) {
            return new Reply(Problem.DRIVER, "");
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            output.cancel(true);
        }
    }

    private static String collect(InputStream stream) throws IOException {
        try (InputStream in = stream; ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[1024];
            int total = 0;
            int count;
            while ((count = in.read(chunk)) != -1) {
                int keep = Math.min(count, OUTPUT_LIMIT - total);
                buffer.write(chunk, 0, keep);
                total += keep;
            }
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
