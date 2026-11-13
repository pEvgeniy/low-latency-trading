package org.hft.profiler;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import jdk.internal.org.objectweb.asm.*;
import jdk.internal.org.objectweb.asm.tree.*;

/** Diagnostic-only load-time transformation. Original source/class files remain unchanged. */
public final class HistoryAgent {
    public static void premain(String ignored, Instrumentation instrumentation) {
        instrumentation.addTransformer(new ClassFileTransformer() {
            @Override public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain domain, byte[] bytes) {
                if (name == null || !name.startsWith("org/hft/")) return null;
                try {
                    var node = new ClassNode(); new ClassReader(bytes).accept(node, ClassReader.EXPAND_FRAMES);
                    boolean changed = false;
                    for (var method : node.methods) {
                        int group = group(name, method.name);
                        if (group < 0 || method.name.startsWith("<") || (method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) continue;
                        Class<?> probe = Class.forName("org.hft.simulation.HistoryProbe", true, loader);
                        int id = (Integer) probe.getMethod("register", String.class, int.class)
                                .invoke(null, name.replace('/', '.') + "." + method.name + method.desc, group);
                        var original = method.instructions.toArray();
                        var start = new LabelNode(); var end = new LabelNode(); var handler = new LabelNode();
                        var entry = hook("enter", id); entry.add(start); method.instructions.insert(entry);
                        for (var instruction : original) if (instruction.getOpcode() >= Opcodes.IRETURN && instruction.getOpcode() <= Opcodes.RETURN)
                            method.instructions.insertBefore(instruction, hook("exit", id));
                        method.instructions.add(end); method.instructions.add(handler);
                        // Exception handler needs no locals; preserve Throwable below the exit(int) call.
                        method.instructions.add(new FrameNode(Opcodes.F_NEW, 0, new Object[0], 1, new Object[]{"java/lang/Throwable"}));
                        method.instructions.add(hook("exit", id)); method.instructions.add(new InsnNode(Opcodes.ATHROW));
                        method.tryCatchBlocks.add(new TryCatchBlockNode(start, end, handler, null));
                        changed = true;
                    }
                    if (!changed) return null;
                    var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS); node.accept(writer); return writer.toByteArray();
                } catch (Throwable error) {
                    error.printStackTrace(); Runtime.getRuntime().halt(91); return null;
                }
            }
        });
    }
    private static InsnList hook(String name, int id) {
        var instructions = new InsnList(); instructions.add(new LdcInsnNode(id));
        instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "org/hft/simulation/HistoryProbe", name, "(I)V", false));
        return instructions;
    }
    // Exclusive categories; nested same/different categories are subtracted by HistoryProbe.
    private static int group(String cls, String method) {
        if (cls.equals("org/hft/simulation/SimulationInvariantChecker") || cls.equals("org/hft/simulation/ReferenceAccountingLedger")) return 13;
        if (cls.equals("org/hft/risk/PreTradeRiskManager")) {
            if (method.equals("snapshot") || method.equals("orders") || method.equals("journal")) return 10;
            if (method.contains("Accounting") || method.equals("accountingChange") || method.startsWith("calculate")
                    || method.equals("orderExposure") || method.equals("accumulateOrderExposure") || method.equals("aggregateAccountAndInstrumentExposure")
                    || method.equals("replaceAmount") || method.equals("replaceScope") || method.equals("signedCum") || method.equals("sum")) return 7;
            return 0;
        }
        if (cls.equals("org/hft/gateway/GatewayControl")) return switch (method) {
            case "status", "availableTokens", "queuedCommandCount" -> 2;
            default -> 1;
        };
        if (cls.startsWith("org/hft/orders/OrderLifecycleTracker")) {
            if (method.equals("copy")) return 6;
            if (method.equals("view") || method.equals("orders") || method.equals("journal")) return 10;
            return 5;
        }
        if (cls.equals("org/hft/orders/ExecutionJournal")) return switch (method) {
            case "copy" -> 11; case "append" -> 12; case "entries" -> 10; default -> -1;
        };
        if (cls.equals("org/hft/matching/MatchingEngine$State") && method.equals("copy")) return 4;
        if (cls.equals("org/hft/matching/MatchingEngine") || cls.equals("org/hft/matching/MatchingEngine$State")) {
            if (method.equals("verify") || method.equals("assertInvariants")) return 13;
            if (method.equals("snapshot")) return 10;
            return 3;
        }
        if (cls.equals("org/hft/simulation/SimulatedExchange") || cls.equals("org/hft/simulation/BenchmarkExchange")) return 3;
        if (cls.equals("org/hft/strategy/StrategyLedger")) return method.equals("copy") ? 8 : method.equals("snapshot") ? 10 : 9;
        if (cls.equals("org/hft/strategy/QuoteManager")) return method.equals("snapshot") ? 10 : 9;
        if (cls.equals("org/hft/simulation/SimulatedTradingClient")) return method.equals("book") ? 10 : 14;
        if ((cls.startsWith("org/hft/marketdata/") || cls.startsWith("org/hft/orderbook/"))
                && (method.equals("snapshot") || method.equals("view"))) return 10;
        return -1;
    }
}
