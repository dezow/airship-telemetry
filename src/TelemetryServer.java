import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.BufferedWriter;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;
import java.security.MessageDigest;

public final class TelemetryServer {
    private static final int MAX_BODY_BYTES = 1_048_576;
    private static final int MAX_HISTORY_SAMPLES = 3_600;
    private static final AtomicReference<String> LATEST = new AtomicReference<>("{}");
    private static final AtomicLong SAMPLE_COUNT = new AtomicLong();
    private static final Deque<String> HISTORY = new ArrayDeque<>();
    private static final Object HISTORY_LOCK = new Object();
    private static final Pattern NUMBER_FIELD = Pattern.compile(
        "\\\"%s\\\"\\s*:\\s*(-?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?)"
    );
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
        .withLocale(Locale.ROOT)
        .withZone(ZoneId.systemDefault());

    private TelemetryServer() {}

    public static void main(String[] args) throws Exception {
        String environment = env("APP_ENV", "development");
        int port = args.length > 0 ? Integer.parseInt(args[0]) : Integer.parseInt(env("PORT", "3000"));
        String bindAddress = env("BIND_ADDRESS", "production".equalsIgnoreCase(environment) ? "0.0.0.0" : "127.0.0.1");
        String ingestToken = env("TELEMETRY_INGEST_TOKEN", "");
        if ("production".equalsIgnoreCase(environment) && ingestToken.isBlank()) {
            throw new IllegalStateException("TELEMETRY_INGEST_TOKEN est obligatoire en production");
        }
        InetSocketAddress address = new InetSocketAddress(InetAddress.getByName(bindAddress), port);
        HttpServer server = HttpServer.create(address, 0);
        server.setExecutor(Executors.newFixedThreadPool(4));

        Path root = Path.of("").toAbsolutePath();
        Path dashboard = root.resolve("dashboard.html");
        Path dataDirectory = root.resolve("data");
        Files.createDirectories(dataDirectory);
        SessionLog sessionLog = new SessionLog(dataDirectory.resolve("telemetry-" +
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault()).format(Instant.now()) +
            ".jsonl.gz"));
        ScheduledExecutorService inboxWatcher = args.length > 1
            ? startInboxWatcher(Path.of(args[1]).toAbsolutePath(), sessionLog)
            : null;

        server.createContext("/", exchange -> serveDashboard(exchange, dashboard));
        server.createContext("/health", exchange -> sendJson(exchange, 200,
            "{\"status\":\"ok\",\"samples\":" + SAMPLE_COUNT.get() + "}"));
        server.createContext("/api/latest", exchange -> {
            if (!"GET".equals(exchange.getRequestMethod())) {
                sendJson(exchange, 405, "{\"error\":\"method_not_allowed\"}");
                return;
            }
            sendJson(exchange, 200, LATEST.get());
        });
        server.createContext("/api/history", exchange -> {
            if (!"GET".equals(exchange.getRequestMethod())) {
                sendJson(exchange, 405, "{\"error\":\"method_not_allowed\"}");
                return;
            }
            List<String> copy;
            synchronized (HISTORY_LOCK) {
                copy = new ArrayList<>(HISTORY);
            }
            sendJson(exchange, 200, "[" + String.join(",", copy) + "]");
        });
        server.createContext("/ingest", exchange -> ingest(exchange, sessionLog, ingestToken));

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("\nArrêt du serveur de télémétrie.");
            if (inboxWatcher != null) inboxWatcher.shutdownNow();
            server.stop(0);
            try {
                sessionLog.close();
            } catch (IOException error) {
                System.err.println("Fermeture du journal impossible : " + error.getMessage());
            }
        }));

        server.start();
        String url = "http://" + bindAddress + ":" + port + "/";
        System.out.println("Télémétrie Minecraft prête : " + url);
        System.out.println("Réception JSON : POST " + url + "ingest");
        System.out.println("Journal compressé : " + sessionLog.path());
        if (args.length > 1) System.out.println("Fichier surveillé : " + Path.of(args[1]).toAbsolutePath());
        System.out.println("Ctrl+C pour arrêter. En attente du pont Minecraft…\n");
    }

    private static void serveDashboard(HttpExchange exchange, Path dashboard) throws IOException {
        if (!"GET".equals(exchange.getRequestMethod()) || !"/".equals(exchange.getRequestURI().getPath())) {
            sendText(exchange, 404, "Not found", "text/plain; charset=utf-8");
            return;
        }
        if (!Files.isRegularFile(dashboard)) {
            sendText(exchange, 500, "dashboard.html introuvable", "text/plain; charset=utf-8");
            return;
        }
        byte[] bytes = Files.readAllBytes(dashboard);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static void ingest(HttpExchange exchange, SessionLog sessionLog, String expectedToken) throws IOException {
        if (!"POST".equals(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"method_not_allowed\"}");
            return;
        }
        if (!expectedToken.isBlank() && !validToken(exchange, expectedToken)) {
            sendJson(exchange, 401, "{\"error\":\"unauthorized\"}");
            return;
        }

        byte[] bytes = readLimited(exchange.getRequestBody(), MAX_BODY_BYTES);
        if (bytes == null) {
            sendJson(exchange, 413, "{\"error\":\"payload_too_large\"}");
            return;
        }
        String json = new String(bytes, StandardCharsets.UTF_8).trim();
        if (!(json.startsWith("{") && json.endsWith("}"))) {
            sendJson(exchange, 400, "{\"error\":\"expected_json_object\"}");
            return;
        }

        acceptSample(json, sessionLog);
        sendJson(exchange, 202, "{\"accepted\":true,\"sample\":" + SAMPLE_COUNT.get() + "}");
    }

    private static void acceptSample(String json, SessionLog sessionLog) throws IOException {
        LATEST.set(json);
        long count = SAMPLE_COUNT.incrementAndGet();
        synchronized (HISTORY_LOCK) {
            HISTORY.addLast(json);
            while (HISTORY.size() > MAX_HISTORY_SAMPLES) {
                HISTORY.removeFirst();
            }
        }
        sessionLog.append(json);

        String pitch = findNumber(json, "pitch_deg");
        String roll = findNumber(json, "roll_deg");
        String gantry = findNumber(json, "position_blocks");
        String mass = findNumber(json, "mass_kg");
        System.out.printf("%s  #%d  pitch=%s°  roll=%s°  gantry=%s blocs  masse=%s%n",
            CLOCK.format(Instant.now()), count, pitch, roll, gantry, mass);
    }

    private static ScheduledExecutorService startInboxWatcher(Path inbox, SessionLog sessionLog) {
        ScheduledExecutorService watcher = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "telemetry-inbox-watcher");
            thread.setDaemon(true);
            return thread;
        });
        AtomicLong lastModified = new AtomicLong(-1);
        watcher.scheduleWithFixedDelay(() -> {
            try {
                if (!Files.isRegularFile(inbox)) return;
                long modified = Files.getLastModifiedTime(inbox).toMillis();
                if (modified == lastModified.get()) return;
                String json = Files.readString(inbox, StandardCharsets.UTF_8).trim();
                if (!(json.startsWith("{") && json.endsWith("}"))) return;
                lastModified.set(modified);
                acceptSample(json, sessionLog);
            } catch (Exception error) {
                System.err.println("Lecture du pont impossible : " + error.getMessage());
            }
        }, 0, 100, TimeUnit.MILLISECONDS);
        return watcher;
    }

    /**
     * Flux GZIP unique par session. Chaque ligne reste un objet JSON complet : la
     * compression est strictement sans perte et le fichier se lit comme un JSONL
     * ordinaire après décompression. Le mode syncFlush garde le journal exploitable
     * pendant que Minecraft tourne, sans attendre l'arrêt du serveur.
     */
    private static final class SessionLog implements AutoCloseable {
        private final Path path;
        private final BufferedWriter writer;

        private SessionLog(Path path) throws IOException {
            this.path = path;
            OutputStream file = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            GZIPOutputStream gzip = new GZIPOutputStream(file, 65_536, true);
            this.writer = new BufferedWriter(new OutputStreamWriter(gzip, StandardCharsets.UTF_8), 65_536);
        }

        private Path path() {
            return path;
        }

        private synchronized void append(String json) throws IOException {
            writer.write(json.replace("\r", "").replace("\n", ""));
            writer.newLine();
            writer.flush();
        }

        @Override
        public synchronized void close() throws IOException {
            writer.close();
        }

        @Override
        public String toString() {
            return path.toString();
        }
    }

    private static byte[] readLimited(InputStream input, int limit) throws IOException {
        byte[] buffer = new byte[8192];
        int total = 0;
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > limit) return null;
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static String findNumber(String json, String field) {
        Matcher matcher = Pattern.compile(String.format(NUMBER_FIELD.pattern(), Pattern.quote(field))).matcher(json);
        return matcher.find() ? matcher.group(1) : "—";
    }

    private static boolean validToken(HttpExchange exchange, String expectedToken) {
        String supplied = exchange.getRequestHeaders().getFirst("X-Telemetry-Token");
        if (supplied == null) {
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
                supplied = authorization.substring(7);
            }
        }
        if (supplied == null) return false;
        return MessageDigest.isEqual(
            expectedToken.getBytes(StandardCharsets.UTF_8),
            supplied.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        sendText(exchange, status, json, "application/json; charset=utf-8");
    }

    private static void sendText(HttpExchange exchange, int status, String text, String contentType) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
