package org.hft.simulation;

import java.nio.file.*;

public final class SimulationDemo {
    public static void main(String[] args) throws Exception {
        Path out = Path.of(args.length == 0 ? "build/reports/simulation" : args[0]); Files.createDirectories(out);
        int run = 0;
        for (boolean faults : new boolean[]{false, true}) for (var policy : SimulationConfiguration.Policy.values()) {
            String name = "R" + (++run); var config = SimulationConfiguration.replay(policy, faults);
            var a = new TradingSimulation(config).runReplay(); var b = new TradingSimulation(config).runReplay();
            if (!a.equals(b) || !a.canonical().equals(b.canonical()) || !a.checksum().equals(b.checksum())) throw new IllegalStateException(name + " nondeterministic");
            Files.writeString(out.resolve(name + ".canonical.txt"), a.canonical());
            Files.writeString(out.resolve(name + ".sha256"), a.checksum() + "\n");
            Files.writeString(out.resolve(name + ".state.txt"), "configuration=" + config + "\naccounting=" + a.accounting() + "\nreference=" + a.reference()
                    + "\nriskPositions=" + a.risk().positions() + "\nriskGlobal=" + a.risk().global() + "\ngateway=" + a.gateway()
                    + "\nauthoritative=" + a.authoritative() + "\nreconstructed=" + a.reconstructed() + "\nL2=" + a.l2()
                    + "\ncounters=" + new java.util.TreeMap<>(a.counters()) + "\nlogicalTime=" + a.finalLogicalTime() + "\nSHA256=" + a.checksum() + "\n");
            System.out.println(name + " " + policy + " faults=" + faults + " steps=" + a.counters().get("sourceSteps") + " events=" + a.counters().get("processed")
                    + " fills=" + a.reference().fillCount() + " position=" + a.reference().position() + " cash=" + a.reference().cash() + " MTM=" + a.reference().mtm()
                    + " SHA-256=" + a.checksum() + " exact replay/oracles PASS");
        }
    }
}
