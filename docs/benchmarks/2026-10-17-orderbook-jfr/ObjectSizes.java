import java.lang.instrument.Instrumentation;
import java.util.HashMap;
import java.util.LinkedHashMap;
import org.hft.orderbook.Order;
import org.hft.orderbook.Side;

/** Separate diagnostic JVM: shallow sizes only, never attached to the benchmark. */
public class ObjectSizes {
    private static Instrumentation instrumentation;

    public static void premain(String arguments, Instrumentation agent) {
        instrumentation = agent;
    }

    public static void main(String[] arguments) {
        var hash = new HashMap<Long, Order>();
        var linked = new LinkedHashMap<Long, Order>();
        Order order = new Order(10001, Side.BUY, 10000, 100);
        hash.put(order.orderId(), order);
        linked.put(order.orderId(), order);
        System.out.println("type\tshallowBytes");
        print(Long.valueOf(10001));
        print(order);
        print(hash.entrySet().iterator().next());
        print(linked.entrySet().iterator().next());
    }

    private static void print(Object object) {
        System.out.println(object.getClass().getName() + "\t" + instrumentation.getObjectSize(object));
    }
}
