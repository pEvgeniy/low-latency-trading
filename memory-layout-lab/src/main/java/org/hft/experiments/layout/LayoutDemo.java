package org.hft.experiments.layout;

import org.openjdk.jol.info.ClassLayout;
import org.openjdk.jol.vm.VM;

public final class LayoutDemo {
    public static void main(String[] args) {
        System.out.println("Java: " + System.getProperty("java.runtime.version"));
        System.out.println("VM: " + System.getProperty("java.vm.name"));
        System.out.println("Vendor: " + System.getProperty("java.vendor"));
        System.out.println(VM.current().details());
        System.out.println(ClassLayout.parseClass(Order.class).toPrintable());
        System.out.println(ClassLayout.parseClass(ReorderedOrder.class).toPrintable());
        System.out.println(ClassLayout.parseInstance(Long.valueOf(1000L)).toPrintable());
        System.out.println(ClassLayout.parseInstance(new long[10]).toPrintable());
        System.out.println(ClassLayout.parseInstance(new Long[10]).toPrintable());
    }
}
