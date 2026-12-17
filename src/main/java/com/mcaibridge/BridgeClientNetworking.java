package com.mcaibridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.class_2540;
import net.minecraft.class_310;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Client-side Fabric Play networking receiver + RPC caller for guest players
 * forwarding AI actions to the connected host over port 25565.
 */
public final class BridgeClientNetworking {
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);
    private static final Map<String, CompletableFuture<JsonObject>> PENDING = new ConcurrentHashMap<>();

    private BridgeClientNetworking() {
    }

    public static void registerClient() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        ClientPlayNetworking.registerGlobalReceiver(BridgeNetworking.RPC_RESP_ID, (client, handler, buf, responseSender) -> {
            try {
                String json = BridgeNetworking.readBlob(buf);
                JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
                String reqId = obj.has("reqId") ? obj.get("reqId").getAsString() : "";
                CompletableFuture<JsonObject> fut = PENDING.remove(reqId);
                if (fut != null) {
                    fut.complete(obj);
                }
            } catch (Throwable t) {
                McAiBridgeServer.LOGGER.warn("[MCAiBridge] Invalid RPC response packet: {}", t.getMessage());
            }
        });
    }

    public static boolean isHostTunnelAvailable() {
        try {
            class_310 mc = class_310.method_1551();
            if (mc == null || mc.field_1724 == null || mc.method_1576() != null) {
                return false;
            }
            return ClientPlayNetworking.canSend(BridgeNetworking.RPC_REQ_ID);
        } catch (Throwable t) {
            return false;
        }
    }

    public static JsonObject invokeRemote(String action, JsonObject params, long timeoutMs) throws Exception {
        class_310 mc = class_310.method_1551();
        if (mc == null || mc.field_1724 == null || mc.field_1724.field_3944 == null) {
            throw new IllegalStateException("Not connected to a multiplayer server.");
        }
        if (!ClientPlayNetworking.canSend(BridgeNetworking.RPC_REQ_ID)) {
            throw new IllegalStateException("Connected host does not support mcaibridge multiplayer RPC.");
        }

        String reqId = UUID.randomUUID().toString();
        CompletableFuture<JsonObject> fut = new CompletableFuture<>();
        PENDING.put(reqId, fut);
        try {
            class_2540 buf = PacketByteBufs.create();
            BridgeNetworking.writeBlob(buf, reqId);
            BridgeNetworking.writeBlob(buf, action != null ? action : "");
            BridgeNetworking.writeBlob(buf, params != null ? McAiBridgeServer.GSON.toJson(params) : "{}");

            mc.execute(() -> {
                if (mc.field_1724 != null && ClientPlayNetworking.canSend(BridgeNetworking.RPC_REQ_ID)) {
                    ClientPlayNetworking.send(BridgeNetworking.RPC_REQ_ID, buf);
                } else {
                    CompletableFuture<JsonObject> pending = PENDING.remove(reqId);
                    if (pending != null) {
                        pending.completeExceptionally(new IllegalStateException("Disconnected before sending RPC."));
                    }
                }
            });

            JsonObject resp = fut.get(Math.max(2000L, timeoutMs), TimeUnit.MILLISECONDS);
            boolean ok = resp.has("ok") && resp.get("ok").getAsBoolean();
            if (!ok) {
                String err = resp.has("error") ? resp.get("error").getAsString() : "Remote RPC failed.";
                throw new IllegalStateException(err);
            }
            return resp.has("data") && resp.get("data").isJsonObject()
                    ? resp.getAsJsonObject("data")
                    : new JsonObject();
        } finally {
            PENDING.remove(reqId);
        }
    }
}
