plugins {
    base
}

allprojects {
    group = "org.hft"
    version = "1.0-SNAPSHOT"
}

tasks.named("check") {
    dependsOn(":trading-orderbook:check")
}

tasks.named("assemble") {
    dependsOn(":trading-orderbook:assemble")
}

tasks.named("clean") {
    dependsOn(":trading-orderbook:clean")
}
