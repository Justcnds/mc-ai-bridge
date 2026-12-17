package com.mcaibridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.class_1132;
import net.minecraft.class_1297;
import net.minecraft.class_1309;
import net.minecraft.class_1656;
import net.minecraft.class_1657;
import net.minecraft.class_1661;
import net.minecraft.class_1702;
import net.minecraft.class_1799;
import net.minecraft.class_1934;
import net.minecraft.class_1937;
import net.minecraft.class_1959;
import net.minecraft.class_2165;
import net.minecraft.class_2168;
import net.minecraft.class_2248;
import net.minecraft.class_2338;
import net.minecraft.class_2350;
import net.minecraft.class_238;
import net.minecraft.class_239;
import net.minecraft.class_2415;
import net.minecraft.class_243;
import net.minecraft.class_2470;
import net.minecraft.class_2561;
import net.minecraft.class_2680;
import net.minecraft.class_2769;
import net.minecraft.class_2902;
import net.minecraft.class_2960;
import net.minecraft.class_310;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3965;
import net.minecraft.class_3966;
import net.minecraft.class_5321;
import net.minecraft.class_634;
import net.minecraft.class_638;
import net.minecraft.class_642;
import net.minecraft.class_6880;
import net.minecraft.class_746;
import net.minecraft.class_7923;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;

public final class BridgeActions {
    private static final int MAX_SCAN_BLOCKS = 125_000;
    private static final int MAX_EDIT_BLOCKS = 500_000;
    private static final int MAX_HISTORY = 50;

    private static final Map<String, Deque<EditBatch>> UNDO_STACKS = new ConcurrentHashMap<>();
    private static final Map<String, Deque<EditBatch>> REDO_STACKS = new ConcurrentHashMap<>();
    private static final ThreadLocal<UUID> ACTOR_UUID = new ThreadLocal<>();
    private static final ThreadLocal<String> TARGET_PLAYER_ARG = new ThreadLocal<>();

    public record ActorContext(UUID actorUuid, String targetPlayerArg) {
        public void apply() {
            if (actorUuid == null) {
                ACTOR_UUID.remove();
            } else {
                ACTOR_UUID.set(actorUuid);
            }
            if (targetPlayerArg == null) {
                TARGET_PLAYER_ARG.remove();
            } else {
                TARGET_PLAYER_ARG.set(targetPlayerArg);
            }
        }
    }

    public static ActorContext captureActorContext() {
        return new ActorContext(ACTOR_UUID.get(), TARGET_PLAYER_ARG.get());
    }

    private BridgeActions() {
    }

    public static boolean isPrivilegedAction(String action) {
        String key = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        return switch (key) {
            case "set_blocks", "set", "fill_blocks", "fill", "build_shape", "shape",
                    "clone_blocks", "clone", "undo", "redo", "command", "cmd", "tp", "teleport" -> true;
            default -> false;
        };
    }

    public static JsonObject dispatch(String action, JsonObject params) throws Exception {
        return dispatchInternal(action, params, true, false, null);
    }

    public static JsonObject dispatchAsActor(String action, JsonObject params, UUID actorUuid) throws Exception {
        return dispatchInternal(action, params, false, true, actorUuid);
    }

    public static JsonObject dispatchFromRemoteHttp(String action, JsonObject params) throws Exception {
        return dispatchInternal(action, params, false, true, null);
    }

    private static JsonObject dispatchInternal(String action, JsonObject params,
                                               boolean allowTunnel, boolean fromRemoteContext, UUID actorUuid) throws Exception {
        String key = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        JsonObject args = params != null ? params : new JsonObject();

        // If running on a guest client connected to a host with mcaibridge (over port 25565),
        // transparently forward world-modifying / command / server read actions to the host!
        if (allowTunnel && McAiBridgeServer.getActiveServer() == null && BridgeClientNetworking.isHostTunnelAvailable()) {
            boolean forwardable = isPrivilegedAction(key)
                    || "world".equals(key) || "scan_blocks".equals(key) || "scan".equals(key) || "entities".equals(key);
            if (forwardable) {
                long timeoutMs = McAiBridgeServer.getConfig().rpcTimeoutMs;
                if (isPrivilegedAction(key)) {
                    return BridgeClientNetworking.invokeRemote(key, args, timeoutMs);
                }
                try {
                    return BridgeClientNetworking.invokeRemote(key, args, timeoutMs);
                } catch (Exception readErr) {
                    // Fall back to local ClientWorld read if host disabled guest read tunnel
                }
            }
        }

        ActorContext prev = captureActorContext();
        new ActorContext(actorUuid, getString(args, "player", null)).apply();
        try {
            return switch (key) {
                case "status" -> actionStatus(fromRemoteContext);
                case "player" -> actionPlayer(args, fromRemoteContext);
                case "world" -> actionWorld(args);
                case "scan_blocks", "scan" -> actionScanBlocks(args);
                case "search_blocks", "search" -> actionSearchBlocks(args);
                case "entities" -> actionEntities(args);
                case "set_blocks", "set" -> actionSetBlocks(args);
                case "fill_blocks", "fill" -> actionFillBlocks(args);
                case "build_shape", "shape" -> actionBuildShape(args);
                case "clone_blocks", "clone" -> actionCloneBlocks(args);
                case "undo" -> actionUndo(args);
                case "redo" -> actionRedo(args);
                case "command", "cmd" -> actionCommand(args);
                case "tp", "teleport" -> actionTeleport(args);
                default -> throw new IllegalArgumentException("Unknown action: " + action);
            };
        } finally {
            prev.apply();
        }
    }

    // -------------------------------------------------------------------------
    // Status & Telemetry
    // -------------------------------------------------------------------------

    public static JsonObject actionStatus() throws Exception {
        return actionStatus(false);
    }

    public static JsonObject actionStatus(boolean fromRemoteContext) throws Exception {
        MinecraftServer activeSrv = McAiBridgeServer.getActiveServer();
        if (fromRemoteContext && activeSrv != null) {
            return McAiBridgeServer.runOnServer(srv -> {
                JsonObject out = new JsonObject();
                out.addProperty("bridgeVersion", "1.0.0");
                out.addProperty("mcVersion", srv.method_3827());
                out.addProperty("inWorld", true);
                out.addProperty("hasIntegratedServer", true);
                out.addProperty("remoteAccess", true);
                if (srv.method_27728() != null) {
                    out.addProperty("worldName", srv.method_27728().method_150());
                }
                if (srv.method_3760() != null) {
                    List<class_3222> players = srv.method_3760().method_14571();
                    out.addProperty("playerCount", players.size());
                    JsonArray names = new JsonArray();
                    for (class_3222 p : players) {
                        names.add(p.method_5477().getString());
                    }
                    out.add("players", names);
                }
                return out;
            });
        }

        return McAiBridgeServer.runOnClient(() -> {
            class_310 mc = class_310.method_1551();
            class_746 player = mc.field_1724;
            class_638 world = mc.field_1687;
            class_1132 integratedServer = mc.method_1576();

            JsonObject out = new JsonObject();
            out.addProperty("bridgeVersion", "1.0.0");
            out.addProperty("mcVersion", "1.20.4");
            out.addProperty("inWorld", player != null && world != null);
            out.addProperty("singleplayer", mc.method_1542());
            out.addProperty("hasIntegratedServer", integratedServer != null);
            out.addProperty("multiplayerTunnelAvailable", BridgeClientNetworking.isHostTunnelAvailable());
            out.addProperty("paused", mc.method_1493());
            out.addProperty("undoDepth", getUndoStack().size());
            out.addProperty("redoDepth", getRedoStack().size());
            if (!fromRemoteContext) {
                BridgeConfig cfg = McAiBridgeServer.getConfig();
                out.addProperty("remoteHttpEnabled", cfg.enableRemoteHttpViaModSync);
                out.addProperty("remoteHttpToken", cfg.remoteHttpToken);
            }

            if (integratedServer != null) {
                out.addProperty("mcVersion", integratedServer.method_3827());
                if (integratedServer.method_27728() != null) {
                    out.addProperty("worldName", integratedServer.method_27728().method_150());
                }
                if (integratedServer.method_3760() != null) {
                    List<class_3222> players = integratedServer.method_3760().method_14571();
                    out.addProperty("playerCount", players.size());
                    JsonArray names = new JsonArray();
                    for (class_3222 p : players) {
                        names.add(p.method_5477().getString());
                    }
                    out.add("players", names);
                }
            } else {
                class_642 serverInfo = mc.method_1558();
                if (serverInfo != null) {
                    out.addProperty("remoteServerName", serverInfo.field_3752);
                    out.addProperty("remoteServerAddress", serverInfo.field_3761);
                }
            }

            if (player != null) {
                out.addProperty("playerName", player.method_5477().getString());
                out.addProperty("hasOp", player.method_5687(2));
                out.addProperty("dimension", dimensionId(world));
                out.add("pos", vec3Json(player.method_23317(), player.method_23318(), player.method_23321()));
            }
            return out;
        });
    }

    public static JsonObject actionPlayer() throws Exception {
        return actionPlayer(new JsonObject(), false);
    }

    public static JsonObject actionPlayer(JsonObject args, boolean fromRemoteContext) throws Exception {
        if (fromRemoteContext || (args != null && args.has("player"))) {
            MinecraftServer activeSrv = McAiBridgeServer.getActiveServer();
            if (activeSrv != null) {
                return McAiBridgeServer.runOnServer(srv -> {
                    class_3222 sp = resolvePrimaryServerPlayer(srv);
                    if (sp == null) {
                        throw new IllegalStateException("Target player is not online on host server.");
                    }
                    return serializeServerPlayerTelemetry(sp);
                });
            }
        }
        return McAiBridgeServer.runOnClient(() -> {
            class_310 mc = class_310.method_1551();
            class_746 player = mc.field_1724;
            class_638 world = mc.field_1687;
            if (player == null || world == null) {
                throw new IllegalStateException("No active world or player loaded.");
            }
            return serializePlayerTelemetry(mc, player, world);
        });
    }

    /**
     * Used by background telemetry writer; returns null cleanly if not in a world.
     */
    public static JsonObject tryReadLiveSnapshotOnClient() {
        try {
            return McAiBridgeServer.runOnClient(() -> {
                class_310 mc = class_310.method_1551();
                class_1132 server = mc.method_1576();
                class_746 player = mc.field_1724;
                class_638 world = mc.field_1687;

                JsonObject snap = new JsonObject();
                snap.addProperty("timestampMs", System.currentTimeMillis());
                snap.addProperty("inWorld", player != null && world != null);
                snap.addProperty("singleplayer", mc.method_1542());
                snap.addProperty("paused", mc.method_1493());
                snap.addProperty("hasIntegratedServer", server != null);
                if (server != null && server.method_27728() != null) {
                    snap.addProperty("worldName", server.method_27728().method_150());
                }
                if (player != null && world != null) {
                    snap.add("player", serializePlayerTelemetry(mc, player, world));
                    snap.add("world", serializeWorldInfo(world, server != null && server.method_27728() != null
                            ? server.method_27728().method_150() : null));
                }
                return snap;
            });
        } catch (Exception e) {
            return null;
        }
    }

    private static JsonObject serializePlayerTelemetry(class_310 mc, class_746 player, class_638 world) {
        JsonObject out = new JsonObject();
        out.addProperty("name", player.method_5477().getString());
        out.addProperty("uuid", player.method_5845());
        out.addProperty("dimension", dimensionId(world));

        class_2338 bp = player.method_24515();
        out.add("pos", vec3Json(player.method_23317(), player.method_23318(), player.method_23321()));
        out.add("blockPos", blockPosJson(bp));

        class_243 vel = player.method_18798();
        out.add("velocity", vec3Json(vel.field_1352, vel.field_1351, vel.field_1350));

        float yaw = player.method_36454();
        float pitch = player.method_36455();
        out.addProperty("yaw", yaw);
        out.addProperty("pitch", pitch);
        out.addProperty("facing", player.method_5735().method_15434());
        out.addProperty("onGround", player.method_24828());
        out.addProperty("sneaking", player.method_5715());
        out.addProperty("sprinting", player.method_5624());
        out.addProperty("health", player.method_6032());
        out.addProperty("maxHealth", player.method_6063());
        out.addProperty("experienceLevel", player.field_7520);

        class_1702 hunger = player.method_7344();
        if (hunger != null) {
            out.addProperty("foodLevel", hunger.method_7586());
            out.addProperty("saturation", hunger.method_7589());
        }

        if (mc.field_1761 != null && mc.field_1761.method_2920() != null) {
            out.addProperty("gameMode", mc.field_1761.method_2920().method_15434());
        }

        class_1656 ab = player.method_31549();
        if (ab != null) {
            JsonObject abJson = new JsonObject();
            abJson.addProperty("invulnerable", ab.field_7480);
            abJson.addProperty("flying", ab.field_7479);
            abJson.addProperty("allowFlying", ab.field_7478);
            abJson.addProperty("creativeMode", ab.field_7477);
            abJson.addProperty("mayBuild", ab.field_7476);
            abJson.addProperty("flySpeed", ab.method_7252());
            abJson.addProperty("walkSpeed", ab.method_7253());
            out.add("abilities", abJson);
        }

        // Biome & ground block
        class_6880<class_1959> biomeEntry = world.method_23753(bp);
        if (biomeEntry != null) {
            Optional<class_5321<class_1959>> biomeKey = biomeEntry.method_40230();
            if (biomeKey.isPresent()) {
                out.addProperty("biome", biomeKey.get().method_29177().toString());
            }
        }
        out.addProperty("standingOnBlock", formatBlockState(world.method_8320(bp.method_10074())));
        out.addProperty("feetBlock", formatBlockState(world.method_8320(bp)));

        // Main hand, off hand & hotbar
        class_1661 inv = player.method_31548();
        out.addProperty("selectedSlot", inv != null ? inv.field_7545 : 0);
        out.add("mainHand", serializeItemStack(player.method_6047()));
        out.add("offHand", serializeItemStack(player.method_6079()));
        JsonArray hotbar = new JsonArray();
        if (inv != null) {
            for (int slot = 0; slot < 9; slot++) {
                JsonObject slotJson = serializeItemStack(inv.method_5438(slot));
                if (slotJson == null) {
                    slotJson = new JsonObject();
                    slotJson.addProperty("empty", true);
                }
                slotJson.addProperty("slot", slot);
                hotbar.add(slotJson);
            }
        }
        out.add("hotbar", hotbar);

        // Crosshair (standard reach) and 256-block long raycast
        out.add("crosshairTarget", serializeHitResult(mc.field_1765, world));
        class_239 longHit = player.method_5745(256.0d, 1.0f, true);
        out.add("longRaycast", serializeHitResult(longHit, world));
        return out;
    }

    private static JsonObject serializeServerPlayerTelemetry(class_3222 player) {
        JsonObject out = new JsonObject();
        class_1937 world = player.method_37908();
        out.addProperty("name", player.method_5477().getString());
        out.addProperty("uuid", player.method_5845());
        out.addProperty("dimension", dimensionId(world));
        out.addProperty("hasOp", player.method_5687(2));

        class_2338 bp = player.method_24515();
        out.add("pos", vec3Json(player.method_23317(), player.method_23318(), player.method_23321()));
        out.add("blockPos", blockPosJson(bp));

        out.addProperty("yaw", player.method_36454());
        out.addProperty("pitch", player.method_36455());
        out.addProperty("facing", player.method_5735().method_15434());
        out.addProperty("onGround", player.method_24828());
        out.addProperty("sneaking", player.method_5715());
        out.addProperty("sprinting", player.method_5624());
        out.addProperty("health", player.method_6032());
        out.addProperty("maxHealth", player.method_6063());
        out.addProperty("experienceLevel", player.field_7520);

        class_1702 hunger = player.method_7344();
        if (hunger != null) {
            out.addProperty("foodLevel", hunger.method_7586());
            out.addProperty("saturation", hunger.method_7589());
        }
        if (player.field_13974 != null && player.field_13974.method_14257() != null) {
            out.addProperty("gameMode", player.field_13974.method_14257().method_15434());
        }
        if (world != null) {
            out.addProperty("standingOnBlock", formatBlockState(world.method_8320(bp.method_10074())));
            out.addProperty("feetBlock", formatBlockState(world.method_8320(bp)));
        }
        class_1661 inv = player.method_31548();
        out.addProperty("selectedSlot", inv != null ? inv.field_7545 : 0);
        out.add("mainHand", serializeItemStack(player.method_6047()));
        out.add("offHand", serializeItemStack(player.method_6079()));
        return out;
    }

    public static JsonObject actionWorld(JsonObject args) throws Exception {
        return runWorldRead(args.has("dimension") ? getString(args, "dimension", null) : null, (world, worldName) ->
                serializeWorldInfo(world, worldName));
    }

    private static JsonObject serializeWorldInfo(class_1937 world, String worldName) {
        JsonObject out = new JsonObject();
        out.addProperty("dimension", dimensionId(world));
        if (worldName != null) {
            out.addProperty("worldName", worldName);
        }
        long timeOfDay = world.method_8532();
        out.addProperty("time", world.method_8510());
        out.addProperty("timeOfDay", timeOfDay);
        out.addProperty("day", timeOfDay / 24000L);
        out.addProperty("tickOfDay", timeOfDay % 24000L);
        out.addProperty("raining", world.method_8419());
        out.addProperty("thundering", world.method_8546());
        out.addProperty("difficulty", world.method_8407().method_15434());
        out.addProperty("bottomY", world.method_31607());
        out.addProperty("topY", world.method_31600());
        return out;
    }

    // -------------------------------------------------------------------------
    // World Reading: scan_blocks, search_blocks, entities
    // -------------------------------------------------------------------------

    public static JsonObject actionScanBlocks(JsonObject args) throws Exception {
        String dim = getString(args, "dimension", null);
        String mode = getString(args, "mode", "both").toLowerCase(Locale.ROOT);
        boolean includeAir = getBoolean(args, "includeAir", false);
        int maxReturnedBlocks = clamp(getInt(args, "limit", 8000), 1, MAX_SCAN_BLOCKS);

        return runWorldRead(dim, (world, worldName) -> {
            class_310 mc = class_310.method_1551();
            class_1297 player = resolveDefaultPlayer(world, mc);

            int cx = player != null ? player.method_31477() : 0;
            int cy = player != null ? player.method_31478() : 64;
            int cz = player != null ? player.method_31479() : 0;

            int minX, maxX, minY, maxY, minZ, maxZ;
            if (args.has("from") && args.has("to")) {
                int[] a = parseVec3i(args.get("from"));
                int[] b = parseVec3i(args.get("to"));
                minX = Math.min(a[0], b[0]);
                maxX = Math.max(a[0], b[0]);
                minY = Math.min(a[1], b[1]);
                maxY = Math.max(a[1], b[1]);
                minZ = Math.min(a[2], b[2]);
                maxZ = Math.max(a[2], b[2]);
            } else if (args.has("x1") && args.has("x2")) {
                int x1 = getInt(args, "x1", cx);
                int y1 = getInt(args, "y1", cy);
                int z1 = getInt(args, "z1", cz);
                int x2 = getInt(args, "x2", cx);
                int y2 = getInt(args, "y2", cy);
                int z2 = getInt(args, "z2", cz);
                minX = Math.min(x1, x2);
                maxX = Math.max(x1, x2);
                minY = Math.min(y1, y2);
                maxY = Math.max(y1, y2);
                minZ = Math.min(z1, z2);
                maxZ = Math.max(z1, z2);
            } else {
                cx = getInt(args, "x", cx);
                cy = getInt(args, "y", cy);
                cz = getInt(args, "z", cz);
                int radius = clamp(getInt(args, "radius", 8), 0, 32);
                int height = clamp(getInt(args, "height", Math.min(radius, 8)), 0, 64);
                minX = cx - radius;
                maxX = cx + radius;
                minY = cy - height;
                maxY = cy + height;
                minZ = cz - radius;
                maxZ = cz + radius;
            }

            minY = Math.max(world.method_31607(), minY);
            maxY = Math.min(world.method_31600() - 1, maxY);

            long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
            if (volume > MAX_SCAN_BLOCKS) {
                throw new IllegalArgumentException("Scan volume " + volume + " exceeds max " + MAX_SCAN_BLOCKS);
            }

            Map<String, Integer> counts = new LinkedHashMap<>();
            JsonArray blocksArr = new JsonArray();
            boolean wantBlocks = "both".equals(mode) || "blocks".equals(mode);
            boolean wantHeightmap = "both".equals(mode) || "heightmap".equals(mode);
            int nonAirTotal = 0;

            class_2338.class_2339 cursor = new class_2338.class_2339();
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    for (int x = minX; x <= maxX; x++) {
                        cursor.method_10103(x, y, z);
                        class_2680 state = world.method_8320(cursor);
                        boolean isAir = state.method_26215();
                        String blockStr = isAir ? "minecraft:air" : formatBlockState(state);
                        if (!isAir || includeAir) {
                            counts.merge(blockIdOf(state), 1, Integer::sum);
                            if (!isAir) nonAirTotal++;
                            if (wantBlocks && blocksArr.size() < maxReturnedBlocks) {
                                JsonObject b = new JsonObject();
                                b.addProperty("x", x);
                                b.addProperty("y", y);
                                b.addProperty("z", z);
                                b.addProperty("block", blockStr);
                                blocksArr.add(b);
                            }
                        }
                    }
                }
            }

            JsonArray heightmap = new JsonArray();
            if (wantHeightmap) {
                for (int z = minZ; z <= maxZ; z++) {
                    for (int x = minX; x <= maxX; x++) {
                        int surfaceAbove = world.method_8624(class_2902.class_2903.field_13202, x, z);
                        int topY = surfaceAbove - 1;
                        cursor.method_10103(x, topY, z);
                        String topBlock = topY >= world.method_31607()
                                ? blockIdOf(world.method_8320(cursor))
                                : "minecraft:air";
                        JsonObject col = new JsonObject();
                        col.addProperty("x", x);
                        col.addProperty("z", z);
                        col.addProperty("topY", topY);
                        col.addProperty("topBlock", topBlock);
                        heightmap.add(col);
                    }
                }
            }

            JsonObject out = new JsonObject();
            out.addProperty("dimension", dimensionId(world));
            out.add("center", blockPosJson(new class_2338(cx, cy, cz)));
            out.addProperty("minX", minX);
            out.addProperty("minY", minY);
            out.addProperty("minZ", minZ);
            out.addProperty("maxX", maxX);
            out.addProperty("maxY", maxY);
            out.addProperty("maxZ", maxZ);
            out.addProperty("volume", volume);
            out.addProperty("nonAirCount", nonAirTotal);

            JsonObject countsJson = new JsonObject();
            counts.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .forEach(e -> countsJson.addProperty(e.getKey(), e.getValue()));
            out.add("counts", countsJson);

            if (wantBlocks) {
                out.addProperty("blocksTruncated", nonAirTotal > maxReturnedBlocks && !includeAir);
                out.add("blocks", blocksArr);
            }
            if (wantHeightmap) {
                out.add("heightmap", heightmap);
            }
            return out;
        });
    }

    public static JsonObject actionSearchBlocks(JsonObject args) {
        String q = getString(args, "q", "").trim().toLowerCase(Locale.ROOT);
        String ns = getString(args, "namespace", "").trim().toLowerCase(Locale.ROOT);
        int limit = clamp(getInt(args, "limit", 50), 1, 500);
        boolean includeProperties = getBoolean(args, "properties", true);

        Set<class_2960> ids = class_7923.field_41175.method_10235();
        List<class_2960> matched = new ArrayList<>();
        int totalMatching = 0;

        for (class_2960 id : ids) {
            if (!ns.isEmpty() && !id.method_12836().toLowerCase(Locale.ROOT).equals(ns)) {
                continue;
            }
            class_2248 block = class_7923.field_41175.method_10223(id);
            String fullId = id.toString().toLowerCase(Locale.ROOT);
            String displayName = block != null ? block.method_9518().getString() : "";
            if (q.isEmpty() || fullId.contains(q) || displayName.toLowerCase(Locale.ROOT).contains(q)) {
                totalMatching++;
                matched.add(id);
            }
        }

        matched.sort(Comparator.comparing(class_2960::toString));
        JsonArray results = new JsonArray();
        for (int i = 0; i < Math.min(limit, matched.size()); i++) {
            class_2960 id = matched.get(i);
            class_2248 block = class_7923.field_41175.method_10223(id);
            JsonObject item = new JsonObject();
            item.addProperty("id", id.toString());
            item.addProperty("namespace", id.method_12836());
            item.addProperty("path", id.method_12832());
            item.addProperty("name", block.method_9518().getString());
            item.addProperty("defaultState", formatBlockState(block.method_9564()));
            if (includeProperties && results.size() < 60) {
                JsonObject props = new JsonObject();
                for (class_2769<?> prop : block.method_9595().method_11659()) {
                    JsonArray vals = new JsonArray();
                    for (Object v : prop.method_11898()) {
                        vals.add(propertyValueName(prop, v));
                    }
                    props.add(prop.method_11899(), vals);
                }
                item.add("properties", props);
            }
            results.add(item);
        }

        JsonObject out = new JsonObject();
        out.addProperty("query", q);
        out.addProperty("totalRegisteredBlocks", ids.size());
        out.addProperty("totalMatched", totalMatching);
        out.addProperty("returned", results.size());
        out.add("results", results);
        return out;
    }

    public static JsonObject actionEntities(JsonObject args) throws Exception {
        String dim = getString(args, "dimension", null);
        double radius = Math.max(1.0d, Math.min(256.0d, getDouble(args, "radius", 32.0d)));
        String typeFilter = getString(args, "type", "").trim().toLowerCase(Locale.ROOT);
        int limit = clamp(getInt(args, "limit", 100), 1, 1000);

        return runWorldRead(dim, (world, worldName) -> {
            class_310 mc = class_310.method_1551();
            class_1297 player = resolveDefaultPlayer(world, mc);
            double cx = args.has("x") ? getDouble(args, "x", 0) : (player != null ? player.method_23317() : 0);
            double cy = args.has("y") ? getDouble(args, "y", 64) : (player != null ? player.method_23318() : 64);
            double cz = args.has("z") ? getDouble(args, "z", 0) : (player != null ? player.method_23321() : 0);

            class_238 box = new class_238(cx - radius, cy - radius, cz - radius, cx + radius, cy + radius, cz + radius);
            List<class_1297> found = world.method_8333(null, box, e -> true);
            found.sort(Comparator.comparingDouble(e -> {
                double dx = e.method_23317() - cx;
                double dy = e.method_23318() - cy;
                double dz = e.method_23321() - cz;
                return dx * dx + dy * dy + dz * dz;
            }));

            JsonArray arr = new JsonArray();
            for (class_1297 e : found) {
                class_2960 typeId = class_7923.field_41177.method_10221(e.method_5864());
                String typeStr = typeId != null ? typeId.toString() : "unknown";
                if (!typeFilter.isEmpty() && !typeStr.toLowerCase(Locale.ROOT).contains(typeFilter)) {
                    continue;
                }
                JsonObject eo = new JsonObject();
                eo.addProperty("type", typeStr);
                eo.addProperty("name", e.method_5477().getString());
                if (e.method_5797() != null) {
                    eo.addProperty("customName", e.method_5797().getString());
                }
                eo.addProperty("uuid", e.method_5845());
                eo.add("pos", vec3Json(e.method_23317(), e.method_23318(), e.method_23321()));
                double dist = Math.sqrt(
                        Math.pow(e.method_23317() - cx, 2)
                                + Math.pow(e.method_23318() - cy, 2)
                                + Math.pow(e.method_23321() - cz, 2)
                );
                eo.addProperty("distance", Math.round(dist * 100.0d) / 100.0d);
                eo.addProperty("yaw", e.method_36454());
                eo.addProperty("pitch", e.method_36455());
                if (e instanceof class_1309 living) {
                    eo.addProperty("health", living.method_6032());
                }
                arr.add(eo);
                if (arr.size() >= limit) break;
            }

            JsonObject out = new JsonObject();
            out.addProperty("dimension", dimensionId(world));
            out.add("center", vec3Json(cx, cy, cz));
            out.addProperty("radius", radius);
            out.addProperty("count", arr.size());
            out.add("entities", arr);
            return out;
        });
    }

    // -------------------------------------------------------------------------
    // World Editing (Integrated Server Thread + Undo / Redo)
    // -------------------------------------------------------------------------

    public static JsonObject actionSetBlocks(JsonObject args) throws Exception {
        String dim = getString(args, "dimension", null);
        int flags = getInt(args, "flags", 2);
        List<BlockEditSpec> edits = new ArrayList<>();

        if (args.has("blocks") && args.get("blocks").isJsonArray()) {
            for (JsonElement el : args.getAsJsonArray("blocks")) {
                JsonObject item = el.getAsJsonObject();
                int x = getInt(item, "x", 0);
                int y = getInt(item, "y", 64);
                int z = getInt(item, "z", 0);
                String blockStr = getString(item, "block", "minecraft:stone");
                edits.add(new BlockEditSpec(x, y, z, parseBlockState(blockStr)));
            }
        } else if (args.has("x") && args.has("y") && args.has("z")) {
            int x = getInt(args, "x", 0);
            int y = getInt(args, "y", 64);
            int z = getInt(args, "z", 0);
            String blockStr = getString(args, "block", "minecraft:stone");
            edits.add(new BlockEditSpec(x, y, z, parseBlockState(blockStr)));
        } else {
            throw new IllegalArgumentException("set_blocks requires either 'blocks' array or 'x','y','z','block'.");
        }

        if (edits.size() > MAX_EDIT_BLOCKS) {
            throw new IllegalArgumentException("Edit count " + edits.size() + " exceeds max " + MAX_EDIT_BLOCKS);
        }

        return McAiBridgeServer.runOnServer(server -> {
            class_3218 world = resolveServerWorld(server, dim);
            return applyEditsAndRecord(world, edits, flags, "set_blocks(" + edits.size() + ")");
        });
    }

    public static JsonObject actionFillBlocks(JsonObject args) throws Exception {
        String dim = getString(args, "dimension", null);
        String mode = getString(args, "mode", "solid").toLowerCase(Locale.ROOT);
        int flags = getInt(args, "flags", 2);
        class_2680 targetState = parseBlockState(getString(args, "block", "minecraft:stone"));
        String filterStr = getString(args, "filter", "");
        class_2248 filterBlock = filterStr.isEmpty() ? null : parseBlockState(filterStr).method_26204();

        int[] box = parseBoxBounds(args);
        int minX = box[0], minY = box[1], minZ = box[2];
        int maxX = box[3], maxY = box[4], maxZ = box[5];

        return McAiBridgeServer.runOnServer(server -> {
            class_3218 world = resolveServerWorld(server, dim);
            int clampedMinY = Math.max(world.method_31607(), minY);
            int clampedMaxY = Math.min(world.method_31600() - 1, maxY);

            long volume = (long) (maxX - minX + 1) * (clampedMaxY - clampedMinY + 1) * (maxZ - minZ + 1);
            if (volume > MAX_EDIT_BLOCKS) {
                throw new IllegalArgumentException("Fill volume " + volume + " exceeds max " + MAX_EDIT_BLOCKS);
            }

            List<BlockChange> changes = new ArrayList<>();
            class_2338.class_2339 cursor = new class_2338.class_2339();
            int changed = 0;

            for (int y = clampedMinY; y <= clampedMaxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    for (int x = minX; x <= maxX; x++) {
                        boolean onXEdge = (x == minX || x == maxX);
                        boolean onYEdge = (y == clampedMinY || y == clampedMaxY);
                        boolean onZEdge = (z == minZ || z == maxZ);

                        boolean place = switch (mode) {
                            case "hollow" -> onXEdge || onYEdge || onZEdge;
                            case "walls" -> onXEdge || onZEdge;
                            case "outline" -> (onXEdge ? 1 : 0) + (onYEdge ? 1 : 0) + (onZEdge ? 1 : 0) >= 2;
                            case "replace", "solid" -> true;
                            default -> throw new IllegalArgumentException("Unknown fill mode: " + mode);
                        };
                        if (!place) {
                            if ("hollow".equals(mode)) {
                                // Clear interior only when caller explicitly requests air fill via separate call; standard fill hollow replaces shell & leaves/sets? Wait: clear interior with air in hollow box makes rooms immediately!
                                cursor.method_10103(x, y, z);
                                class_2680 before = world.method_8320(cursor);
                                class_2680 air = class_7923.field_41175.method_10223(class_2960.method_12829("minecraft:air")).method_9564();
                                if (!before.equals(air)) {
                                    world.method_8652(cursor, air, flags);
                                    changes.add(new BlockChange(x, y, z, before, air));
                                    changed++;
                                }
                            }
                            continue;
                        }

                        cursor.method_10103(x, y, z);
                        class_2680 before = world.method_8320(cursor);
                        if (filterBlock != null && !before.method_26204().equals(filterBlock)) {
                            continue;
                        }
                        if (before.equals(targetState)) {
                            continue;
                        }
                        world.method_8652(cursor, targetState, flags);
                        changes.add(new BlockChange(x, y, z, before, targetState));
                        changed++;
                    }
                }
            }

            if (!changes.isEmpty()) {
                pushUndo(new EditBatch("fill_" + mode + "(" + changed + ")", dimensionId(world), changes));
            }
            JsonObject out = new JsonObject();
            out.addProperty("dimension", dimensionId(world));
            out.addProperty("mode", mode);
            out.addProperty("targetBlock", formatBlockState(targetState));
            out.addProperty("volume", volume);
            out.addProperty("changed", changed);
            out.addProperty("undoDepth", getUndoStack().size());
            return out;
        });
    }

    public static JsonObject actionBuildShape(JsonObject args) throws Exception {
        String dim = getString(args, "dimension", null);
        String shape = getString(args, "shape", "sphere").toLowerCase(Locale.ROOT);
        boolean hollow = getBoolean(args, "hollow", false);
        int flags = getInt(args, "flags", 2);
        class_2680 targetState = parseBlockState(getString(args, "block", "minecraft:stone"));
        int radius = clamp(getInt(args, "radius", 5), 1, 64);
        int height = clamp(getInt(args, "height", radius * 2), 1, 128);

        return McAiBridgeServer.runOnServer(server -> {
            class_3218 world = resolveServerWorld(server, dim);
            class_3222 player = resolvePrimaryServerPlayer(server);

            int cx = args.has("cx") ? getInt(args, "cx", 0)
                    : (args.has("x") ? getInt(args, "x", 0) : (player != null ? player.method_31477() : 0));
            int cy = args.has("cy") ? getInt(args, "cy", 64)
                    : (args.has("y") ? getInt(args, "y", 64) : (player != null ? player.method_31478() : 64));
            int cz = args.has("cz") ? getInt(args, "cz", 0)
                    : (args.has("z") ? getInt(args, "z", 0) : (player != null ? player.method_31479() : 0));

            List<BlockEditSpec> edits = new ArrayList<>();
            switch (shape) {
                case "sphere", "hollow_sphere", "dome" -> {
                    boolean isHollow = hollow || "hollow_sphere".equals(shape);
                    boolean dome = "dome".equals(shape);
                    int minDy = dome ? 0 : -radius;
                    double rSq = (radius + 0.5d) * (radius + 0.5d);
                    double innerSq = Math.max(0.0d, (radius - 0.8d) * (radius - 0.8d));
                    for (int dy = minDy; dy <= radius; dy++) {
                        for (int dz = -radius; dz <= radius; dz++) {
                            for (int dx = -radius; dx <= radius; dx++) {
                                double dSq = dx * dx + dy * dy + dz * dz;
                                if (dSq <= rSq && (!isHollow || dSq >= innerSq || (dome && dy == 0))) {
                                    edits.add(new BlockEditSpec(cx + dx, cy + dy, cz + dz, targetState));
                                }
                            }
                        }
                    }
                }
                case "cylinder" -> {
                    double rSq = (radius + 0.5d) * (radius + 0.5d);
                    double innerSq = Math.max(0.0d, (radius - 0.8d) * (radius - 0.8d));
                    for (int dy = 0; dy < height; dy++) {
                        for (int dz = -radius; dz <= radius; dz++) {
                            for (int dx = -radius; dx <= radius; dx++) {
                                double dSq = dx * dx + dz * dz;
                                if (dSq <= rSq && (!hollow || dSq >= innerSq)) {
                                    edits.add(new BlockEditSpec(cx + dx, cy + dy, cz + dz, targetState));
                                }
                            }
                        }
                    }
                }
                case "pyramid" -> {
                    for (int dy = 0; dy < height; dy++) {
                        int span = Math.max(0, (int) Math.round(radius * (1.0d - (double) dy / height)));
                        for (int dz = -span; dz <= span; dz++) {
                            for (int dx = -span; dx <= span; dx++) {
                                if (!hollow || dy == 0 || Math.abs(dx) == span || Math.abs(dz) == span) {
                                    edits.add(new BlockEditSpec(cx + dx, cy + dy, cz + dz, targetState));
                                }
                            }
                        }
                    }
                }
                case "line" -> {
                    int[] a = args.has("from") ? parseVec3i(args.get("from"))
                            : new int[]{getInt(args, "x1", cx), getInt(args, "y1", cy), getInt(args, "z1", cz)};
                    int[] b = args.has("to") ? parseVec3i(args.get("to"))
                            : new int[]{getInt(args, "x2", cx), getInt(args, "y2", cy), getInt(args, "z2", cz)};
                    int dx = b[0] - a[0], dy = b[1] - a[1], dz = b[2] - a[2];
                    int steps = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)));
                    if (steps == 0) {
                        edits.add(new BlockEditSpec(a[0], a[1], a[2], targetState));
                    } else {
                        for (int i = 0; i <= steps; i++) {
                            double t = (double) i / steps;
                            int px = (int) Math.round(a[0] + dx * t);
                            int py = (int) Math.round(a[1] + dy * t);
                            int pz = (int) Math.round(a[2] + dz * t);
                            edits.add(new BlockEditSpec(px, py, pz, targetState));
                        }
                    }
                }
                default -> throw new IllegalArgumentException("Unknown shape: " + shape);
            }

            if (edits.size() > MAX_EDIT_BLOCKS) {
                throw new IllegalArgumentException("Shape block count " + edits.size() + " exceeds max " + MAX_EDIT_BLOCKS);
            }
            return applyEditsAndRecord(world, edits, flags, "shape_" + shape + "(" + edits.size() + ")");
        });
    }

    public static JsonObject actionCloneBlocks(JsonObject args) throws Exception {
        String dim = getString(args, "dimension", null);
        int flags = getInt(args, "flags", 2);
        boolean includeAir = getBoolean(args, "includeAir", false);
        int rotateY = ((getInt(args, "rotateY", 0) % 360) + 360) % 360;
        String mirrorStr = getString(args, "mirror", "none").toLowerCase(Locale.ROOT);

        class_2470 rot = switch (rotateY) {
            case 0 -> class_2470.field_11467;
            case 90 -> class_2470.field_11463;
            case 180 -> class_2470.field_11464;
            case 270 -> class_2470.field_11465;
            default -> throw new IllegalArgumentException("rotateY must be 0, 90, 180, or 270.");
        };

        int[] box = parseBoxBounds(args);
        int minX = box[0], minY = box[1], minZ = box[2];
        int maxX = box[3], maxY = box[4], maxZ = box[5];

        int[] dest = args.has("dest") ? parseVec3i(args.get("dest"))
                : new int[]{getInt(args, "destX", minX), getInt(args, "destY", minY), getInt(args, "destZ", minZ)};

        return McAiBridgeServer.runOnServer(server -> {
            class_3218 world = resolveServerWorld(server, dim);
            int sizeX = maxX - minX + 1;
            int sizeY = maxY - minY + 1;
            int sizeZ = maxZ - minZ + 1;
            long volume = (long) sizeX * sizeY * sizeZ;
            if (volume > MAX_EDIT_BLOCKS) {
                throw new IllegalArgumentException("Clone volume " + volume + " exceeds max " + MAX_EDIT_BLOCKS);
            }

            List<BlockEditSpec> edits = new ArrayList<>();
            class_2338.class_2339 srcCursor = new class_2338.class_2339();
            for (int dy = 0; dy < sizeY; dy++) {
                for (int dz = 0; dz < sizeZ; dz++) {
                    for (int dx = 0; dx < sizeX; dx++) {
                        srcCursor.method_10103(minX + dx, minY + dy, minZ + dz);
                        class_2680 state = world.method_8320(srcCursor);
                        if (!includeAir && state.method_26215()) {
                            continue;
                        }

                        int mx = dx;
                        int mz = dz;
                        if ("x".equals(mirrorStr) || "front_back".equals(mirrorStr)) {
                            mx = (sizeX - 1) - mx;
                            state = state.method_26185(class_2415.field_11301);
                        } else if ("z".equals(mirrorStr) || "left_right".equals(mirrorStr)) {
                            mz = (sizeZ - 1) - mz;
                            state = state.method_26185(class_2415.field_11300);
                        }

                        int rx, rz;
                        switch (rotateY) {
                            case 90 -> {
                                rx = (sizeZ - 1) - mz;
                                rz = mx;
                            }
                            case 180 -> {
                                rx = (sizeX - 1) - mx;
                                rz = (sizeZ - 1) - mz;
                            }
                            case 270 -> {
                                rx = mz;
                                rz = (sizeX - 1) - mx;
                            }
                            default -> {
                                rx = mx;
                                rz = mz;
                            }
                        }
                        state = state.method_26186(rot);
                        edits.add(new BlockEditSpec(dest[0] + rx, dest[1] + dy, dest[2] + rz, state));
                    }
                }
            }
            return applyEditsAndRecord(world, edits, flags, "clone(" + edits.size() + ")");
        });
    }

    public static JsonObject actionUndo(JsonObject args) throws Exception {
        int steps = clamp(getInt(args, "steps", 1), 1, MAX_HISTORY);
        return McAiBridgeServer.runOnServer(server -> {
            int appliedBatches = 0;
            int restoredBlocks = 0;
            List<String> descriptions = new ArrayList<>();
            class_2338.class_2339 cursor = new class_2338.class_2339();

            Deque<EditBatch> undoStack = getUndoStack();
            Deque<EditBatch> redoStack = getRedoStack();
            for (int s = 0; s < steps && !undoStack.isEmpty(); s++) {
                EditBatch batch = undoStack.pop();
                class_3218 world = resolveServerWorld(server, batch.dimension);
                for (int i = batch.changes.size() - 1; i >= 0; i--) {
                    BlockChange ch = batch.changes.get(i);
                    cursor.method_10103(ch.x, ch.y, ch.z);
                    world.method_8652(cursor, ch.before, 2);
                    restoredBlocks++;
                }
                redoStack.push(batch);
                while (redoStack.size() > MAX_HISTORY) redoStack.removeLast();
                appliedBatches++;
                descriptions.add(batch.description);
            }

            JsonObject out = new JsonObject();
            out.addProperty("undoneBatches", appliedBatches);
            out.addProperty("restoredBlocks", restoredBlocks);
            out.addProperty("undoDepth", undoStack.size());
            out.addProperty("redoDepth", redoStack.size());
            JsonArray arr = new JsonArray();
            descriptions.forEach(arr::add);
            out.add("batches", arr);
            return out;
        });
    }

    public static JsonObject actionRedo(JsonObject args) throws Exception {
        int steps = clamp(getInt(args, "steps", 1), 1, MAX_HISTORY);
        return McAiBridgeServer.runOnServer(server -> {
            int appliedBatches = 0;
            int appliedBlocks = 0;
            List<String> descriptions = new ArrayList<>();
            class_2338.class_2339 cursor = new class_2338.class_2339();

            Deque<EditBatch> undoStack = getUndoStack();
            Deque<EditBatch> redoStack = getRedoStack();
            for (int s = 0; s < steps && !redoStack.isEmpty(); s++) {
                EditBatch batch = redoStack.pop();
                class_3218 world = resolveServerWorld(server, batch.dimension);
                for (BlockChange ch : batch.changes) {
                    cursor.method_10103(ch.x, ch.y, ch.z);
                    world.method_8652(cursor, ch.after, 2);
                    appliedBlocks++;
                }
                undoStack.push(batch);
                while (undoStack.size() > MAX_HISTORY) undoStack.removeLast();
                appliedBatches++;
                descriptions.add(batch.description);
            }

            JsonObject out = new JsonObject();
            out.addProperty("redoneBatches", appliedBatches);
            out.addProperty("appliedBlocks", appliedBlocks);
            out.addProperty("undoDepth", undoStack.size());
            out.addProperty("redoDepth", redoStack.size());
            JsonArray arr = new JsonArray();
            descriptions.forEach(arr::add);
            out.add("batches", arr);
            return out;
        });
    }

    // -------------------------------------------------------------------------
    // Command Execution & Teleport
    // -------------------------------------------------------------------------

    public static JsonObject actionCommand(JsonObject args) throws Exception {
        String raw = getString(args, "command", "").trim();
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("'command' must not be empty.");
        }
        String cmd = raw.startsWith("/") ? raw.substring(1) : raw;
        boolean asPlayer = getBoolean(args, "asPlayer", true);

        if (McAiBridgeServer.getActiveServer() != null) {
            return McAiBridgeServer.runOnServer(server -> {
                List<String> feedback = new ArrayList<>();
                class_2165 captureOutput = new class_2165() {
                    @Override
                    public void method_43496(class_2561 message) {
                        if (message != null) {
                            feedback.add(message.getString());
                        }
                    }

                    @Override
                    public boolean method_9200() {
                        return true;
                    }

                    @Override
                    public boolean method_9202() {
                        return true;
                    }

                    @Override
                    public boolean method_9201() {
                        return false;
                    }
                };

                class_3222 player = asPlayer ? resolvePrimaryServerPlayer(server) : null;
                class_2168 baseSource = player != null ? player.method_5671() : server.method_3739();
                class_2168 execSource = (ACTOR_UUID.get() != null && player != null)
                        ? baseSource.method_36321(captureOutput)
                        : baseSource.method_36321(captureOutput).method_9206(4);

                server.method_3734().method_44252(execSource, cmd);

                JsonObject out = new JsonObject();
                out.addProperty("command", cmd);
                out.addProperty("dispatchedVia", "integrated-server");
                JsonArray msgs = new JsonArray();
                feedback.forEach(msgs::add);
                out.add("output", msgs);
                return out;
            });
        }

        // Multiplayer fallback: send command packet as client player
        class_310 mc = class_310.method_1551();
        return McAiBridgeServer.runOnClient(() -> {
            class_746 player = mc.field_1724;
            if (player == null || player.field_3944 == null) {
                throw new IllegalStateException("No server or client connection available for command execution.");
            }
            class_634 netHandler = player.field_3944;
            netHandler.method_45730(cmd);
            JsonObject out = new JsonObject();
            out.addProperty("command", cmd);
            out.addProperty("dispatchedVia", "client-packet");
            out.add("output", new JsonArray());
            return out;
        });
    }

    public static JsonObject actionTeleport(JsonObject args) throws Exception {
        if (!args.has("x") || !args.has("y") || !args.has("z")) {
            throw new IllegalArgumentException("tp requires x, y, z coordinates.");
        }
        double x = getDouble(args, "x", 0);
        double y = getDouble(args, "y", 64);
        double z = getDouble(args, "z", 0);
        String dim = getString(args, "dimension", null);

        return McAiBridgeServer.runOnServer(server -> {
            class_3222 player = resolvePrimaryServerPlayer(server);
            if (player == null) {
                throw new IllegalStateException("No online server player found to teleport.");
            }
            class_3218 targetWorld = dim != null ? resolveServerWorld(server, dim) : player.method_51469();
            float yaw = args.has("yaw") ? (float) getDouble(args, "yaw", player.method_36454()) : player.method_36454();
            float pitch = args.has("pitch") ? (float) getDouble(args, "pitch", player.method_36455()) : player.method_36455();
            player.method_14251(targetWorld, x, y, z, yaw, pitch);

            JsonObject out = new JsonObject();
            out.addProperty("player", player.method_5477().getString());
            out.addProperty("dimension", dimensionId(targetWorld));
            out.add("pos", vec3Json(x, y, z));
            out.addProperty("yaw", yaw);
            out.addProperty("pitch", pitch);
            return out;
        });
    }

    // -------------------------------------------------------------------------
    // Shared Execution & Helpers
    // -------------------------------------------------------------------------

    @FunctionalInterface
    private interface WorldReader {
        JsonObject read(class_1937 world, String worldName) throws Exception;
    }

    private static JsonObject runWorldRead(String dim, WorldReader reader) throws Exception {
        class_310 mc = class_310.method_1551();
        MinecraftServer server = McAiBridgeServer.getActiveServer();
        if (server != null) {
            try {
                return McAiBridgeServer.runOnServer(srv -> {
                    class_3218 world = resolveServerWorld(srv, dim);
                    String name = srv.method_27728() != null ? srv.method_27728().method_150() : null;
                    return reader.read(world, name);
                });
            } catch (Exception serverErr) {
                // Fall back to ClientWorld read if client is loaded in same dimension or server paused/busy
                return McAiBridgeServer.runOnClient(() -> {
                    class_638 cw = mc.field_1687;
                    if (cw == null) {
                        throw serverErr;
                    }
                    if (dim != null && !dim.isEmpty() && !dimensionId(cw).equals(normalizeDim(dim))) {
                        throw serverErr;
                    }
                    return reader.read(cw, null);
                });
            }
        }
        return McAiBridgeServer.runOnClient(() -> {
            class_638 cw = mc.field_1687;
            if (cw == null) {
                throw new IllegalStateException("No active world loaded.");
            }
            if (dim != null && !dim.isEmpty() && !dimensionId(cw).equals(normalizeDim(dim))) {
                throw new IllegalArgumentException("Client-only connection cannot read unloaded dimension: " + dim);
            }
            return reader.read(cw, null);
        });
    }

    private static JsonObject applyEditsAndRecord(class_3218 world, List<BlockEditSpec> edits, int flags, String desc) {
        List<BlockChange> changes = new ArrayList<>(edits.size());
        class_2338.class_2339 cursor = new class_2338.class_2339();
        int minY = world.method_31607();
        int maxY = world.method_31600() - 1;
        int changed = 0;
        int skipped = 0;

        for (BlockEditSpec spec : edits) {
            if (spec.y < minY || spec.y > maxY) {
                skipped++;
                continue;
            }
            cursor.method_10103(spec.x, spec.y, spec.z);
            class_2680 before = world.method_8320(cursor);
            if (before.equals(spec.state)) {
                skipped++;
                continue;
            }
            world.method_8652(cursor, spec.state, flags);
            changes.add(new BlockChange(spec.x, spec.y, spec.z, before, spec.state));
            changed++;
        }

        if (!changes.isEmpty()) {
            pushUndo(new EditBatch(desc, dimensionId(world), changes));
        }

        JsonObject out = new JsonObject();
        out.addProperty("dimension", dimensionId(world));
        out.addProperty("requested", edits.size());
        out.addProperty("changed", changed);
        out.addProperty("skipped", skipped);
        out.addProperty("undoDepth", getUndoStack().size());
        return out;
    }

    private static String currentActorKey() {
        UUID actor = ACTOR_UUID.get();
        if (actor != null) {
            return actor.toString();
        }
        String targetArg = TARGET_PLAYER_ARG.get();
        if (targetArg != null && !targetArg.isBlank()) {
            return "player:" + targetArg.trim().toLowerCase(Locale.ROOT);
        }
        return "host";
    }

    private static Deque<EditBatch> getUndoStack() {
        return UNDO_STACKS.computeIfAbsent(currentActorKey(), k -> new ArrayDeque<>());
    }

    private static Deque<EditBatch> getRedoStack() {
        return REDO_STACKS.computeIfAbsent(currentActorKey(), k -> new ArrayDeque<>());
    }

    private static void pushUndo(EditBatch batch) {
        Deque<EditBatch> undoStack = getUndoStack();
        undoStack.push(batch);
        while (undoStack.size() > MAX_HISTORY) {
            undoStack.removeLast();
        }
        getRedoStack().clear();
    }

    private static class_3218 resolveServerWorld(MinecraftServer server, String dim) {
        if (dim == null || dim.trim().isEmpty()) {
            class_3222 player = resolvePrimaryServerPlayer(server);
            if (player != null) {
                return player.method_51469();
            }
            return server.method_30002();
        }
        String norm = normalizeDim(dim);
        for (class_3218 w : server.method_3738()) {
            if (dimensionId(w).equals(norm)) {
                return w;
            }
        }
        throw new IllegalArgumentException("Dimension not loaded on server: " + dim);
    }

    private static class_3222 resolvePrimaryServerPlayer(MinecraftServer server) {
        if (server.method_3760() == null) return null;
        String targetArg = TARGET_PLAYER_ARG.get();
        if (targetArg != null && !targetArg.isBlank()) {
            String trimmed = targetArg.trim();
            class_3222 byName = server.method_3760().method_14566(trimmed);
            if (byName != null) return byName;
            try {
                UUID u = UUID.fromString(trimmed);
                class_3222 byUuid = server.method_3760().method_14602(u);
                if (byUuid != null) return byUuid;
            } catch (IllegalArgumentException ignored) {
            }
            throw new IllegalArgumentException("Specified player is not online: " + trimmed);
        }

        UUID actor = ACTOR_UUID.get();
        if (actor != null) {
            class_3222 matchedActor = server.method_3760().method_14602(actor);
            if (matchedActor != null) return matchedActor;
        }

        class_310 mc = class_310.method_1551();
        if (mc != null && mc.field_1724 != null) {
            class_3222 matched = server.method_3760().method_14602(mc.field_1724.method_5667());
            if (matched != null) return matched;
        }
        List<class_3222> list = server.method_3760().method_14571();
        return list.isEmpty() ? null : list.get(0);
    }

    private static class_1297 resolveDefaultPlayer(class_1937 world, class_310 mc) {
        MinecraftServer srv = McAiBridgeServer.getActiveServer();
        if (world instanceof class_3218 && srv != null) {
            class_3222 sp = resolvePrimaryServerPlayer(srv);
            if (sp != null) return sp;
        }
        if (mc != null && mc.field_1724 != null) {
            return mc.field_1724;
        }
        return null;
    }

    private static class_2680 parseBlockState(String spec) {
        if (spec == null || spec.trim().isEmpty()) {
            throw new IllegalArgumentException("Empty block specifier.");
        }
        String raw = spec.trim();
        String idPart = raw;
        String propsPart = null;
        int bracketIdx = raw.indexOf('[');
        if (bracketIdx >= 0) {
            if (!raw.endsWith("]")) {
                throw new IllegalArgumentException("Malformed block state properties (missing ']'): " + spec);
            }
            idPart = raw.substring(0, bracketIdx).trim();
            propsPart = raw.substring(bracketIdx + 1, raw.length() - 1).trim();
        }
        if (!idPart.contains(":")) {
            idPart = "minecraft:" + idPart;
        }

        class_2960 id = class_2960.method_12829(idPart);
        if (id == null || !class_7923.field_41175.method_10250(id)) {
            throw new IllegalArgumentException("Unknown block ID: " + idPart);
        }
        class_2248 block = class_7923.field_41175.method_10223(id);
        class_2680 state = block.method_9564();

        if (propsPart != null && !propsPart.isEmpty()) {
            for (String pair : propsPart.split(",")) {
                String trimmed = pair.trim();
                if (trimmed.isEmpty()) continue;
                int eq = trimmed.indexOf('=');
                if (eq <= 0 || eq == trimmed.length() - 1) {
                    throw new IllegalArgumentException("Invalid block property syntax: " + trimmed);
                }
                String k = trimmed.substring(0, eq).trim();
                String v = trimmed.substring(eq + 1).trim();
                class_2769<?> prop = block.method_9595().method_11663(k);
                if (prop == null) {
                    throw new IllegalArgumentException("Block " + id + " has no property '" + k + "'");
                }
                state = withProperty(state, prop, v);
            }
        }
        return state;
    }

    private static <T extends Comparable<T>> class_2680 withProperty(class_2680 state, class_2769<T> prop, String valueStr) {
        Optional<T> parsed = prop.method_11900(valueStr);
        if (parsed.isEmpty()) {
            throw new IllegalArgumentException("Invalid value '" + valueStr + "' for property '" + prop.method_11899() + "'");
        }
        return state.method_11657(prop, parsed.get());
    }

    @SuppressWarnings("unchecked")
    private static <T extends Comparable<T>> String propertyValueName(class_2769<T> prop, Object val) {
        return prop.method_11901((T) val);
    }

    private static String blockIdOf(class_2680 state) {
        class_2960 id = class_7923.field_41175.method_10221(state.method_26204());
        return id != null ? id.toString() : "minecraft:air";
    }

    private static String formatBlockState(class_2680 state) {
        String base = blockIdOf(state);
        Map<class_2769<?>, Comparable<?>> entries = state.method_11656();
        if (entries == null || entries.isEmpty()) {
            return base;
        }
        StringBuilder sb = new StringBuilder(base).append('[');
        boolean first = true;
        for (Map.Entry<class_2769<?>, Comparable<?>> entry : entries.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            class_2769<?> prop = entry.getKey();
            sb.append(prop.method_11899()).append('=').append(propertyValueName(prop, entry.getValue()));
        }
        return sb.append(']').toString();
    }

    private static JsonObject serializeItemStack(class_1799 stack) {
        if (stack == null || stack.method_7960()) {
            return null;
        }
        JsonObject o = new JsonObject();
        class_2960 itemId = class_7923.field_41178.method_10221(stack.method_7909());
        o.addProperty("id", itemId != null ? itemId.toString() : "minecraft:air");
        o.addProperty("count", stack.method_7947());
        o.addProperty("name", stack.method_7964().getString());
        return o;
    }

    private static JsonObject serializeHitResult(class_239 hit, class_1937 world) {
        JsonObject o = new JsonObject();
        if (hit == null || hit.method_17783() == class_239.class_240.field_1333) {
            o.addProperty("type", "MISS");
            return o;
        }
        class_243 pos = hit.method_17784();
        o.add("hitPos", vec3Json(pos.field_1352, pos.field_1351, pos.field_1350));

        if (hit instanceof class_3965 bhr && hit.method_17783() == class_239.class_240.field_1332) {
            class_2338 bp = bhr.method_17777();
            o.addProperty("type", "BLOCK");
            o.add("blockPos", blockPosJson(bp));
            o.addProperty("face", bhr.method_17780().method_15434());
            o.addProperty("blockState", formatBlockState(world.method_8320(bp)));
            o.addProperty("blockId", blockIdOf(world.method_8320(bp)));
        } else if (hit instanceof class_3966 ehr && hit.method_17783() == class_239.class_240.field_1331) {
            class_1297 e = ehr.method_17782();
            class_2960 tid = class_7923.field_41177.method_10221(e.method_5864());
            o.addProperty("type", "ENTITY");
            o.addProperty("entityType", tid != null ? tid.toString() : "unknown");
            o.addProperty("entityName", e.method_5477().getString());
            o.addProperty("entityUuid", e.method_5845());
        } else {
            o.addProperty("type", hit.method_17783().name());
        }
        return o;
    }

    private static String dimensionId(class_1937 world) {
        if (world == null) return "unknown";
        return world.method_27983().method_29177().toString();
    }

    private static String normalizeDim(String dim) {
        String s = dim.trim();
        return s.contains(":") ? s : "minecraft:" + s;
    }

    private static JsonObject vec3Json(double x, double y, double z) {
        JsonObject o = new JsonObject();
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("z", z);
        return o;
    }

    private static JsonObject blockPosJson(class_2338 bp) {
        JsonObject o = new JsonObject();
        o.addProperty("x", bp.method_10263());
        o.addProperty("y", bp.method_10264());
        o.addProperty("z", bp.method_10260());
        return o;
    }

    private static int[] parseBoxBounds(JsonObject args) {
        int x1, y1, z1, x2, y2, z2;
        if (args.has("from") && args.has("to")) {
            int[] a = parseVec3i(args.get("from"));
            int[] b = parseVec3i(args.get("to"));
            x1 = a[0]; y1 = a[1]; z1 = a[2];
            x2 = b[0]; y2 = b[1]; z2 = b[2];
        } else if (args.has("x1") && args.has("y1") && args.has("z1")
                && args.has("x2") && args.has("y2") && args.has("z2")) {
            x1 = getInt(args, "x1", 0);
            y1 = getInt(args, "y1", 64);
            z1 = getInt(args, "z1", 0);
            x2 = getInt(args, "x2", 0);
            y2 = getInt(args, "y2", 64);
            z2 = getInt(args, "z2", 0);
        } else {
            throw new IllegalArgumentException("Bounding box requires 'from'+'to' or x1,y1,z1,x2,y2,z2.");
        }
        return new int[]{
                Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2),
                Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2)
        };
    }

    private static int[] parseVec3i(JsonElement el) {
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            if (arr.size() >= 3) {
                return new int[]{arr.get(0).getAsInt(), arr.get(1).getAsInt(), arr.get(2).getAsInt()};
            }
        } else if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            return new int[]{getInt(obj, "x", 0), getInt(obj, "y", 64), getInt(obj, "z", 0)};
        } else if (el.isJsonPrimitive()) {
            String[] parts = el.getAsString().trim().split("[,\\s]+");
            if (parts.length >= 3) {
                return new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])};
            }
        }
        throw new IllegalArgumentException("Invalid 3D integer coordinate: " + el);
    }

    private static String getString(JsonObject obj, String key, String def) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : def;
    }

    private static int getInt(JsonObject obj, String key, int def) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsInt() : def;
    }

    private static double getDouble(JsonObject obj, String key, double def) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsDouble() : def;
    }

    private static boolean getBoolean(JsonObject obj, String key, boolean def) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsBoolean() : def;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private record BlockEditSpec(int x, int y, int z, class_2680 state) {
    }

    private record BlockChange(int x, int y, int z, class_2680 before, class_2680 after) {
    }

    private static final class EditBatch {
        final String description;
        final String dimension;
        final List<BlockChange> changes;

        EditBatch(String description, String dimension, List<BlockChange> changes) {
            this.description = description;
            this.dimension = dimension;
            this.changes = changes;
        }
    }
}
