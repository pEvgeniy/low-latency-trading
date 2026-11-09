import org.gradle.api.tasks.SourceSetContainer
import org.gradle.jvm.toolchain.JavaToolchainService

val sourceSets = extensions.getByType<SourceSetContainer>()
val javaToolchains = extensions.getByType<JavaToolchainService>()

// Instrumented MPSC is isolated from production: return local failed-CAS count to the caller.
val countedMpscDir = layout.buildDirectory.dir("generated/sources/countedMpsc")
val prepareCountedMpsc = tasks.register("prepareCountedMpsc") {
    val baseline = layout.projectDirectory.file("../trading-market-data/src/main/java/org/hft/concurrent/MpscRingBuffer.java")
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
    dependsOn(tasks.named("queueBaselineTestClasses"))
    testClassesDirs = mpscContentionTest.output.classesDirs + sourceSets.getByName("queueBaselineTest").output.classesDirs
    classpath = mpscContentionTest.runtimeClasspath + sourceSets.getByName("queueBaselineTest").runtimeClasspath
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
    val baseline = layout.projectDirectory.file("../trading-market-data/src/main/java/org/hft/concurrent/SpscRingBuffer.java")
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
    dependsOn(compileContendedSpsc, tasks.named("queueBaselineTestClasses"))
    testClassesDirs = sourceSets.getByName("queueBaselineTest").output.classesDirs
    classpath = files(compileContendedSpsc.flatMap { it.destinationDirectory }) + sourceSets.getByName("queueBaselineTest").runtimeClasspath
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    useJUnitPlatform()
    jvmArgs("--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED", "-XX:-RestrictContended")
}
tasks.register<Test>("testContendedSpscRestricted") {
    group = "verification"
    dependsOn(compileContendedSpsc, tasks.named("queueBaselineTestClasses"))
    testClassesDirs = sourceSets.getByName("queueBaselineTest").output.classesDirs
    classpath = files(compileContendedSpsc.flatMap { it.destinationDirectory }) + sourceSets.getByName("queueBaselineTest").runtimeClasspath
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    useJUnitPlatform()
    jvmArgs("--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED", "-XX:+RestrictContended")
}
tasks.register<JavaCompile>("compileSpscAffinity") {
    description = "Compiles an optional Windows affinity helper using the Java 21 FFM preview API."
    source("concurrency/queues/src/affinity/java")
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
        spscLatency.output + sourceSets.getByName("queueBaselineTest").compileClasspath
spscLatencyTest.runtimeClasspath = spscLatencyTest.output + files(compileLatencySpsc.flatMap { it.destinationDirectory }) +
        spscLatency.output + sourceSets.getByName("queueBaselineTest").runtimeClasspath
tasks.named<JavaCompile>(spscLatencyTest.compileJavaTaskName) {
    dependsOn(compileLatencySpsc, tasks.named(spscLatency.classesTaskName))
}
tasks.register<Test>("testSpscLatency") {
    group = "verification"
    dependsOn(tasks.named(spscLatencyTest.classesTaskName), tasks.named("queueBaselineTestClasses"))
    testClassesDirs = spscLatencyTest.output.classesDirs + sourceSets.getByName("queueBaselineTest").output.classesDirs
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

val experiments = sourceSets.getByName("experiments")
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
