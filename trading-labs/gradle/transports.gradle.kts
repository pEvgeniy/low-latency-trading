import org.gradle.api.tasks.SourceSetContainer
import org.gradle.jvm.toolchain.JavaToolchainService

val sourceSets = extensions.getByType<SourceSetContainer>()
val javaToolchains = extensions.getByType<JavaToolchainService>()


// LLT-016.1: Aeron is confined to examples/lab; domain dependencies stay unchanged.
val aeronExamples = sourceSets.create("aeronExamples")
val aeronLab = sourceSets.create("aeronLab")
val aeronTest = sourceSets.create("aeronTest")
dependencies {
    add(aeronExamples.implementationConfigurationName, "io.aeron:aeron-client:1.50.4")
    add(aeronExamples.implementationConfigurationName, "io.aeron:aeron-driver:1.50.4")
    add(aeronLab.implementationConfigurationName, aeronExamples.output)
    add(aeronLab.implementationConfigurationName, aeronExamples.runtimeClasspath)
    add(aeronLab.implementationConfigurationName, "net.java.dev.jna:jna:5.17.0")
    add(aeronTest.implementationConfigurationName, aeronLab.output)
    add(aeronTest.implementationConfigurationName, aeronLab.runtimeClasspath)
    add(aeronTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(aeronTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(aeronTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testAeron = tasks.register<Test>("testAeron") {
    testClassesDirs = aeronTest.output.classesDirs
    classpath = aeronTest.runtimeClasspath
    useJUnitPlatform()
    jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED")
}
tasks.named("check") { dependsOn(testAeron) }
tasks.register<JavaExec>("aeronExample") {
    classpath = aeronExamples.runtimeClasspath
    mainClass = "org.hft.examples.aeron.IpcExample"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED")
    args(providers.gradleProperty("aeronMode").getOrElse("OFFER"))
}
tasks.register("prepareAeronLab") {
    dependsOn(tasks.named(aeronLab.classesTaskName))
    doLast {
        layout.buildDirectory.file("aeron-classpath.txt").get().asFile.writeText(aeronLab.runtimeClasspath.asPath)
        layout.buildDirectory.file("aeron-java.txt").get().asFile.writeText(
            javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
                .get().executablePath.asFile.absolutePath)
    }
}


// LLT-010.3: comparative harness, isolated from production and JMH.
val transportBenchmark = sourceSets.create("transportBenchmark")
val transportBenchmarkTest = sourceSets.create("transportBenchmarkTest")
dependencies {
    add(transportBenchmark.implementationConfigurationName, sourceSets.getByName("main").runtimeClasspath)
    add(transportBenchmark.implementationConfigurationName, "org.agrona:agrona:2.6.1")
    add(transportBenchmark.implementationConfigurationName, "org.jctools:jctools-core:4.0.7")
    add(transportBenchmark.implementationConfigurationName, "com.lmax:disruptor:4.0.0")
    add(transportBenchmarkTest.implementationConfigurationName, transportBenchmark.output)
    add(transportBenchmarkTest.implementationConfigurationName, transportBenchmark.runtimeClasspath)
    add(transportBenchmarkTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(transportBenchmarkTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(transportBenchmarkTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testTransportBenchmark = tasks.register<Test>("testTransportBenchmark") {
    group = "verification"
    testClassesDirs = transportBenchmarkTest.output.classesDirs
    classpath = transportBenchmarkTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testTransportBenchmark) }
tasks.register<JavaExec>("transportPreflight") {
    group = "verification"
    classpath = transportBenchmark.runtimeClasspath
    mainClass = "org.hft.benchmarks.transport.TransportBenchmark"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    workingDir = rootProject.projectDir
    jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED", "--add-opens=java.base/java.util.zip=ALL-UNNAMED")
    args("preflight")
}
tasks.register<JavaExec>("transportBenchmark") {
    group = "benchmark"
    classpath = transportBenchmark.runtimeClasspath
    mainClass = "org.hft.benchmarks.transport.TransportBenchmark"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    workingDir = rootProject.projectDir
    jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED", "--add-opens=java.base/java.util.zip=ALL-UNNAMED")
    args("run", providers.gradleProperty("transportOutputDir")
        .getOrElse("docs/experiments/transport-comparison/run-${System.currentTimeMillis()}"))
}

tasks.register<JavaExec>("disruptorBatchControl") {
    group = "benchmark"
    description = "Disruptor 4P/1C control: maxBatchSize 1/32/1024, two sequential forks each."
    classpath = transportBenchmark.runtimeClasspath
    mainClass = "org.hft.benchmarks.transport.DisruptorBatchControl"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    workingDir = rootProject.projectDir
    jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED", "--add-opens=java.base/java.util.zip=ALL-UNNAMED")
    args(providers.gradleProperty("disruptorControlOutputDir")
        .getOrElse("docs/experiments/transport-comparison/disruptor-control-${System.currentTimeMillis()}"))
}

// LLT-010.2 B: isolated object-reference MPSC channel, no pooling or production changes.
val jctoolsLab = sourceSets.create("jctoolsLab")
val jctoolsTest = sourceSets.create("jctoolsTest")
dependencies {
    add(jctoolsLab.implementationConfigurationName, "org.jctools:jctools-core:4.0.7")
    add(jctoolsTest.implementationConfigurationName, jctoolsLab.output)
    add(jctoolsTest.implementationConfigurationName, "org.jctools:jctools-core:4.0.7")
    add(jctoolsTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(jctoolsTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(jctoolsTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testJctools = tasks.register<Test>("testJctools") {
    group = "verification"
    testClassesDirs = jctoolsTest.output.classesDirs
    classpath = jctoolsTest.runtimeClasspath
    useJUnitPlatform()
    testLogging.showStandardStreams = true
}
tasks.named("check") { dependsOn(testJctools) }
tasks.register<JavaExec>("jctoolsAllocation") {
    group = "verification"
    description = "LLT-010.2 B: immutable Quote allocation deltas in a bounded worker JVM."
    classpath = jctoolsLab.runtimeClasspath
    mainClass = "org.hft.experiments.jctools.JctoolsExperiment"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
}

// LLT-010.2 A: lab reuses the main binary channel; no separate channel implementation.
val agronaLab = sourceSets.create("agronaLab")
val agronaTest = sourceSets.create("agronaTest")
val agronaJvmArgs = listOf(
    "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
    "--add-opens=java.base/java.util.zip=ALL-UNNAMED"
)
// Several verification variants reuse main test classes, including the Agrona service tests.

dependencies {
    add(agronaLab.implementationConfigurationName, "org.agrona:agrona:2.6.1")
    add(agronaLab.implementationConfigurationName, sourceSets.getByName("main").runtimeClasspath)
    add(agronaTest.implementationConfigurationName, agronaLab.output)
    add(agronaTest.implementationConfigurationName, sourceSets.getByName("main").runtimeClasspath)
    add(agronaTest.implementationConfigurationName, "org.agrona:agrona:2.6.1")
    add(agronaTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(agronaTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(agronaTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testAgrona = tasks.register<Test>("testAgrona") {
    group = "verification"
    testClassesDirs = agronaTest.output.classesDirs
    classpath = agronaTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testAgrona) }
tasks.register<JavaExec>("agronaAllocation") {
    group = "verification"
    description = "LLT-010.2 A: 4P/1C correctness and warmed per-worker allocation deltas."
    classpath = agronaLab.runtimeClasspath
    mainClass = "org.hft.marketdata.agrona.AgronaExperiment"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    jvmArgs(agronaJvmArgs)
}
// LLT-010.1 stays isolated from the domain and the other experiments.
val disruptorLab = sourceSets.create("disruptorLab")
val disruptorTest = sourceSets.create("disruptorTest")
dependencies {
    add(disruptorLab.implementationConfigurationName, "com.lmax:disruptor:4.0.0")
    add(disruptorLab.implementationConfigurationName, sourceSets.getByName("main").runtimeClasspath)
    add(disruptorTest.implementationConfigurationName, disruptorLab.output)
    add(disruptorTest.implementationConfigurationName, "com.lmax:disruptor:4.0.0")
    add(disruptorTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(disruptorTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(disruptorTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testDisruptor = tasks.register<Test>("testDisruptor") {
    group = "verification"
    testClassesDirs = disruptorTest.output.classesDirs
    classpath = disruptorTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testDisruptor) }
tasks.register<JavaExec>("disruptorAllocation") {
    group = "verification"
    description = "LLT-010.1: warmed per-worker allocation deltas, no throughput comparison."
    classpath = disruptorLab.runtimeClasspath
    mainClass = "org.hft.experiments.disruptor.DisruptorExperiment"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
}

tasks.register<JavaExec>("quotePipelineDemo") {
    group = "application"
    description = "Two quote sources, binary disk journal, validation and observation strategy."
    classpath = disruptorLab.runtimeClasspath
    mainClass = "org.hft.experiments.disruptor.QuotePipelineDemo"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    args(layout.buildDirectory.dir("quote-journals").get().asFile.absolutePath)
}
// Readable NIO examples, independent of measurement harnesses.
val nioExamples = sourceSets.create("nioExamples")
val nioExamplesTest = sourceSets.create("nioExamplesTest")
dependencies {
    add(nioExamples.implementationConfigurationName, sourceSets.getByName("main").runtimeClasspath)
    add(nioExamplesTest.implementationConfigurationName, sourceSets.getByName("main").runtimeClasspath)
    add(nioExamplesTest.implementationConfigurationName, nioExamples.output)
    add(nioExamplesTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(nioExamplesTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(nioExamplesTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testNioExamples = tasks.register<Test>("testNioExamples") {
    group = "verification"
    testClassesDirs = nioExamplesTest.output.classesDirs
    classpath = nioExamplesTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testNioExamples) }

mapOf(
    "nioUdpReceiver" to "UdpReceiver",
    "nioTcpReceiver" to "TcpReceiver",
    "nioSender" to "ExampleSender"
).forEach { (taskName, className) ->
    tasks.register<JavaExec>(taskName) {
        group = "application"
        classpath = nioExamples.runtimeClasspath
        mainClass = "org.hft.examples.nio.$className"
        javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
        if (taskName == "nioSender") args(providers.gradleProperty("nioTransport").getOrElse("udp"))
    }
}

// Readable Netty UDP example: no dependencies on experiment or domain source sets.
val nettyExamples = sourceSets.create("nettyExamples")
val nettyExamplesTest = sourceSets.create("nettyExamplesTest")
dependencies {
    add(nettyExamples.implementationConfigurationName, "io.netty:netty-transport:4.2.20.Final")
    add(nettyExamplesTest.implementationConfigurationName, nettyExamples.output)
    add(nettyExamplesTest.implementationConfigurationName, "io.netty:netty-transport:4.2.20.Final")
    add(nettyExamplesTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(nettyExamplesTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(nettyExamplesTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testNettyExamples = tasks.register<Test>("testNettyExamples") {
    group = "verification"
    testClassesDirs = nettyExamplesTest.output.classesDirs
    classpath = nettyExamplesTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testNettyExamples) }

mapOf("nettyUdpReceiver" to "UdpReceiver", "nettySender" to "ExampleSender").forEach { (taskName, className) ->
    tasks.register<JavaExec>(taskName) {
        group = "application"
        classpath = nettyExamples.runtimeClasspath
        mainClass = "org.hft.examples.netty.$className"
        javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    }
}
tasks.register("prepareNettyExamples") {
    dependsOn(tasks.named(nettyExamples.classesTaskName))
    doLast {
        layout.buildDirectory.file("netty-examples-classpath.txt").get().asFile
            .writeText(nettyExamples.runtimeClasspath.asPath)
    }
}

