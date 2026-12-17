package com.mcaibridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.class_2540;
import net.minecraft.class_2960;
import net.minecraft.class_3222;
import net.minecraft.server.MinecraftServer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Host/Server-side Fabric Play networking + lifecycle hooks so guests connected
 * over MC port 25565 can transparently forward AI actions to the host server.
 */
public final class BridgeNetworking {
    public static final class_2960 RPC_REQ_ID = new class_2960("mcaibridge", "rpc_req");
    public static final class_2960 RPC_RESP_ID = new class_2960("mcaibridge", "rpc_resp");
    private static final int MAX_PAYLOAD_BYTES = 950_000;

    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);
    private static final ExecutorService RPC_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "MCAiBridge-RPC");
        t.setDaemon(true);
        return t;
    });

    private BridgeNetworking() {
    }

    public static void registerServer() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        ServerLifecycleEvents.SERVER_STARTING.register(McAiBridgeServer::setActiveServer);
        ServerLifecycleEvents.SERVER_STOPPED.register(srv -> McAiBridgeServer.setActiveServer(null));

        ServerPlayNetworking.registerGlobalReceiver(RPC_REQ_ID, (server, player, handler, buf, responseSender) -> {
            final String reqId;
            final String action;
            final String paramsJson;
            try {
                reqId = readBlob(buf);
                action = readBlob(buf);
                paramsJson = readBlob(buf);
            } catch (Throwable t) {
                McAiBridgeServer.LOGGER.warn("[MCAiBridge] Malformed RPC request packet from {}: {}",
                        player.method_5477().getString(), t.getMessage());
                return;
            }

            RPC_EXECUTOR.submit(() -> handleGuestRpc(server, player, reqId, action, paramsJson));
        });
    }

    private static void handleGuestRpc(MinecraftServer server, class_3222 player,
                                       String reqId, String action, String paramsJson) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("reqId", reqId);
        try {
            BridgeConfig cfg = McAiBridgeServer.getConfig();
            if (!cfg.enableMultiplayerTunnel) {
                throw new IllegalStateException("Host has disabled multiplayer AI tunnel (enableMultiplayerTunnel=false).");
            }

            boolean isWriteOrPrivileged = BridgeActions.isPrivilegedAction(action);
            if (isWriteOrPrivileged) {
                if (cfg.requireOpForGuestWrite && !player.method_5687(2)) {
                    throw new IllegalStateException(
                            "需要房主给予 OP 权限（或开启局域网“允许作弊”）才能使用 '" + action + "' 修改/操控世界。");
                }
            } else {
                if (!cfg.allowGuestReadOnlyTunnel && cfg.requireOpForGuestWrite && !player.method_5687(2)) {
                    throw new IllegalStateException("Permission denied for read action '" + action + "'.");
                }
            }

            JsonObject params = new JsonObject();
            if (paramsJson != null && !paramsJson.isBlank()) {
                JsonElement el = JsonParser.parseString(paramsJson);
                if (el != null && el.isJsonObject()) {
                    params = el.getAsJsonObject();
                }
            }

            JsonObject data = BridgeActions.dispatchAsActor(action, params, player.method_5667());
            envelope.addProperty("ok", true);
            envelope.add("data", data);
        } catch (Throwable t) {
            envelope.addProperty("ok", false);
            String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            envelope.addProperty("error", msg);
        }

        try {
            String respJson = McAiBridgeServer.GSON.toJson(envelope);
            class_2540 respBuf = PacketByteBufs.create();
            writeBlob(respBuf, respJson);
            server.execute(() -> {
                if (player.field_13987 != null) {
                    ServerPlayNetworking.send(player, RPC_RESP_ID, respBuf);
                }
            });
        } catch (Throwable t) {
            McAiBridgeServer.LOGGER.warn("[MCAiBridge] Failed sending RPC response {} to {}: {}",
                    reqId, player.method_5477().getString(), t.getMessage());
        }
    }

    public static void writeBlob(class_2540 buf, String text) throws IOException {
        byte[] raw = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        if (raw.length > 256) {
            byte[] gz = gzip(raw);
            if (gz.length < raw.length) {
                if (gz.length > MAX_PAYLOAD_BYTES) {
                    throw new IllegalArgumentException("Compressed payload exceeds " + MAX_PAYLOAD_BYTES + " bytes.");
                }
                buf.writeBoolean(true);
                buf.writeInt(gz.length);
                buf.writeBytes(gz);
                return;
            }
        }
        if (raw.length > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("Payload exceeds " + MAX_PAYLOAD_BYTES + " bytes.");
        }
        buf.writeBoolean(false);
        buf.writeInt(raw.length);
        buf.writeBytes(raw);
    }

    public static String readBlob(class_2540 buf) throws IOException {
        boolean compressed = buf.readBoolean();
        int len = buf.readInt();
        if (len < 0 || len > MAX_PAYLOAD_BYTES) {
            throw new IOException("Invalid blob length: " + len);
        }
        byte[] bytes = new byte[len];
        buf.readBytes(bytes);
        if (compressed) {
            bytes = gunzip(bytes);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.min(raw.length, 4096));
        try (GZIPOutputStream gos = new GZIPOutputStream(baos)) {
            gos.write(raw);
        }
        return baos.toByteArray();
    }

    private static byte[] gunzip(byte[] gz) throws IOException {
        try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(gz));
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            int total = 0;
            while ((n = gis.read(buf)) >= 0) {
                total += n;
                if (total > 8 * 1024 * 1024) {
                    throw new IOException("Decompressed payload too large.");
                }
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        }
    }
}
