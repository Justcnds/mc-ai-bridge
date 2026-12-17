package com.mcaibridge;

import java.io.File;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;

public class McAiBridgeAgent {
    public static void premain(String agentArgs, Instrumentation inst) {
        bootstrap("premain", agentArgs, inst);
    }

    public static void agentmain(String agentArgs, Instrumentation inst) {
        bootstrap("agentmain", agentArgs, inst);
    }

    private static synchronized void bootstrap(String mode, String agentArgs, Instrumentation inst) {
        try {
            ClassLoader knotLoader = findKnotClassLoader(inst);
            if (knotLoader == null) {
                System.err.println("[MCAiBridgeAgent] Failed to find Fabric KnotClassLoader in " + mode);
                return;
            }

            Object existingStop = System.getProperties().remove("mcaibridge.stopCallback");
            if (existingStop instanceof Runnable) {
                try {
                    ((Runnable) existingStop).run();
                } catch (Throwable ignored) {
                }
            }

            URL jarUrl = resolveJarUrl(agentArgs);
            if (jarUrl == null) {
                System.err.println("[MCAiBridgeAgent] Failed to resolve bridge JAR URL.");
                return;
            }

            ChildFirstBridgeClassLoader bridgeLoader = new ChildFirstBridgeClassLoader(
                    new URL[]{jarUrl},
                    knotLoader
            );

            Class<?> serverCls = Class.forName("com.mcaibridge.McAiBridgeServer", true, bridgeLoader);
            Method ensureStarted = serverCls.getMethod("ensureStarted", String.class);
            ensureStarted.invoke(null, "hot-attach:" + mode);
            System.out.println("[MCAiBridgeAgent] Bootstrap complete via " + mode + " using " + jarUrl);
        } catch (Throwable t) {
            System.err.println("[MCAiBridgeAgent] Bootstrap error: " + t);
            t.printStackTrace(System.err);
        }
    }

    private static URL resolveJarUrl(String agentArgs) throws Exception {
        if (agentArgs != null && !agentArgs.trim().isEmpty()) {
            File f = new File(agentArgs.trim());
            if (f.isFile()) {
                return f.toURI().toURL();
            }
        }
        return McAiBridgeAgent.class.getProtectionDomain().getCodeSource().getLocation();
    }

    private static ClassLoader findKnotClassLoader(Instrumentation inst) {
        if (inst != null) {
            for (Class<?> cls : inst.getAllLoadedClasses()) {
                String name = cls.getName();
                if ("net.minecraft.class_310".equals(name)
                        || "net.minecraft.client.MinecraftClient".equals(name)
                        || "net.minecraft.server.MinecraftServer".equals(name)) {
                    ClassLoader cl = cls.getClassLoader();
                    if (cl != null) {
                        return cl;
                    }
                }
            }
            for (Class<?> cls : inst.getAllLoadedClasses()) {
                ClassLoader cl = cls.getClassLoader();
                if (cl != null && cl.getClass().getName().contains("KnotClassLoader")) {
                    return cl;
                }
            }
        }
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            ClassLoader cl = t.getContextClassLoader();
            if (cl != null && cl.getClass().getName().contains("KnotClassLoader")) {
                return cl;
            }
        }
        return null;
    }

    private static final class ChildFirstBridgeClassLoader extends URLClassLoader {
        private final ClassLoader platformLoader = ClassLoader.getPlatformClassLoader();
        private final ClassLoader systemLoader = ClassLoader.getSystemClassLoader();

        ChildFirstBridgeClassLoader(URL[] urls, ClassLoader parent) {
            super("MCAiBridgeLoader", urls, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> c = findLoadedClass(name);
                if (c != null) {
                    if (resolve) resolveClass(c);
                    return c;
                }

                if (name.equals("com.mcaibridge.McAiBridgeAgent")
                        || name.startsWith("com.mcaibridge.McAiBridgeAgent$")) {
                    return McAiBridgeAgent.class.getClassLoader().loadClass(name);
                }

                if (name.startsWith("com.mcaibridge.")) {
                    try {
                        c = findClass(name);
                        if (resolve) resolveClass(c);
                        return c;
                    } catch (ClassNotFoundException ignored) {
                    }
                }

                try {
                    return super.loadClass(name, resolve);
                } catch (ClassNotFoundException primaryMiss) {
                    try {
                        c = platformLoader.loadClass(name);
                        if (resolve) resolveClass(c);
                        return c;
                    } catch (ClassNotFoundException platformMiss) {
                        c = systemLoader.loadClass(name);
                        if (resolve) resolveClass(c);
                        return c;
                    }
                }
            }
        }
    }
}
