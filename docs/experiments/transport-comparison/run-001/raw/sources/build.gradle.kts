plugins {
    base
}

allprojects {
    group = "org.hft"
    version = "1.0-SNAPSHOT"
}

tasks.named("check") {
    dependsOn(":trading-orderbook:check", ":memory-layout-lab:check")
}

tasks.named("assemble") {
    dependsOn(":trading-orderbook:assemble", ":memory-layout-lab:assemble")
}

tasks.named("clean") {
    dependsOn(":trading-orderbook:clean", ":memory-layout-lab:clean")
}
