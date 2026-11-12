plugins { java }

repositories { mavenCentral() }
java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8"; options.release = 21 }
dependencies {
    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform(); maxHeapSize = "768m" }

tasks.register<Test>("tradingWalkthrough") {
    group = "verification"
    description = "Runs the step-by-step trading flow test with visible delivery/accounting checkpoints."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    filter { includeTestsMatching("org.hft.simulation.TradingFlowWalkthroughTest") }
    testLogging { showStandardStreams = true; events("passed", "failed") }
}
tasks.register<JavaExec>("simulationDemo") {
    group = "application"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.hft.simulation.SimulationDemo")
    maxHeapSize = "768m"
}
