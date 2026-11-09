plugins {
    java
}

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

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 21
}

val experimentalBook by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    implementation("com.lmax:disruptor:4.0.0")
    implementation("org.agrona:agrona:2.6.1")
    implementation("io.netty:netty-transport:4.2.20.Final")
    add(experimentalBook.name, "it.unimi.dsi:fastutil:8.5.18")
    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

// Standalone concurrency experiments; execution is separate, selected correctness tests join check.
val experiments = sourceSets.create("experiments")

// LLT-010.3: comparative harness, isolated from production and JMH.
val transportBenchmark = sourceSets.create("transportBenchmark")
val transportBenchmarkTest = sourceSets.create("transportBenchmarkTest")
dependencies {
    add(transportBenchmark.implementationConfigurationName, sourceSets.main.get().output)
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
tasks.withType<Test>().configureEach { jvmArgs(agronaJvmArgs) }
dependencies {
    add(agronaLab.implementationConfigurationName, "org.agrona:agrona:2.6.1")
    add(agronaLab.implementationConfigurationName, sourceSets.main.get().output)
    add(agronaTest.implementationConfigurationName, agronaLab.output)
    add(agronaTest.implementationConfigurationName, sourceSets.main.get().output)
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

tasks.register<JavaExec>("agronaQuotesDemo") {
    group = "application"
    description = "Four quote adapters feeding one Agrona consumer with graceful drain."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "org.hft.marketdata.agrona.AgronaQuotesDemo"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    jvmArgs(agronaJvmArgs)
}

// LLT-010.1 stays isolated from the domain and the other experiments.
val disruptorLab = sourceSets.create("disruptorLab")
val disruptorTest = sourceSets.create("disruptorTest")
dependencies {
    add(disruptorLab.implementationConfigurationName, "com.lmax:disruptor:4.0.0")
    add(disruptorLab.implementationConfigurationName, sourceSets.main.get().output)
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
dependencies {
    add(experiments.implementationConfigurationName, sourceSets.main.get().output)
}

val casContentionTest = sourceSets.create("casContentionTest")
dependencies {
    add(casContentionTest.implementationConfigurationName, experiments.output)
    add(casContentionTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(casContentionTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(casContentionTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testCasContention = tasks.register<Test>("testCasContention") {
    group = "verification"
    testClassesDirs = casContentionTest.output.classesDirs
    classpath = casContentionTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testCasContention) }

val abaTest = sourceSets.create("abaTest")
dependencies {
    add(abaTest.implementationConfigurationName, experiments.output)
    add(abaTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(abaTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(abaTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testAba = tasks.register<Test>("testAba") {
    group = "verification"
    testClassesDirs = abaTest.output.classesDirs
    classpath = abaTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testAba) }

// LLT-008.1: object-based test oracle and external recorder, isolated from production.
val linearizabilityTest = sourceSets.create("linearizabilityTest")
dependencies {
    add(linearizabilityTest.implementationConfigurationName, experiments.output)
    add(linearizabilityTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(linearizabilityTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(linearizabilityTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testLinearizability = tasks.register<Test>("testLinearizability") {
    group = "verification"
    description = "LLT-008.1: deterministic DFS checks and 1000 six-call Treiber histories."
    testClassesDirs = linearizabilityTest.output.classesDirs
    classpath = linearizabilityTest.runtimeClasspath
    useJUnitPlatform()
    testLogging.showStandardStreams = true
}
tasks.named("check") { dependsOn(testLinearizability) }

val backpressureTest = sourceSets.create("backpressureTest")
dependencies {
    add(backpressureTest.implementationConfigurationName, experiments.output)
    add(backpressureTest.implementationConfigurationName, sourceSets.main.get().output)
    add(backpressureTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(backpressureTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(backpressureTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testBackpressure = tasks.register<Test>("testBackpressure") {
    group = "verification"
    testClassesDirs = backpressureTest.output.classesDirs
    classpath = backpressureTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testBackpressure) }

tasks.register<JavaExec>("backpressure") {
    group = "benchmark"
    description = "LLT-009.1: 32 sequential JVMs; 5 warmup + 10 measurement trials per configuration/pass."
    classpath = experiments.runtimeClasspath
    mainClass = "org.hft.experiments.backpressure.BackpressureExperiment"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    args(providers.gradleProperty("backpressureOutputDir")
        .map { rootProject.file(it).absolutePath }
        .getOrElse(layout.buildDirectory.dir("reports/backpressure").get().asFile.absolutePath))
}

tasks.register<JavaExec>("aba") {
    group = "verification"
    description = "Runs LLT-006.2 deterministic AtomicInteger and stamped-reference ABA scenarios."
    classpath = experiments.runtimeClasspath
    mainClass = "org.hft.experiments.aba.AbaExperiment"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
}

tasks.register<JavaExec>("treiberAba") {
    group = "verification"
    description = "Runs LLT-006.3 deterministic reusable-node Treiber ABA and stamped retry."
    classpath = experiments.runtimeClasspath
    mainClass = "org.hft.experiments.treiber.TreiberAbaExperiment"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
}

tasks.register<JavaExec>("casContention") {
    group = "benchmark"
    description = "Runs LLT-006.1 fixed-work counter throughput in 36 sequential JVM forks."
    classpath = experiments.runtimeClasspath
    mainClass = "org.hft.experiments.cascontention.CasContentionExperiment"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    val output = providers.gradleProperty("casContentionOutputDir")
        .map { rootProject.file(it) }
        .orElse(layout.buildDirectory.dir("reports/cas-contention").map { it.asFile })
    doFirst {
        output.get().parentFile.mkdirs()
        args(output.get().absolutePath)
    }
}

// Instrumented MPSC is isolated from production: return local failed-CAS count to the caller.
val countedMpscDir = layout.buildDirectory.dir("generated/sources/countedMpsc")
val prepareCountedMpsc = tasks.register("prepareCountedMpsc") {
    val baseline = layout.projectDirectory.file("src/main/java/org/hft/concurrent/MpscRingBuffer.java")
    inputs.file(baseline)
    outputs.dir(countedMpscDir)
    doLast {
        var source = baseline.asFile.readText().replace("\r\n", "\n")
        fun replaceOnce(before: String, after: String) {
            check(source.indexOf(before) >= 0 && source.indexOf(before) == source.lastIndexOf(before)) {
                "MPSC instrumentation anchor changed: $before"
            }
            source = source.replace(before, after)
        }
        replaceOnce("public boolean offer(long bid, long ask) {", """
            public boolean offer(long bid, long ask) {
                return offerCounted(bid, ask) >= 0;
            }

            /** >=0: success and failed CAS count; <0: FULL, failed CAS count = -result-1. */
            public long offerCounted(long bid, long ask) {
        """.trimIndent().replace("\n", "\n    "))
        replaceOnce("long ticket;\n        do {", "long ticket;\n        long failedCas = 0;\n        boolean claimed;\n        do {")
        replaceOnce("if (ticket - consumed >= capacity) return false;",
            "if (ticket - consumed >= capacity) return -(failedCas + 1);")
        replaceOnce("} while (!PRODUCER_SEQUENCE.compareAndSet(this, ticket, ticket + 1));",
            "    claimed = PRODUCER_SEQUENCE.compareAndSet(this, ticket, ticket + 1);\n" +
            "            if (!claimed) failedCas++;\n        } while (!claimed);")
        replaceOnce("return true;", "return failedCas;")
        val output = countedMpscDir.get().file("org/hft/concurrent/MpscRingBuffer.java").asFile
        output.parentFile.mkdirs()
        output.writeText(source)
    }
}
val mpscContention = sourceSets.create("mpscContention") {
    java.srcDir(countedMpscDir)
}
tasks.named(mpscContention.compileJavaTaskName) { dependsOn(prepareCountedMpsc) }

val mpscContentionTest = sourceSets.create("mpscContentionTest")
dependencies {
    add(mpscContentionTest.implementationConfigurationName, mpscContention.output)
    add(mpscContentionTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(mpscContentionTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(mpscContentionTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testMpscContention = tasks.register<Test>("testMpscContention") {
    group = "verification"
    dependsOn(tasks.named("testClasses"))
    testClassesDirs = mpscContentionTest.output.classesDirs + sourceSets.test.get().output.classesDirs
    classpath = mpscContentionTest.runtimeClasspath + sourceSets.test.get().runtimeClasspath
    include("**/MpscRingBufferTest.class", "**/MpscContentionExperimentTest.class")
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testMpscContention) }

tasks.register<JavaExec>("mpscContention") {
    group = "benchmark"
    description = "LLT-007.2: 4 sequential JVMs, 5 warmup + 10 measured 10M-message MPSC trials each."
    classpath = mpscContention.runtimeClasspath
    mainClass = "org.hft.experiments.mpsccontention.MpscContentionExperiment"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    val output = providers.gradleProperty("mpscContentionOutputDir")
        .map { rootProject.file(it) }
        .orElse(layout.buildDirectory.dir("reports/mpsc-contention").map { it.asFile })
    doFirst {
        output.get().parentFile.mkdirs()
        args(output.get().absolutePath)
    }
}

// Experimental same-API variant: add only field annotations to the current baseline source.
val contendedSpscSource = layout.buildDirectory.file("generated/sources/contendedSpsc/org/hft/concurrent/SpscRingBuffer.java")
val prepareContendedSpsc = tasks.register("prepareContendedSpsc") {
    val baseline = layout.projectDirectory.file("src/main/java/org/hft/concurrent/SpscRingBuffer.java")
    inputs.file(baseline)
    outputs.file(contendedSpscSource)
    doLast {
        var source = baseline.asFile.readText()
            .replace("import java.util.Objects;", "import java.util.Objects;\nimport jdk.internal.vm.annotation.Contended;")
        mapOf(
            "producerSequence" to "producer",
            "cachedConsumerSequence" to "producer",
            "consumerSequence" to "consumer",
            "cachedProducerSequence" to "consumer"
        ).forEach { (field, owner) ->
            val declaration = "    private long $field;"
            check(source.contains(declaration)) { "Missing SPSC field: $field" }
            source = source.replace(declaration, "    @Contended(\"$owner\")\n$declaration")
        }
        contendedSpscSource.get().asFile.apply { parentFile.mkdirs(); writeText(source) }
    }
}
val compileContendedSpsc = tasks.register<JavaCompile>("compileContendedSpsc") {
    dependsOn(prepareContendedSpsc)
    source(contendedSpscSource)
    classpath = files()
    destinationDirectory = layout.buildDirectory.dir("classes/java/contendedSpsc")
    javaCompiler = javaToolchains.compilerFor { languageVersion = JavaLanguageVersion.of(21) }
    // javac forbids exporting internal system packages together with --release.
    // Only this experiment uses source/target 21 with a strictly JDK 21 compiler.
    options.release.unset()
    sourceCompatibility = "21"
    targetCompatibility = "21"
    options.compilerArgs.addAll(listOf("--add-exports", "java.base/jdk.internal.vm.annotation=ALL-UNNAMED"))
}
tasks.register<Test>("testContendedSpsc") {
    group = "verification"
    description = "Runs the same correctness tests with the experimental @Contended SPSC class first on classpath."
    dependsOn(compileContendedSpsc, tasks.named("testClasses"))
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = files(compileContendedSpsc.flatMap { it.destinationDirectory }) + sourceSets.test.get().runtimeClasspath
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    useJUnitPlatform()
    jvmArgs("--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED", "-XX:-RestrictContended")
}
tasks.register<Test>("testContendedSpscRestricted") {
    group = "verification"
    dependsOn(compileContendedSpsc, tasks.named("testClasses"))
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = files(compileContendedSpsc.flatMap { it.destinationDirectory }) + sourceSets.test.get().runtimeClasspath
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    useJUnitPlatform()
    jvmArgs("--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED", "-XX:+RestrictContended")
}
tasks.register<JavaCompile>("compileSpscAffinity") {
    description = "Compiles an optional Windows affinity helper using the Java 21 FFM preview API."
    source("src/affinity/java")
    classpath = files()
    destinationDirectory = layout.buildDirectory.dir("classes/java/spscAffinity")
    javaCompiler = javaToolchains.compilerFor { languageVersion = JavaLanguageVersion.of(21) }
    options.compilerArgs.add("--enable-preview")
}

// Timestamp instrumentation is isolated so the two-long throughput baseline remains reproducible.
val latencySpscSource = layout.buildDirectory.file("generated/sources/latencySpsc/org/hft/concurrent/SpscRingBuffer.java")
val prepareLatencySpsc = tasks.register("prepareLatencySpsc") {
    dependsOn(prepareContendedSpsc)
    inputs.file(contendedSpscSource)
    outputs.file(latencySpscSource)
    doLast {
        var source = contendedSpscSource.get().asFile.readText()
        fun replaceOnce(before: String, after: String) {
            check(source.indexOf(before) >= 0 && source.indexOf(before) == source.lastIndexOf(before)) {
                "Timestamp instrumentation anchor missing or ambiguous: $before"
            }
            source = source.replace(before, after)
        }
        replaceOnce("representable capacity * 2", "representable capacity * 3")
        replaceOnce("new long[capacity * 2]", "new long[capacity * 3]")
        replaceOnce("((int) producer & mask) * 2", "((int) producer & mask) * 3")
        replaceOnce("((int) consumer & mask) * 2", "((int) consumer & mask) * 3")
        replaceOnce("public boolean offer(long bid, long ask) {",
            "public boolean offer(long bid, long ask) {\n        return offer(bid, ask, 0);\n    }\n\n" +
            "    public boolean offer(long bid, long ask, long timestampNanos) {")
        replaceOnce("        entries[offset + 1] = ask;", "        entries[offset + 1] = ask;\n        entries[offset + 2] = timestampNanos;")
        replaceOnce("        target.ask = entries[offset + 1];", "        target.ask = entries[offset + 1];\n        target.timestampNanos = entries[offset + 2];")
        replaceOnce("        private long ask;", "        private long ask;\n        private long timestampNanos;")
        replaceOnce("        public long ask() { return ask; }", "        public long ask() { return ask; }\n        public long timestampNanos() { return timestampNanos; }")
        latencySpscSource.get().asFile.apply { parentFile.mkdirs(); writeText(source) }
    }
}
val compileLatencySpsc = tasks.register<JavaCompile>("compileLatencySpsc") {
    dependsOn(prepareLatencySpsc)
    source(latencySpscSource)
    classpath = files()
    destinationDirectory = layout.buildDirectory.dir("classes/java/latencySpsc")
    javaCompiler = javaToolchains.compilerFor { languageVersion = JavaLanguageVersion.of(21) }
    options.release.unset()
    sourceCompatibility = "21"
    targetCompatibility = "21"
    options.compilerArgs.addAll(listOf("--add-exports", "java.base/jdk.internal.vm.annotation=ALL-UNNAMED"))
}
val spscLatency = sourceSets.create("spscLatency")
spscLatency.compileClasspath = files(compileLatencySpsc.flatMap { it.destinationDirectory })
spscLatency.runtimeClasspath += files(compileLatencySpsc.flatMap { it.destinationDirectory })
tasks.named<JavaCompile>(spscLatency.compileJavaTaskName) { dependsOn(compileLatencySpsc) }
val spscLatencyTest = sourceSets.create("spscLatencyTest")
spscLatencyTest.compileClasspath = files(compileLatencySpsc.flatMap { it.destinationDirectory }) +
        spscLatency.output + sourceSets.test.get().compileClasspath
spscLatencyTest.runtimeClasspath = spscLatencyTest.output + files(compileLatencySpsc.flatMap { it.destinationDirectory }) +
        spscLatency.output + sourceSets.test.get().runtimeClasspath
tasks.named<JavaCompile>(spscLatencyTest.compileJavaTaskName) {
    dependsOn(compileLatencySpsc, tasks.named(spscLatency.classesTaskName))
}
tasks.register<Test>("testSpscLatency") {
    group = "verification"
    dependsOn(tasks.named(spscLatencyTest.classesTaskName), tasks.named("testClasses"))
    testClassesDirs = spscLatencyTest.output.classesDirs + sourceSets.test.get().output.classesDirs
    classpath = spscLatencyTest.runtimeClasspath
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    useJUnitPlatform()
    jvmArgs("--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED", "-XX:-RestrictContended")
}
tasks.register<JavaExec>("spscLatencyBenchmark") {
    group = "benchmark"
    description = "Runs a bounded sampled SPSC latency experiment (one load/placement per JVM)."
    classpath = spscLatency.runtimeClasspath
    mainClass = "org.hft.experiments.spsc.SpscLatencyBenchmark"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    jvmArgs("--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED", "-XX:-RestrictContended")
    systemProperty("stdout.encoding", "UTF-8")
    args(providers.gradleProperty("latencyMessages").getOrElse("10000000"),
        providers.gradleProperty("latencyWarmups").getOrElse("5"),
        providers.gradleProperty("latencyMeasurements").getOrElse("10"),
        providers.gradleProperty("latencyLoad").getOrElse("high"),
        providers.gradleProperty("latencyBatchGapNanos").getOrElse("800"),
        providers.gradleProperty("latencyOutputDir").map { rootProject.file(it).absolutePath }
            .getOrElse(layout.buildDirectory.dir("reports/spsc-latency-single").get().asFile.absolutePath))
}

listOf("spscRingBuffer" to "all", "spscRingBufferCorrectness" to "verify").forEach { (taskName, mode) ->
    tasks.register<JavaExec>(taskName) {
        group = if (mode == "verify") "verification" else "benchmark"
        description = "Runs LLT-005.1 SPSC correctness" + if (mode == "all") " and warmed throughput forks." else "."
        classpath = experiments.runtimeClasspath
        mainClass = "org.hft.experiments.spsc.SpscRingBufferExperiment"
        systemProperty("stdout.encoding", "UTF-8")
        systemProperty("stderr.encoding", "UTF-8")
        javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
        args(
            mode,
            providers.gradleProperty("spscMessages").getOrElse("10000000"),
            providers.gradleProperty("spscForks").getOrElse("3"),
            providers.gradleProperty("spscWarmups").getOrElse("3"),
            providers.gradleProperty("spscMeasurements").getOrElse("5"),
            providers.gradleProperty("spscTimeoutMillis").getOrElse("180000"),
            layout.buildDirectory.dir("reports/spsc-ring-buffer").get().asFile.absolutePath
        )
    }
}
listOf("spscRingBufferContended" to "all", "spscRingBufferContendedCorrectness" to "verify").forEach { (taskName, mode) ->
    tasks.register<JavaExec>(taskName) {
        group = if (mode == "verify") "verification" else "benchmark"
        description = "Runs the @Contended SPSC experiment with flags propagated to worker JVMs."
        dependsOn(compileContendedSpsc)
        classpath = files(compileContendedSpsc.flatMap { it.destinationDirectory }) + experiments.runtimeClasspath
        mainClass = "org.hft.experiments.spsc.SpscRingBufferExperiment"
        javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
        systemProperty("stdout.encoding", "UTF-8")
        systemProperty("stderr.encoding", "UTF-8")
        systemProperty("spsc.contended", "true")
        jvmArgs("--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED", "-XX:-RestrictContended")
        args(
            mode,
            providers.gradleProperty("spscMessages").getOrElse("10000000"),
            providers.gradleProperty("spscForks").getOrElse("3"),
            providers.gradleProperty("spscWarmups").getOrElse("3"),
            providers.gradleProperty("spscMeasurements").getOrElse("5"),
            providers.gradleProperty("spscTimeoutMillis").getOrElse("180000"),
            layout.buildDirectory.dir("reports/spsc-ring-buffer-contended").get().asFile.absolutePath
        )
    }
}
tasks.register<JavaExec>("messageSlot") {
    group = "verification"
    description = "Runs LLT-004.4: reusable SPSC slot with four VarHandle modes and external timeouts."
    classpath = experiments.runtimeClasspath
    mainClass = "org.hft.experiments.messageslot.MessageSlotExperiment"
    systemProperty("stdout.encoding", "UTF-8")
    systemProperty("stderr.encoding", "UTF-8")
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    args(
        providers.gradleProperty("messageSlotIterations").getOrElse("1000000"),
        providers.gradleProperty("messageSlotTimeoutMillis").getOrElse("30000"),
        layout.buildDirectory.dir("reports/message-slot").get().asFile.absolutePath
    )
}
tasks.register<JavaExec>("marketDataSnapshot") {
    group = "verification"
    description = "Runs LLT-004.3: separate volatile fields vs an immutable volatile quote."
    classpath = experiments.runtimeClasspath
    mainClass = "org.hft.experiments.marketdatasnapshot.MarketDataSnapshotExperiment"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    args(
        providers.gradleProperty("marketDataSnapshotUpdates").getOrElse("1000000"),
        layout.buildDirectory.dir("reports/market-data-snapshot").get().asFile.absolutePath
    )
}
tasks.register<JavaExec>("storeBuffering") {
    group = "verification"
    description = "Runs plain and volatile Store Buffering with two persistent actors per variant."
    classpath = experiments.runtimeClasspath
    mainClass = "org.hft.experiments.storebuffering.StoreBufferingExperiment"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    args(
        providers.gradleProperty("storeBufferingIterations").getOrElse("1000000"),
        layout.buildDirectory.dir("reports/store-buffering").get().asFile.absolutePath
    )
}
tasks.register<JavaExec>("messagePassing") {
    group = "verification"
    description = "Runs LLT-004.1 in isolated JVM workers with external timeouts."
    classpath = experiments.runtimeClasspath
    mainClass = "org.hft.experiments.messagepassing.MessagePassingExperiment"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    args(
        providers.gradleProperty("messagePassingIterations").getOrElse("10000"),
        providers.gradleProperty("messagePassingThreadTimeoutMillis").getOrElse("1000"),
        providers.gradleProperty("messagePassingProcessTimeoutMillis").getOrElse("120000"),
        layout.buildDirectory.dir("reports/message-passing").get().asFile.absolutePath
    )
}

// JMH has its own sources, dependencies and generated harness; test/build never run it.
val jmh = sourceSets.create("jmh")

configurations.named(jmh.implementationConfigurationName) {
    extendsFrom(configurations.implementation.get())
}

dependencies {
    add(jmh.implementationConfigurationName, sourceSets.main.get().output)
    add(jmh.implementationConfigurationName, "org.openjdk.jmh:jmh-core:1.37")
    add(jmh.annotationProcessorConfigurationName, "org.openjdk.jmh:jmh-generator-annprocess:1.37")
}

val jmhOutputDir = providers.gradleProperty("jmhOutputDir")
    .map { rootProject.file(it) }
    .orElse(layout.buildDirectory.dir("reports/jmh").map { it.asFile })

// Frozen pre-fastutil book compiled separately: production sources are never switched for A/B.
val boxedBookSources = layout.buildDirectory.dir("generated/sources/jmhBoxedBook")
val prepareBoxedBook by tasks.registering(Copy::class) {
    from(rootProject.file("docs/benchmarks/2026-10-17-orderbook-fastutil/before/OrderBook.java.txt"))
    rename { "OrderBook.java" }
    into(boxedBookSources)
}
val compileBoxedBook by tasks.registering(JavaCompile::class) {
    dependsOn(prepareBoxedBook, tasks.named("classes"))
    source(boxedBookSources)
    classpath = sourceSets.main.get().output
    destinationDirectory = layout.buildDirectory.dir("classes/java/jmhBoxedBook")
    javaCompiler = javaToolchains.compilerFor { languageVersion = JavaLanguageVersion.of(21) }
}
tasks.register<Test>("testBoxedBook") {
    group = "verification"
    description = "Runs the same correctness tests against the frozen boxed-index book."
    dependsOn(compileBoxedBook, tasks.named("testClasses"))
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = files(compileBoxedBook.flatMap { it.destinationDirectory }) + sourceSets.test.get().runtimeClasspath
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    useJUnitPlatform()
}
// Preserve the fastutil experiment without making it a production dependency.
val primitiveBookSources = layout.buildDirectory.dir("generated/sources/jmhPrimitiveBook")
val preparePrimitiveBook by tasks.registering(Copy::class) {
    from(rootProject.file("docs/benchmarks/2026-10-17-orderbook-fastutil/after/OrderBook.java.txt"))
    rename { "OrderBook.java" }
    into(primitiveBookSources)
}
val compilePrimitiveBook by tasks.registering(JavaCompile::class) {
    dependsOn(preparePrimitiveBook, tasks.named("classes"))
    source(primitiveBookSources)
    classpath = sourceSets.main.get().output + experimentalBook
    destinationDirectory = layout.buildDirectory.dir("classes/java/jmhPrimitiveBook")
    javaCompiler = javaToolchains.compilerFor { languageVersion = JavaLanguageVersion.of(21) }
}
tasks.register<Test>("testPrimitiveBook") {
    group = "verification"
    description = "Runs the same correctness tests against the preserved fastutil experiment."
    dependsOn(compilePrimitiveBook, tasks.named("testClasses"))
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = files(compilePrimitiveBook.flatMap { it.destinationDirectory }) +
            sourceSets.test.get().runtimeClasspath + experimentalBook
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    useJUnitPlatform()
}
val jmhBookVariant = providers.gradleProperty("jmhBookVariant").orElse("boxed")

tasks.register<JavaExec>("jmh") {
    group = "benchmark"
    description = "Runs selected JMH benchmarks with the GC profiler, independently of unit tests."
    dependsOn(tasks.named(jmh.classesTaskName))
    when (jmhBookVariant.get()) {
        "boxed" -> Unit
        "primitive" -> dependsOn(compilePrimitiveBook)
        else -> throw GradleException("jmhBookVariant must be boxed or primitive")
    }
    classpath = jmh.runtimeClasspath
    if (jmhBookVariant.get() == "primitive") {
        classpath = files(compilePrimitiveBook.flatMap { it.destinationDirectory }) + classpath + experimentalBook
    }
    mainClass = "org.openjdk.jmh.Main"
    javaLauncher = javaToolchains.launcherFor {
        languageVersion = JavaLanguageVersion.of(21)
    }
    workingDir(rootProject.projectDir)
    doFirst {
        val outputDir = jmhOutputDir.get()
        outputDir.mkdirs()
        args = listOf(
            providers.gradleProperty("jmhInclude").getOrElse("org.hft.benchmarks.ArraySumBenchmark.*"),
            "-prof", "gc",
            "-rf", "json", "-rff", outputDir.resolve("results.json").absolutePath,
            "-o", outputDir.resolve("jmh.txt").absolutePath,
            "-foe", "true"
        )
        // Pass diagnostics to the measured forks, not just to Gradle or the JMH runner.
        providers.gradleProperty("jmhJvmArgs").orNull?.let {
            args("-jvmArgsAppend", it)
        }
        providers.gradleProperty("jmhJfrConfig").orNull?.let { config ->
            args("-prof", "jfr:dir=${outputDir.absolutePath};configName=${rootProject.file(config).absolutePath};stackDepth=64;postProcessor=org.hft.benchmarks.PreserveJfrFork")
        }
    }
}

// LLT-011.1: compiler diagnostics are opt-in and never run during build/test.
val jitLab = sourceSets.create("jitLab")
tasks.register<JavaExec>("jitCompilationLab") {
    group = "verification"
    description = "Runs the isolated Tiered JIT / OSR / receiver profile experiment."
    classpath = jitLab.runtimeClasspath
    mainClass = "org.hft.experiments.jit.JitCompilationLab"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
}
val jitLabTest = sourceSets.create("jitLabTest")
dependencies {
    add(jitLabTest.implementationConfigurationName, jitLab.output)
    add(jitLabTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(jitLabTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(jitLabTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testJitLab = tasks.register<Test>("testJitLab") {
    group = "verification"
    testClassesDirs = jitLabTest.output.classesDirs
    classpath = jitLabTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testJitLab) }

// LLT-012.1/012.2: timing runs execute directly in Linux, outside Gradle/build.
val schedulerLab = sourceSets.create("schedulerLab")
val schedulerLabTest = sourceSets.create("schedulerLabTest")
configurations.named(schedulerLab.implementationConfigurationName) {
    extendsFrom(configurations.implementation.get())
}
configurations.named(schedulerLabTest.implementationConfigurationName) {
    extendsFrom(configurations.implementation.get())
}
dependencies {
    add(schedulerLab.implementationConfigurationName, sourceSets.main.get().output)
    add(schedulerLabTest.implementationConfigurationName, sourceSets.main.get().output)
    add(jmh.implementationConfigurationName, schedulerLab.output)
    add(schedulerLabTest.implementationConfigurationName, schedulerLab.output)
    add(schedulerLabTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(schedulerLabTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(schedulerLabTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testSchedulerLab = tasks.register<Test>("testSchedulerLab") {
    group = "verification"
    testClassesDirs = schedulerLabTest.output.classesDirs
    classpath = schedulerLabTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testSchedulerLab) }

tasks.register("prepareNettyUdpComparison") {
    group = "benchmark"
    dependsOn(tasks.named(schedulerLab.classesTaskName))
    doLast {
        layout.buildDirectory.file("netty-udp-classpath.txt").get().asFile
            .writeText(schedulerLab.runtimeClasspath.asPath)
        layout.buildDirectory.file("netty-udp-java.txt").get().asFile.writeText(
            javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
                .get().executablePath.asFile.absolutePath)
    }
}

// Readable NIO examples, independent of measurement harnesses.
val nioExamples = sourceSets.create("nioExamples")
val nioExamplesTest = sourceSets.create("nioExamplesTest")
dependencies {
    add(nioExamples.implementationConfigurationName, sourceSets.main.get().output)
    add(nioExamplesTest.implementationConfigurationName, sourceSets.main.get().output)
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

// LLT-017.1: code generator has its own dependency graph, never a codec runtime dependency.
val sbeTool = configurations.create("sbeTool") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val sbeGenerated = layout.buildDirectory.dir("generated/sources/sbe")
val generateSbe = tasks.register<JavaExec>("generateSbe") {
    group = "code generation"
    classpath = sbeTool
    mainClass = "uk.co.real_logic.sbe.SbeTool"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    val schemas = files("src/sbe/schema/market-event-v0.xml", "src/sbe/schema/market-event-v1.xml")
    inputs.files(schemas)
    outputs.dir(sbeGenerated)
    systemProperty("sbe.target.language", "Java")
    systemProperty("sbe.output.dir", sbeGenerated.get().asFile.absolutePath)
    systemProperty("sbe.validation.stop.on.error", "true")
    args(schemas.files.map { it.absolutePath })
}
val sbeLab = sourceSets.create("sbeLab") { java.srcDir(sbeGenerated) }
val sbeTest = sourceSets.create("sbeTest")
val sbeJmh = sourceSets.create("sbeJmh")
tasks.named(sbeLab.compileJavaTaskName) { dependsOn(generateSbe) }
dependencies {
    add(sbeTool.name, "uk.co.real-logic:sbe-tool:1.40.2")
    add(sbeLab.implementationConfigurationName, "org.agrona:agrona:2.4.0") { version { strictly("2.4.0") } }
    add(sbeLab.implementationConfigurationName, "io.aeron:aeron-client:1.50.4")
    add(sbeLab.implementationConfigurationName, "io.aeron:aeron-driver:1.50.4")
    add(sbeTest.implementationConfigurationName, sbeLab.output)
    add(sbeTest.implementationConfigurationName, sbeLab.runtimeClasspath)
    add(sbeTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(sbeTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(sbeTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
    add(sbeJmh.implementationConfigurationName, sbeLab.output)
    add(sbeJmh.implementationConfigurationName, sbeLab.runtimeClasspath)
    add(sbeJmh.implementationConfigurationName, "org.openjdk.jmh:jmh-core:1.37")
    add(sbeJmh.annotationProcessorConfigurationName, "org.openjdk.jmh:jmh-generator-annprocess:1.37")
}
val verifySbeDependencies = tasks.register("verifySbeDependencies") {
    group = "verification"
    doLast {
        val report = StringBuilder()
        listOf("sbeTool" to "2.6.1", sbeLab.compileClasspathConfigurationName to "2.4.0",
            sbeLab.runtimeClasspathConfigurationName to "2.4.0", sbeTest.runtimeClasspathConfigurationName to "2.4.0",
            sbeJmh.runtimeClasspathConfigurationName to "2.4.0", aeronExamples.runtimeClasspathConfigurationName to "2.4.0",
            aeronLab.runtimeClasspathConfigurationName to "2.4.0", aeronTest.runtimeClasspathConfigurationName to "2.4.0")
            .forEach { (name, expectedAgrona) ->
                // Inspect the effective classpath, including file-collection dependencies used by existing labs.
                val jars = configurations.getByName(name).files.filter { it.extension == "jar" }.map { it.name }.distinct().sorted()
                check(jars.filter { it.startsWith("agrona-") } == listOf("agrona-$expectedAgrona.jar")) {
                    "Unexpected Agrona resolution in $name: $jars"
                }
                check(name == "sbeTool" || jars.none { it.startsWith("sbe-tool-") }) { "Generator leaked into $name" }
                report.append("[$name]\n").append(jars.joinToString("\n")).append("\n\n")
            }
        val output = layout.buildDirectory.file("reports/sbe/dependencies.txt").get().asFile
        output.parentFile.mkdirs()
        output.writeText(report.toString())
        logger.lifecycle("SBE tool Agrona 2.6.1; codec/tests/JMH and existing Aeron Agrona 2.4.0 verified")
    }
}
val testSbe = tasks.register<Test>("testSbe") {
    group = "verification"
    testClassesDirs = sbeTest.output.classesDirs
    classpath = sbeTest.runtimeClasspath
    useJUnitPlatform()
    jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED")
}
tasks.named("check") { dependsOn(testSbe, verifySbeDependencies) }
tasks.register<JavaExec>("sbeIpcSmoke") {
    classpath = sbeLab.runtimeClasspath
    mainClass = "org.hft.experiments.sbe.SbeIpcSmoke"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED")
}
tasks.register<JavaExec>("sbeJmh") {
    group = "benchmark"
    dependsOn(tasks.named(sbeJmh.classesTaskName), verifySbeDependencies)
    classpath = sbeJmh.runtimeClasspath
    mainClass = "org.openjdk.jmh.Main"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    workingDir(rootProject.projectDir)
    doFirst {
        val output = rootProject.file(providers.gradleProperty("sbeJmhOutputDir")
            .getOrElse("docs/experiments/sbe-codec/jmh-local-new"))
        check(!output.exists()) { "Use a new sbeJmhOutputDir" }
        output.mkdirs()
        args("org.hft.benchmarks.sbe.SbeDecodeBenchmark.*", "-prof", "gc", "-foe", "true",
            "-jvmArgsAppend", "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
            "-rf", "json", "-rff", output.resolve("results.json").absolutePath,
            "-o", output.resolve("jmh.txt").absolutePath)
    }
}
