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

dependencies {
    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

// JMH has its own sources, dependencies and generated harness; test/build never run it.
val jmh = sourceSets.create("jmh")

dependencies {
    add(jmh.implementationConfigurationName, sourceSets.main.get().output)
    add(jmh.implementationConfigurationName, "org.openjdk.jmh:jmh-core:1.37")
    add(jmh.annotationProcessorConfigurationName, "org.openjdk.jmh:jmh-generator-annprocess:1.37")
}

val jmhOutputDir = providers.gradleProperty("jmhOutputDir")
    .map { rootProject.file(it) }
    .orElse(layout.buildDirectory.dir("reports/jmh").map { it.asFile })

tasks.register<JavaExec>("jmh") {
    group = "benchmark"
    description = "Runs selected JMH benchmarks with the GC profiler, independently of unit tests."
    dependsOn(tasks.named(jmh.classesTaskName))
    classpath = jmh.runtimeClasspath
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
    }
}
