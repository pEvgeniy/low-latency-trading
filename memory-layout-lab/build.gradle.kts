plugins {
    application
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

dependencies {
    implementation("org.openjdk.jol:jol-core:0.17")
    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }

tasks.register<JavaExec>("eventStoreDiagnostics") {
    group = "verification"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "org.hft.experiments.eventstore.EventStoreDiagnostics"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
}

val jmh = sourceSets.create("jmh")
dependencies {
    add(jmh.implementationConfigurationName, sourceSets.main.get().output)
    add(jmh.implementationConfigurationName, "org.openjdk.jmh:jmh-core:1.37")
    add(jmh.annotationProcessorConfigurationName, "org.openjdk.jmh:jmh-generator-annprocess:1.37")
}
tasks.register<JavaExec>("eventStoreJmh") {
    group = "benchmark"
    description = "Single-thread heap/off-heap event storage comparison; separate from build."
    classpath = jmh.runtimeClasspath
    mainClass = "org.openjdk.jmh.Main"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    val output = providers.gradleProperty("eventStoreOutputDir")
        .getOrElse("docs/benchmarks/event-storage/run-001")
    val outputDir = rootProject.file(output)
    doFirst {
        require(!outputDir.resolve("results.json").exists()) { "Use a new eventStoreOutputDir" }
        outputDir.mkdirs()
    }
    args("EventStoreBenchmark", "-prof", "gc", "-rf", "json",
        "-rff", outputDir.resolve("results.json").absolutePath,
        "-o", outputDir.resolve("jmh.txt").absolutePath)
}

application {
    mainClass = "org.hft.experiments.layout.LayoutDemo"
}

// Inspect the actual SPSC class without adding JOL to its production dependencies.
val spscLayout = sourceSets.create("spscLayout")
dependencies {
    add(spscLayout.implementationConfigurationName, "org.openjdk.jol:jol-core:0.17")
    add(spscLayout.implementationConfigurationName, project(":trading-orderbook"))
}
tasks.register<JavaExec>("spscLayout") {
    group = "verification"
    description = "Prints the current SpscRingBuffer layout using JOL, without modifying it."
    classpath = spscLayout.runtimeClasspath
    mainClass = "org.hft.experiments.layout.SpscLayoutDemo"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    args(layout.buildDirectory.dir("reports/spsc-layout").get().asFile.absolutePath)
}

listOf("spscContendedLayout" to true, "spscContendedLayoutRestricted" to false).forEach { (taskName, enabled) ->
    tasks.register<JavaExec>(taskName) {
        group = "verification"
        description = "Inspects the @Contended SPSC variant; padding enabled=$enabled."
        dependsOn(":trading-orderbook:compileContendedSpsc")
        classpath = files(project(":trading-orderbook").layout.buildDirectory.dir("classes/java/contendedSpsc")) +
                spscLayout.runtimeClasspath
        mainClass = "org.hft.experiments.layout.SpscLayoutDemo"
        javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
        jvmArgs("--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED")
        if (enabled) jvmArgs("-XX:-RestrictContended")
        args(layout.buildDirectory.dir("reports/" + if (enabled) "spsc-contended-layout" else "spsc-contended-layout-restricted")
            .get().asFile.absolutePath)
    }
}
