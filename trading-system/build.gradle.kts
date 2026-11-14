plugins { java; application }

application { mainClass.set("org.hft.engine.cli.TradingEngineMain") }

repositories { mavenCentral() }
java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8"; options.release = 21 }
dependencies {
    implementation(platform("io.netty:netty-bom:4.2.20.Final"))
    implementation("io.netty:netty-codec-http")
    implementation("io.netty:netty-handler")
    implementation("io.netty:netty-resolver-dns")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.20.2")
    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test {
    useJUnitPlatform(); maxHeapSize = "768m"
    systemProperty("io.netty.leakDetection.level", "paranoid")
}

// LLT-024.2: opt-in harness, independent of labs. LLT-025.1 adds Netty/Jackson to application main.
val performance = sourceSets.create("performance")
val performanceTest = sourceSets.create("performanceTest")
val performanceJmh = sourceSets.create("performanceJmh")
dependencies {
    add(performance.implementationConfigurationName, sourceSets.main.get().output)
    add(performance.implementationConfigurationName, "org.hdrhistogram:HdrHistogram:2.2.2")
    add(performance.implementationConfigurationName, "io.aeron:aeron-client:1.50.4")
    add(performance.implementationConfigurationName, "io.aeron:aeron-driver:1.50.4")
    add(performance.implementationConfigurationName, "org.agrona:agrona:2.4.0")
    add(performanceTest.implementationConfigurationName, performance.output)
    add(performanceTest.implementationConfigurationName, performance.runtimeClasspath)
    add(performanceTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(performanceTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(performanceTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
    add(performanceJmh.implementationConfigurationName, performance.output)
    add(performanceJmh.implementationConfigurationName, performance.runtimeClasspath)
    add(performanceJmh.implementationConfigurationName, "org.openjdk.jmh:jmh-core:1.37")
    add(performanceJmh.annotationProcessorConfigurationName, "org.openjdk.jmh:jmh-generator-annprocess:1.37")
}
val testPerformance = tasks.register<Test>("testPerformance") {
    testClassesDirs = performanceTest.output.classesDirs
    classpath = performanceTest.runtimeClasspath
    useJUnitPlatform()
    maxHeapSize = "768m"
    jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED")
}
tasks.check { dependsOn(testPerformance) }
tasks.register("preparePerformance") {
    dependsOn(performance.classesTaskName, performanceJmh.classesTaskName)
    doLast {
        layout.buildDirectory.file("performance-classpath.txt").get().asFile.writeText(performance.runtimeClasspath.asPath)
        layout.buildDirectory.file("performance-jmh-classpath.txt").get().asFile.writeText(performanceJmh.runtimeClasspath.asPath)
        layout.buildDirectory.file("performance-java.txt").get().asFile.writeText(
            javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }.get().executablePath.asFile.absolutePath)
    }
}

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
