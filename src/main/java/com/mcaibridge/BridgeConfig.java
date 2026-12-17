package com.mcaibridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;

/**
 * Persistent configuration stored at <runDir>/config/mc-ai-bridge.json.
 */
public final class BridgeConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String TOKEN_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";

    public boolean enableMultiplayerTunnel = true;
    public boolean requireOpForGuestWrite = true;
    public boolean allowGuestReadOnlyTunnel = true;
    public boolean enableRemoteHttpViaModSync = true;
    public String remoteHttpToken = "";
    public int rpcTimeoutMs = 8000;

    private static volatile BridgeConfig cached;
    private static volatile Path cachedPath;

    public static synchronized BridgeConfig get(Path runDir) {
        if (runDir != null) {
            Path cfgPath = runDir.resolve("config").resolve("mc-ai-bridge.json");
            if (cached != null && cfgPath.equals(cachedPath)) {
                return cached;
            }
            cachedPath = cfgPath;
            cached = loadOrCreate(cfgPath);
            return cached;
        }
        if (cached != null) {
            return cached;
        }
        return loadOrCreate(Path.of(".").toAbsolutePath().normalize().resolve("config").resolve("mc-ai-bridge.json"));
    }

    public static synchronized BridgeConfig reload(Path runDir) {
        cached = null;
        return get(runDir);
    }

    private static BridgeConfig loadOrCreate(Path cfgPath) {
        BridgeConfig cfg = new BridgeConfig();
        boolean shouldSave = false;
        try {
            if (Files.isRegularFile(cfgPath)) {
                String raw = Files.readString(cfgPath, StandardCharsets.UTF_8);
                BridgeConfig parsed = GSON.fromJson(raw, BridgeConfig.class);
                if (parsed != null) {
                    cfg = parsed;
                } else {
                    shouldSave = true;
                }
            } else {
                shouldSave = true;
            }
        } catch (Throwable t) {
            shouldSave = true;
        }

        if (cfg.rpcTimeoutMs < 1000) cfg.rpcTimeoutMs = 8000;
        if (cfg.remoteHttpToken == null || cfg.remoteHttpToken.trim().isEmpty()) {
            cfg.remoteHttpToken = generateToken(24);
            shouldSave = true;
        }

        if (shouldSave) {
            try {
                Files.createDirectories(cfgPath.getParent());
                Files.writeString(cfgPath, GSON.toJson(cfg), StandardCharsets.UTF_8);
            } catch (Throwable ignored) {
            }
        }
        return cfg;
    }

    public boolean tokenMatches(String candidate) {
        if (remoteHttpToken == null || remoteHttpToken.isEmpty() || candidate == null || candidate.isEmpty()) {
            return false;
        }
        byte[] a = remoteHttpToken.getBytes(StandardCharsets.UTF_8);
        byte[] b = candidate.getBytes(StandardCharsets.UTF_8);
        return java.security.MessageDigest.isEqual(a, b);
    }

    private static String generateToken(int len) {
        SecureRandom rng = new SecureRandom();
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(TOKEN_CHARS.charAt(rng.nextInt(TOKEN_CHARS.length())));
        }
        return sb.toString();
    }
}
