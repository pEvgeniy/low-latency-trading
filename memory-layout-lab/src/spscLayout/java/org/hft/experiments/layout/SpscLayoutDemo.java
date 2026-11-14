package org.hft.experiments.layout;

import org.hft.concurrent.SpscRingBuffer;
import org.openjdk.jol.info.ClassLayout;
import org.openjdk.jol.vm.VM;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;

/** Layout inspection only; field offsets do not identify physical cache lines. */
public final class SpscLayoutDemo {
    private SpscLayoutDemo() { }

    public static void main(String[] args) throws Exception {
        String report = "Java: " + System.getProperty("java.runtime.version")
                + "\nVM: " + System.getProperty("java.vm.name")
                + "\nVendor: " + System.getProperty("java.vendor")
                + "\nOS: " + System.getProperty("os.name") + " " + System.getProperty("os.arch")
                + "\nJVM args: " + ManagementFactory.getRuntimeMXBean().getInputArguments()
                + "\n\n" + VM.current().details() + "\n"
                + ClassLayout.parseClass(SpscRingBuffer.class).toPrintable();
        System.out.print(report);
        if (args.length == 1) {
            Path output = Path.of(args[0]);
            Files.createDirectories(output);
            Files.writeString(output.resolve("layout.txt"), report);
        }
    }
}
