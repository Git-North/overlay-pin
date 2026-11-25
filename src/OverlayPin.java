import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousCloseException;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * overlay-pin: pin and unpin Steam overlay windows from the terminal, through the Overlay Auto-Pin
 * Millennium plugin. Needs Java 17+ (Unix-domain sockets work on macOS, Linux and Windows 10+).
 *
 * It sends one JSON request line to the plugin's socket and prints the one-line JSON answer.
 * The socket path rule is the same as in backend/cli_socket.lua.
 */
public final class OverlayPin {
    static final String VERSION = "0.1.0";
    static final List<String> WINDOWS = List.of("notes", "browser", "achievements", "timer", "guides", "discussions");

    static final int EXIT_OK = 0, EXIT_FAILED = 1, EXIT_USAGE = 2, EXIT_UNREACHABLE = 3;

    static final String USAGE = String.join("\n",
        "usage: overlay-pin <command> [options]",
        "",
        "commands:",
        "  list                    the pinnable overlay windows that are open, and whether they are pinned",
        "  pin <window|all>        pin a window to the game",
        "  unpin <window|all>      unpin a window",
        "  toggle <window>         flip a window's pin",
        "  status                  plugin state",
        "",
        "windows: " + String.join(", ", WINDOWS),
        "",
        "options:",
        "  --no-refresh            with the overlay closed, don't flash it open to apply the change now",
        "                          (the change then shows the next time the overlay closes)",
        "  --json                  print the plugin's JSON answer as is",
        "  --socket <path>         socket path (default: $OVERLAY_AUTOPIN_SOCKET or the per-OS path)",
        "  --timeout <seconds>     how long to wait for an answer (default 10)",
        "  -h, --help, --version",
        "",
        "A window can only be pinned once it exists: open it in the overlay (Shift+Tab) at least once.",
        "exit codes: 0 ok, 1 the plugin reported a failure, 2 usage error, 3 plugin not reachable");

    public static void main(String[] args) {
        System.exit(run(args));
    }

    static int run(String[] args) {
        String command = null, window = null, socket = null;
        boolean json = false, refresh = true;
        double timeout = 10;
        List<String> positional = new ArrayList<>();
        try {
            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                switch (a) {
                    case "-h", "--help", "help" -> { System.out.println(USAGE); return EXIT_OK; }
                    case "--version" -> { System.out.println("overlay-pin " + VERSION); return EXIT_OK; }
                    case "--json" -> json = true;
                    case "--no-refresh" -> refresh = false;
                    case "--socket" -> socket = need(args, ++i, a);
                    case "--timeout" -> timeout = parseTimeout(need(args, ++i, a));
                    default -> {
                        if (a.startsWith("--socket=")) socket = a.substring(9);
                        else if (a.startsWith("--timeout=")) timeout = parseTimeout(a.substring(10));
                        else if (a.startsWith("-") && a.length() > 1) throw new Usage("unknown option " + a);
                        else positional.add(a);
                    }
                }
            }
            if (positional.isEmpty()) throw new Usage("no command given");
            command = positional.get(0).toLowerCase(Locale.ROOT);
            switch (command) {
                case "list", "ls", "status" -> {
                    if (positional.size() > 1) throw new Usage(command + " takes no window");
                    if (command.equals("ls")) command = "list";
                }
                case "pin", "unpin", "toggle" -> {
                    if (positional.size() != 2) throw new Usage(command + " needs one window: " + String.join(", ", WINDOWS) + (command.equals("toggle") ? "" : ", all"));
                    window = positional.get(1).toLowerCase(Locale.ROOT);
                    if (!WINDOWS.contains(window) && !(window.equals("all") && !command.equals("toggle"))) {
                        throw new Usage("unknown window \"" + positional.get(1) + "\"; use one of: " + String.join(", ", WINDOWS) + (command.equals("toggle") ? "" : ", all"));
                    }
                }
                default -> throw new Usage("unknown command \"" + positional.get(0) + "\"");
            }
        } catch (Usage e) {
            System.err.println("overlay-pin: " + e.getMessage());
            System.err.println("run overlay-pin --help for usage");
            return EXIT_USAGE;
        }

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("cmd", command);
        if (window != null) request.put("window", window);
        if (!refresh) request.put("refresh", false);

        Path path;
        try {
            path = socket != null ? Path.of(socket) : defaultSocketPath();
        } catch (IllegalStateException e) {
            System.err.println("overlay-pin: " + e.getMessage() + "; pass --socket");
            return EXIT_UNREACHABLE;
        }

        String answer;
        try {
            answer = exchange(path, Json.write(request), (long) (timeout * 1000));
        } catch (Unreachable e) {
            System.err.println("overlay-pin: " + e.getMessage());
            return EXIT_UNREACHABLE;
        }

        if (json) {
            System.out.println(answer);
            Object parsed = tryParse(answer);
            return parsed instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get("ok")) ? EXIT_OK : EXIT_FAILED;
        }
        Object parsed = tryParse(answer);
        if (!(parsed instanceof Map<?, ?> m)) {
            System.err.println("overlay-pin: the plugin sent something that is not a JSON object: " + answer);
            return EXIT_FAILED;
        }
        return print(command, m);
    }

    /* ------------------------------------------------------------------ socket */

    static Path defaultSocketPath() {
        String override = System.getenv("OVERLAY_AUTOPIN_SOCKET");
        if (override != null && !override.isEmpty()) return Path.of(override);
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            String base = System.getenv("LOCALAPPDATA");
            if (base == null || base.isEmpty()) throw new IllegalStateException("LOCALAPPDATA is not set");
            return Path.of(base, "Millennium", "overlay-autopin.sock");
        }
        String home = System.getenv("HOME");
        if (home == null || home.isEmpty()) home = System.getProperty("user.home");
        if (os.contains("mac") || os.contains("darwin")) {
            return Path.of(home, "Library", "Application Support", "Millennium", "overlay-autopin.sock");
        }
        String runtime = System.getenv("XDG_RUNTIME_DIR");
        if (runtime != null && !runtime.isEmpty()) return Path.of(runtime, "overlay-autopin.sock");
        return Path.of(home, ".local", "share", "millennium", "overlay-autopin.sock");
    }

    static String exchange(Path path, String request, long timeoutMs) throws Unreachable {
        if (!Files.exists(path)) {
            throw new Unreachable("no plugin socket at " + path + "\n  Is Steam running with Millennium and the Overlay Auto-Pin plugin enabled?");
        }
        SocketChannel ch = connect(path);
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(timeoutMs);
                ch.close();
            } catch (InterruptedException | IOException ignored) {
                // finished in time
            }
        }, "overlay-pin-timeout");
        watchdog.setDaemon(true);
        watchdog.start();
        try (ch) {
            ByteBuffer out = ByteBuffer.wrap((request + "\n").getBytes(StandardCharsets.UTF_8));
            while (out.hasRemaining()) ch.write(out);
            ByteArrayOutputStream got = new ByteArrayOutputStream();
            ByteBuffer in = ByteBuffer.allocate(8192);
            while (true) {
                in.clear();
                int n = ch.read(in);
                if (n < 0) break;
                got.write(in.array(), 0, n);
                if (got.size() > 4 * 1024 * 1024) throw new Unreachable("the answer is too large");
                if (indexOfNewline(in.array(), n) >= 0) break;
            }
            String s = got.toString(StandardCharsets.UTF_8);
            int nl = s.indexOf('\n');
            if (nl >= 0) s = s.substring(0, nl);
            if (s.isBlank()) throw new Unreachable("the plugin closed the connection without an answer");
            return s.strip();
        } catch (AsynchronousCloseException e) {
            throw new Unreachable("no answer within " + timeoutMs / 1000.0 + " s (the plugin's frontend may be busy or not loaded)");
        } catch (IOException e) {
            throw new Unreachable("socket error: " + e.getMessage());
        } finally {
            watchdog.interrupt();
        }
    }

    /** Delays between connect attempts when the plugin refuses: about 0.8 s in all. */
    static final int[] CONNECT_RETRY_MS = {25, 50, 100, 200, 400};

    /**
     * Connect, retrying a refused connection a few times. The plugin answers one request at a time, and when many
     * arrive at once (a hotkey pressed quickly, scripts) macOS refuses Unix-socket connections once the listen
     * backlog is full instead of queueing them. A refusal that lasts past the retries means nothing is listening.
     */
    static SocketChannel connect(Path path) throws Unreachable {
        for (int attempt = 0; ; attempt++) {
            SocketChannel ch;
            try {
                ch = SocketChannel.open(StandardProtocolFamily.UNIX);
            } catch (UnsupportedOperationException | IOException e) {
                throw new Unreachable("this Java or OS has no Unix-domain sockets (needs Java 16+, Windows 10 1803+): " + e.getMessage());
            }
            try {
                ch.connect(UnixDomainSocketAddress.of(path));
                return ch;
            } catch (IOException e) {
                try {
                    ch.close();
                } catch (IOException ignored) {
                    // already failed
                }
                boolean refused = e instanceof java.net.ConnectException;
                if (!refused || attempt >= CONNECT_RETRY_MS.length) {
                    throw new Unreachable("cannot connect to " + path + " (" + e.getMessage() + ")\n  The socket file is there but nothing answers: Steam may have quit without removing it.");
                }
                try {
                    Thread.sleep(CONNECT_RETRY_MS[attempt]);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new Unreachable("interrupted while connecting to " + path);
                }
            }
        }
    }

    static int indexOfNewline(byte[] b, int n) {
        for (int i = 0; i < n; i++) if (b[i] == '\n') return i;
        return -1;
    }

    /* ------------------------------------------------------------------ output */

    static int print(String command, Map<?, ?> m) {
        boolean ok = Boolean.TRUE.equals(m.get("ok"));
        switch (command) {
            case "list" -> {
                if (!ok) break;
                System.out.println("overlay " + (Boolean.TRUE.equals(m.get("overlayOpen")) ? "open" : "closed")
                    + (m.get("appId") != null ? ", game " + num(m.get("appId")) : ", no game known"));
                List<?> windows = m.get("windows") instanceof List<?> l ? l : List.of();
                if (windows.isEmpty()) {
                    System.out.println("no pinnable overlay windows are open (open one in the overlay with Shift+Tab)");
                }
                for (Object o : windows) {
                    if (!(o instanceof Map<?, ?> w)) continue;
                    String state = !Boolean.TRUE.equals(w.get("pinButton")) ? "no pin button found"
                        : Boolean.TRUE.equals(w.get("pinned")) ? "pinned" : "not pinned";
                    System.out.printf("  %-12s %s%n", w.get("window"), state);
                }
            }
            case "status" -> {
                if (!ok) break;
                System.out.println("plugin    " + (Boolean.TRUE.equals(m.get("stopped")) ? "stopped" : Boolean.TRUE.equals(m.get("started")) ? "running" : "starting"));
                System.out.println("overlay   " + (Boolean.TRUE.equals(m.get("overlayOpen")) ? "open" : "closed"));
                System.out.println("game      " + (m.get("appId") != null ? num(m.get("appId")) : "none known"));
                if (m.get("settings") instanceof Map<?, ?> s) {
                    List<String> auto = new ArrayList<>();
                    s.forEach((k, v) -> { if (Boolean.TRUE.equals(v)) auto.add(String.valueOf(k)); });
                    System.out.println("auto-pins " + (auto.isEmpty() ? "nothing" : String.join(", ", auto)));
                }
                System.out.println("clicks    " + num(m.get("clicks")));
                if (m.get("log") instanceof List<?> log && !log.isEmpty()) {
                    System.out.println("recent log:");
                    for (Object line : log) System.out.println("  " + line);
                }
            }
            default -> {
                if (m.get("results") instanceof List<?> results) {
                    for (Object o : results) {
                        if (!(o instanceof Map<?, ?> r)) continue;
                        boolean pinned = Boolean.TRUE.equals(r.get("pinned"));
                        String line;
                        if (r.get("error") != null) line = "failed: " + r.get("error");
                        else if (Boolean.TRUE.equals(r.get("changed"))) line = pinned ? "pinned" : "unpinned";
                        else line = pinned ? "already pinned" : "already unpinned";
                        System.out.printf("%-12s %s%n", r.get("window"), line);
                    }
                    if (results.isEmpty()) System.out.println("no pinnable overlay windows are open");
                }
                if (Boolean.TRUE.equals(m.get("refreshed"))) {
                    System.out.println("(overlay was closed: flashed it open and shut to apply the change)");
                } else if (m.containsKey("refreshed")) {
                    String why = m.get("refreshError") != null ? String.valueOf(m.get("refreshError")) : "--no-refresh";
                    System.out.println("(overlay is closed; the change shows the next time it closes: " + why + ")");
                }
            }
        }
        if (!ok) {
            Object err = m.get("error");
            System.err.println("overlay-pin: " + (err != null ? err : "the plugin reported a failure"));
            return EXIT_FAILED;
        }
        return EXIT_OK;
    }

    static String num(Object o) {
        if (o instanceof Double d && d == Math.rint(d) && !d.isInfinite()) return String.valueOf(d.longValue());
        return String.valueOf(o);
    }

    static Object tryParse(String s) {
        try {
            return Json.parse(s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Seconds for --timeout, in either form (--timeout 5 or --timeout=5): a finite number above 0. */
    static double parseTimeout(String s) throws Usage {
        double t;
        try {
            t = Double.parseDouble(s.strip());
        } catch (NumberFormatException e) {
            throw new Usage("--timeout needs a number of seconds, not \"" + s + "\"");
        }
        if (!(t > 0) || Double.isInfinite(t)) throw new Usage("--timeout must be a number of seconds more than 0");
        return t;
    }

    static String need(String[] args, int i, String opt) throws Usage {
        if (i >= args.length) throw new Usage(opt + " needs a value");
        return args[i];
    }

    static final class Usage extends Exception {
        Usage(String m) { super(m); }
    }

    static final class Unreachable extends Exception {
        Unreachable(String m) { super(m); }
    }

    /* ------------------------------------------------------------------ minimal JSON */

    static final class Json {
        private final String s;
        private int i;

        private Json(String s) { this.s = s; }

        static Object parse(String s) {
            Json p = new Json(s);
            p.ws();
            Object v = p.value();
            p.ws();
            if (p.i != s.length()) throw p.err("trailing characters");
            return v;
        }

        static String write(Object v) {
            StringBuilder b = new StringBuilder();
            write(b, v);
            return b.toString();
        }

        private static void write(StringBuilder b, Object v) {
            if (v == null) b.append("null");
            else if (v instanceof Boolean || v instanceof Number) b.append(v);
            else if (v instanceof Map<?, ?> m) {
                b.append('{');
                boolean first = true;
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (!first) b.append(',');
                    first = false;
                    quote(b, String.valueOf(e.getKey()));
                    b.append(':');
                    write(b, e.getValue());
                }
                b.append('}');
            } else if (v instanceof List<?> l) {
                b.append('[');
                for (int k = 0; k < l.size(); k++) {
                    if (k > 0) b.append(',');
                    write(b, l.get(k));
                }
                b.append(']');
            } else quote(b, String.valueOf(v));
        }

        private static void quote(StringBuilder b, String s) {
            b.append('"');
            for (char c : s.toCharArray()) {
                switch (c) {
                    case '"' -> b.append("\\\"");
                    case '\\' -> b.append("\\\\");
                    case '\n' -> b.append("\\n");
                    case '\r' -> b.append("\\r");
                    case '\t' -> b.append("\\t");
                    default -> {
                        if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                        else b.append(c);
                    }
                }
            }
            b.append('"');
        }

        private RuntimeException err(String what) {
            return new IllegalArgumentException("bad JSON at " + i + ": " + what);
        }

        private void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        private Object value() {
            if (i >= s.length()) throw err("unexpected end");
            char c = s.charAt(i);
            switch (c) {
                case '{': {
                    i++;
                    Map<String, Object> m = new LinkedHashMap<>();
                    ws();
                    if (peek('}')) { i++; return m; }
                    while (true) {
                        ws();
                        if (!peek('"')) throw err("expected a key");
                        String k = string();
                        ws();
                        expect(':');
                        ws();
                        m.put(k, value());
                        ws();
                        if (peek(',')) { i++; continue; }
                        expect('}');
                        return m;
                    }
                }
                case '[': {
                    i++;
                    List<Object> l = new ArrayList<>();
                    ws();
                    if (peek(']')) { i++; return l; }
                    while (true) {
                        ws();
                        l.add(value());
                        ws();
                        if (peek(',')) { i++; continue; }
                        expect(']');
                        return l;
                    }
                }
                case '"':
                    return string();
                case 't': word("true"); return Boolean.TRUE;
                case 'f': word("false"); return Boolean.FALSE;
                case 'n': word("null"); return null;
                default: {
                    int start = i;
                    while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
                    if (start == i) throw err("unexpected '" + c + "'");
                    return Double.parseDouble(s.substring(start, i));
                }
            }
        }

        private boolean peek(char c) { return i < s.length() && s.charAt(i) == c; }

        private void expect(char c) {
            if (!peek(c)) throw err("expected '" + c + "'");
            i++;
        }

        private void word(String w) {
            if (!s.startsWith(w, i)) throw err("expected " + w);
            i += w.length();
        }

        private String string() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (true) {
                if (i >= s.length()) throw err("unterminated string");
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c != '\\') { b.append(c); continue; }
                if (i >= s.length()) throw err("unterminated escape");
                char e = s.charAt(i++);
                switch (e) {
                    case 'n' -> b.append('\n');
                    case 't' -> b.append('\t');
                    case 'r' -> b.append('\r');
                    case 'b' -> b.append('\b');
                    case 'f' -> b.append('\f');
                    case 'u' -> {
                        if (i + 4 > s.length()) throw err("bad \\u escape");
                        b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                    }
                    default -> b.append(e);
                }
            }
        }
    }
}
