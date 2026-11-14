import org.openjdk.jol.info.ClassLayout;
import org.openjdk.jol.info.FieldLayout;

/** Standalone diagnostic: JOL never runs in timed benchmark methods. */
public class CheckLayout {
    public static void main(String[] args) throws Exception {
        System.out.println("Java: " + System.getProperty("java.runtime.version"));
        for (String type : new String[]{"AdjacentCounters", "PaddedCounters"}) {
            Class<?> specimen = Class.forName("org.hft.benchmarks.FalseSharingBenchmark$" + type);
            ClassLayout layout = ClassLayout.parseClass(specimen);
            System.out.println(layout.toPrintable());
            long a = offset(layout, "counterA");
            long b = offset(layout, "counterB");
            long distance = Math.abs(b - a);
            System.out.println(type + ": A=" + a + ", B=" + b + ", distance=" + distance);
            if (type.equals("AdjacentCounters") && distance != Long.BYTES) {
                throw new IllegalStateException("adjacent counters are not adjacent on this JVM");
            }
            if (type.equals("PaddedCounters") && distance < 128) {
                throw new IllegalStateException("padding separation is smaller than 128 bytes");
            }
        }
    }

    private static long offset(ClassLayout layout, String name) {
        for (FieldLayout field : layout.fields()) {
            if (field.name().equals(name)) return field.offset();
        }
        throw new IllegalStateException("field not found: " + name);
    }
}
