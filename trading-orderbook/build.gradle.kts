plugins {
    java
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
    add(experimentalBook.name, "it.unimi.dsi:fastutil:8.5.18")
    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

// Standalone concurrency experiments; excluded from production and normal build/test runs.
val experiments = sourceSets.create("experiments")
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
