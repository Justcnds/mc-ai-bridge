package com.mcaibridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.class_1132;
import net.minecraft.class_310;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class McAiBridgeServer {
    public static final Logger LOGGER = LoggerFactory.getLogger("MCAiBridge");
    public static final int HTTP_PORT = 18080;
    private static final long TASK_TIMEOUT_MS = 3500L;
    public static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static volatile MinecraftServer activeServer;
    private static volatile HttpServer httpServer;
    private static volatile ExecutorService httpExecutor;
    private static volatile ScheduledExecutorService ipcScheduler;
    private static volatile Path runDirPath;
    private static volatile Path bridgeDir;
    private static volatile Path requestsDir;
    private static volatile Path responsesDir;
    private static volatile Path liveStateFile;
    private static volatile long lastCleanupMs = 0L;

    private McAiBridgeServer() {
    }

    public static boolean isRunning() {
        return STARTED.get();
    }

    @FunctionalInterface
    public interface ServerTask<T> {
        T run(MinecraftServer server) throws Exception;
    }

    public static synchronized void ensureStarted(String trigger) {
        if (STARTED.get()) {
            LOGGER.debug("[MCAiBridge] Already started (trigger={})", trigger);
            return;
        }

        Object prevStop = System.getProperties().remove("mcaibridge.stopCallback");
        if (prevStop instanceof Runnable r) {
            try {
                r.run();
            } catch (Throwable t) {
                LOGGER.warn("[MCAiBridge] Error stopping previous instance", t);
            }
        }

        try {
            Path runDir = resolveRunDir();
            runDirPath = runDir;
            BridgeConfig cfg = BridgeConfig.get(runDir);

            bridgeDir = runDir.resolve("mcaibridge");
            requestsDir = bridgeDir.resolve("requests");
            responsesDir = bridgeDir.resolve("responses");
            liveStateFile = bridgeDir.resolve("live_state.json");
            Files.createDirectories(requestsDir);
            Files.createDirectories(responsesDir);

            startHttpServer();
            startIpcLoops();

            STARTED.set(true);
            System.getProperties().put("mcaibridge.stopCallback", (Runnable) McAiBridgeServer::shutdown);
            LOGGER.info("[MCAiBridge] Bridge started via '{}': HTTP=http://127.0.0.1:{}, IPC={}, 25565-HTTP-Token={}",
                    trigger, HTTP_PORT, bridgeDir, cfg.remoteHttpToken);
        } catch (Throwable t) {
            LOGGER.error("[MCAiBridge] Failed to start bridge via '{}'", trigger, t);
        }
    }

    public static synchronized void shutdown() {
        STARTED.set(false);
        if (ipcScheduler != null) {
            ipcScheduler.shutdownNow();
            ipcScheduler = null;
        }
        if (httpServer != null) {
            try {
                httpServer.stop(0);
            } catch (Throwable ignored) {
            }
            httpServer = null;
        }
        if (httpExecutor != null) {
            httpExecutor.shutdownNow();
            httpExecutor = null;
        }
        LOGGER.info("[MCAiBridge] Bridge stopped.");
    }

    private static void startHttpServer() throws IOException {
        HttpServer srv = HttpServer.create(
                new InetSocketAddress(InetAddress.getByName("127.0.0.1"), HTTP_PORT), 64);
        ExecutorService exec = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "MCAiBridge-HTTP");
            t.setDaemon(true);
            return t;
        });
        srv.setExecutor(exec);
        srv.createContext("/", McAiBridgeServer::handleHttp);
        srv.start();
        httpServer = srv;
        httpExecutor = exec;
    }

    private static void startIpcLoops() {
        ScheduledExecutorService sched = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "MCAiBridge-IPC");
            t.setDaemon(true);
            return t;
        });
        sched.scheduleAtFixedRate(McAiBridgeServer::pollRequestsSafe, 50L, 50L, TimeUnit.MILLISECONDS);
        sched.scheduleAtFixedRate(McAiBridgeServer::writeLiveStateSafe, 100L, 200L, TimeUnit.MILLISECONDS);
        ipcScheduler = sched;
    }

    private static void handleHttp(HttpExchange ex) throws IOException {
        Headers respHeaders = ex.getResponseHeaders();
        respHeaders.set("Access-Control-Allow-Origin", "*");
        respHeaders.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        respHeaders.set("Access-Control-Allow-Headers", "Content-Type");

        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        String rawQuery = ex.getRequestURI().getRawQuery();

        if ("OPTIONS".equalsIgnoreCase(method)) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }

        if ("/".equals(path) || "/index.html".equals(path)) {
            byte[] bytes = WebDashboardHtml.HTML.getBytes(StandardCharsets.UTF_8);
            respHeaders.set("Content-Type", "text/html; charset=utf-8");
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
            return;
        }

        String action = null;
        try {
            JsonObject params = new JsonObject();
            mergeQueryParams(rawQuery, params);

            if ("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method)) {
                String body = readBody(ex.getRequestBody());
                if (!body.isBlank()) {
                    JsonObject bodyJson = JsonParser.parseString(body).getAsJsonObject();
                    for (String k : bodyJson.keySet()) {
                        params.add(k, bodyJson.get(k));
                    }
                }
            }

            if ("/api/action".equals(path)) {
                if (!params.has("action")) {
                    throw new IllegalArgumentException("Missing 'action' field.");
                }
                action = params.get("action").getAsString();
                if (params.has("params") && params.get("params").isJsonObject()) {
                    params = params.getAsJsonObject("params");
                }
            } else {
                action = routeToAction(path);
            }

            if (action == null) {
                sendJson(ex, 404, errorEnvelope("not_found", "Unknown endpoint: " + path));
                return;
            }

            JsonObject data = BridgeActions.dispatch(action, params);
            sendJson(ex, 200, okEnvelope(action, data));
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, errorEnvelope(action, e.getMessage()));
        } catch (IllegalStateException e) {
            sendJson(ex, 409, errorEnvelope(action, e.getMessage()));
        } catch (Throwable t) {
            String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            sendJson(ex, 500, errorEnvelope(action, msg));
        }
    }

    private static String routeToAction(String path) {
        return switch (path) {
            case "/api/status" -> "status";
            case "/api/player" -> "player";
            case "/api/world" -> "world";
            case "/api/blocks/scan" -> "scan_blocks";
            case "/api/blocks/search" -> "search_blocks";
            case "/api/entities" -> "entities";
            case "/api/blocks/set" -> "set_blocks";
            case "/api/blocks/fill" -> "fill_blocks";
            case "/api/build/shape" -> "build_shape";
            case "/api/build/clone" -> "clone_blocks";
            case "/api/undo" -> "undo";
            case "/api/redo" -> "redo";
            case "/api/command" -> "command";
            case "/api/tp" -> "tp";
            default -> null;
        };
    }

    private static void writeLiveStateSafe() {
        try {
            JsonObject snap = BridgeActions.tryReadLiveSnapshotOnClient();
            if (snap == null) {
                return;
            }
            atomicWriteText(liveStateFile, GSON.toJson(snap));
        } catch (Throwable ignored) {
        }
    }

    private static void pollRequestsSafe() {
        try {
            if (requestsDir == null || !Files.isDirectory(requestsDir)) return;

            List<Path> files = new ArrayList<>();
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(requestsDir, "*.json")) {
                for (Path p : ds) {
                    files.add(p);
                }
            }
            if (!files.isEmpty()) {
                files.sort(Comparator.comparing(p -> p.getFileName().toString()));
                for (Path reqFile : files) {
                    processSingleIpcRequest(reqFile);
                }
            }

            long now = System.currentTimeMillis();
            if (now - lastCleanupMs > 60_000L) {
                lastCleanupMs = now;
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(responsesDir, "*.json")) {
                    for (Path p : ds) {
                        if (now - Files.getLastModifiedTime(p).toMillis() > 300_000L) {
                            Files.deleteIfExists(p);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            LOGGER.warn("[MCAiBridge] IPC poll error", t);
        }
    }

    private static void processSingleIpcRequest(Path reqFile) {
        String id = stripExtension(reqFile.getFileName().toString());
        String action = null;
        JsonObject envelope;
        try {
            String content = Files.readString(reqFile, StandardCharsets.UTF_8);
            if (content.isBlank()) {
                return;
            }
            JsonObject req = JsonParser.parseString(content).getAsJsonObject();
            if (req.has("id") && !req.get("id").isJsonNull()) {
                id = req.get("id").getAsString();
            }
            if (!req.has("action") || req.get("action").isJsonNull()) {
                throw new IllegalArgumentException("IPC request missing 'action'.");
            }
            action = req.get("action").getAsString();
            JsonObject params;
            if (req.has("params") && req.get("params").isJsonObject()) {
                params = req.getAsJsonObject("params");
            } else {
                params = new JsonObject();
                for (String k : req.keySet()) {
                    if (!"id".equals(k) && !"action".equals(k)) {
                        params.add(k, req.get(k));
                    }
                }
            }
            JsonObject data = BridgeActions.dispatch(action, params);
            envelope = okEnvelope(action, data);
            envelope.addProperty("id", id);
        } catch (Throwable t) {
            String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            envelope = errorEnvelope(action, msg);
            envelope.addProperty("id", id);
        } finally {
            try {
                Files.deleteIfExists(reqFile);
            } catch (IOException ignored) {
            }
        }

        try {
            Path respFile = responsesDir.resolve(sanitizeFilename(id) + ".json");
            atomicWriteText(respFile, GSON.toJson(envelope));
        } catch (Throwable t) {
            LOGGER.error("[MCAiBridge] Failed to write IPC response for {}", id, t);
        }
    }

    public static <T> T runOnClient(Callable<T> task) throws Exception {
        class_310 mc = class_310.method_1551();
        if (mc == null) {
            throw new IllegalStateException("MinecraftClient instance is null.");
        }
        BridgeActions.ActorContext captured = BridgeActions.captureActorContext();
        CompletableFuture<T> fut = new CompletableFuture<>();
        mc.execute(() -> {
            BridgeActions.ActorContext prev = BridgeActions.captureActorContext();
            captured.apply();
            try {
                fut.complete(task.call());
            } catch (Throwable t) {
                fut.completeExceptionally(t);
            } finally {
                prev.apply();
            }
        });
        return awaitFuture(fut, "Client thread timeout");
    }

    public static void setActiveServer(MinecraftServer srv) {
        activeServer = srv;
    }

    public static MinecraftServer getActiveServer() {
        MinecraftServer srv = activeServer;
        if (srv != null) return srv;
        try {
            class_310 mc = class_310.method_1551();
            return mc != null ? mc.method_1576() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static BridgeConfig getConfig() {
        return BridgeConfig.get(runDirPath != null ? runDirPath : resolveRunDir());
    }

    private static Path resolveRunDir() {
        try {
            Path p = net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir();
            if (p != null) return p.toAbsolutePath().normalize();
        } catch (Throwable ignored) {
        }
        try {
            class_310 mc = class_310.method_1551();
            if (mc != null && mc.field_1697 != null) {
                return mc.field_1697.toPath().toAbsolutePath().normalize();
            }
        } catch (Throwable ignored) {
        }
        return Path.of(".").toAbsolutePath().normalize();
    }

    public static <T> T runOnServer(ServerTask<T> task) throws Exception {
        MinecraftServer server = getActiveServer();
        if (server == null) {
            throw new IllegalStateException("IntegratedServer is not running (not in singleplayer or world not loaded).");
        }
        if (server.method_18854()) {
            return task.run(server);
        }
        BridgeActions.ActorContext captured = BridgeActions.captureActorContext();
        CompletableFuture<T> fut = new CompletableFuture<>();
        server.execute(() -> {
            BridgeActions.ActorContext prev = BridgeActions.captureActorContext();
            captured.apply();
            try {
                fut.complete(task.run(server));
            } catch (Throwable t) {
                fut.completeExceptionally(t);
            } finally {
                prev.apply();
            }
        });
        return awaitFuture(fut, "IntegratedServer thread timeout");
    }

    /**
     * Entry point called reflectively by mc-mod-sync's HostHttpServer for single-port 25565 remote AI access.
     * Returns Object[] { Integer statusCode, String jsonBody }.
     */
    public static Object[] handleBridgedHttp(String method, String subPath, String rawQuery,
                                             byte[] bodyBytes, String authHeader, String tokenHeader) {
        if ("OPTIONS".equalsIgnoreCase(method)) {
            return new Object[]{204, ""};
        }

        String action = null;
        try {
            BridgeConfig cfg = getConfig();
            if (!cfg.enableRemoteHttpViaModSync) {
                return new Object[]{403, GSON.toJson(errorEnvelope("forbidden",
                        "Remote 25565 HTTP AI bridge is disabled in config/mc-ai-bridge.json."))};
            }

            JsonObject params = new JsonObject();
            mergeQueryParams(rawQuery, params);

            String candidateToken = "";
            if (authHeader != null && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
                candidateToken = authHeader.substring(7).trim();
            } else if (tokenHeader != null && !tokenHeader.isBlank()) {
                candidateToken = tokenHeader.trim();
            } else if (params.has("token") && !params.get("token").isJsonNull()) {
                candidateToken = params.get("token").getAsString().trim();
            }
            params.remove("token");

            if (!cfg.tokenMatches(candidateToken)) {
                return new Object[]{401, GSON.toJson(errorEnvelope("unauthorized",
                        "Unauthorized: invalid or missing remoteHttpToken (Authorization: Bearer <token>, X-Bridge-Token, or ?token=)."))};
            }

            if ("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method)) {
                String body = bodyBytes != null ? new String(bodyBytes, StandardCharsets.UTF_8) : "";
                if (!body.isBlank()) {
                    JsonObject bodyJson = JsonParser.parseString(body).getAsJsonObject();
                    for (String k : bodyJson.keySet()) {
                        if (!"token".equals(k)) {
                            params.add(k, bodyJson.get(k));
                        }
                    }
                }
            }

            String normalizedPath = (subPath == null || subPath.isBlank() || "/".equals(subPath)) ? "/api/status" : subPath;
            if ("/api/action".equals(normalizedPath)) {
                if (!params.has("action")) {
                    throw new IllegalArgumentException("Missing 'action' field.");
                }
                action = params.get("action").getAsString();
                if (params.has("params") && params.get("params").isJsonObject()) {
                    params = params.getAsJsonObject("params");
                }
            } else {
                action = routeToAction(normalizedPath);
            }

            if (action == null) {
                return new Object[]{404, GSON.toJson(errorEnvelope("not_found", "Unknown endpoint: /mcaibridge" + normalizedPath))};
            }

            JsonObject data = BridgeActions.dispatchFromRemoteHttp(action, params);
            return new Object[]{200, GSON.toJson(okEnvelope(action, data))};
        } catch (IllegalArgumentException e) {
            return new Object[]{400, GSON.toJson(errorEnvelope(action, e.getMessage()))};
        } catch (IllegalStateException e) {
            return new Object[]{409, GSON.toJson(errorEnvelope(action, e.getMessage()))};
        } catch (Throwable t) {
            String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            return new Object[]{500, GSON.toJson(errorEnvelope(action, msg))};
        }
    }

    private static <T> T awaitFuture(CompletableFuture<T> fut, String timeoutMessage) throws Exception {
        try {
            return fut.get(TASK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.ExecutionException ee) {
            Throwable cause = ee.getCause();
            if (cause instanceof Exception ex) throw ex;
            throw new RuntimeException(cause);
        } catch (java.util.concurrent.TimeoutException te) {
            throw new IllegalStateException(timeoutMessage + " (" + TASK_TIMEOUT_MS + "ms)");
        }
    }

    private static void atomicWriteText(Path target, String content) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static JsonObject okEnvelope(String action, JsonElement data) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        if (action != null) o.addProperty("action", action);
        o.addProperty("timestampMs", System.currentTimeMillis());
        o.add("data", data);
        return o;
    }

    private static JsonObject errorEnvelope(String action, String error) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        if (action != null) o.addProperty("action", action);
        o.addProperty("timestampMs", System.currentTimeMillis());
        o.addProperty("error", error != null ? error : "Unknown error");
        return o;
    }

    private static void sendJson(HttpExchange ex, int status, JsonObject body) throws IOException {
        byte[] bytes = GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String readBody(InputStream is) throws IOException {
        return new String(is.readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void mergeQueryParams(String rawQuery, JsonObject target) {
        if (rawQuery == null || rawQuery.isBlank()) return;
        for (String pair : rawQuery.split("&")) {
            int idx = pair.indexOf('=');
            String k = URLDecoder.decode(idx >= 0 ? pair.substring(0, idx) : pair, StandardCharsets.UTF_8);
            String v = idx >= 0 ? URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8) : "";
            if (!k.isEmpty()) {
                if ("true".equalsIgnoreCase(v) || "false".equalsIgnoreCase(v)) {
                    target.addProperty(k, Boolean.parseBoolean(v));
                } else {
                    try {
                        target.addProperty(k, Long.parseLong(v));
                    } catch (NumberFormatException nfe) {
                        try {
                            target.addProperty(k, Double.parseDouble(v));
                        } catch (NumberFormatException nfe2) {
                            target.addProperty(k, v);
                        }
                    }
                }
            }
        }
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String sanitizeFilename(String s) {
        return s.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}
