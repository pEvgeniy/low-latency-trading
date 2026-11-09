plugins {
    base
}

allprojects {
    group = "org.hft"
    version = "1.0-SNAPSHOT"
}

tasks.named("check") {
    dependsOn(":trading-orderbook:check", ":trading-market-data:check", ":trading-labs:check", ":memory-layout-lab:check")
}

tasks.named("assemble") {
    dependsOn(":trading-orderbook:assemble", ":trading-market-data:assemble", ":trading-labs:assemble", ":memory-layout-lab:assemble")
}

tasks.named("clean") {
    dependsOn(":trading-orderbook:clean", ":trading-market-data:clean", ":trading-labs:clean", ":memory-layout-lab:clean")
}
