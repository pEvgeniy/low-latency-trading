import org.gradle.api.tasks.SourceSetContainer
import org.gradle.jvm.toolchain.JavaToolchainService

val sourceSets = extensions.getByType<SourceSetContainer>()
val javaToolchains = extensions.getByType<JavaToolchainService>()


// Standalone concurrency experiments; execution is separate, selected correctness tests join check.
val experiments = sourceSets.create("experiments")
dependencies {
    add(experiments.implementationConfigurationName, sourceSets.getByName("main").runtimeClasspath)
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
    add(backpressureTest.implementationConfigurationName, sourceSets.getByName("main").runtimeClasspath)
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
