package com.mcaibridge.tools;

import com.sun.tools.attach.VirtualMachine;
import com.sun.tools.attach.VirtualMachineDescriptor;

import java.io.File;
import java.util.List;

public class HotAttach {
    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: HotAttach <pid|auto> <agentJarPath>");
            System.exit(2);
        }

        String targetPid = args[0];
        String jarPath = new File(args[1]).getAbsolutePath();
        if (!new File(jarPath).isFile()) {
            System.err.println("Agent JAR not found: " + jarPath);
            System.exit(2);
        }

        if ("auto".equalsIgnoreCase(targetPid)) {
            List<VirtualMachineDescriptor> vms = VirtualMachine.list();
            for (VirtualMachineDescriptor desc : vms) {
                String dn = desc.displayName();
                if (dn.contains("KnotClient") || dn.contains("net.minecraft") || dn.contains("fabricmc")) {
                    targetPid = desc.id();
                    System.out.println("Auto-detected MC JVM: pid=" + targetPid + " (" + dn + ")");
                    break;
                }
            }
            if ("auto".equalsIgnoreCase(targetPid)) {
                System.err.println("Could not auto-detect running Minecraft Fabric JVM. Running JVMs:");
                for (VirtualMachineDescriptor desc : vms) {
                    System.err.println("  " + desc.id() + ": " + desc.displayName());
                }
                System.exit(1);
            }
        }

        VirtualMachine vm = VirtualMachine.attach(targetPid);
        try {
            System.out.println("Attached to JVM pid=" + targetPid + ", loading agent: " + jarPath);
            vm.loadAgent(jarPath, jarPath);
            System.out.println("Agent loaded successfully.");
        } finally {
            vm.detach();
        }
    }
}
