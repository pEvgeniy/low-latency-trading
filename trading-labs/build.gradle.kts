plugins { java }

repositories { mavenCentral() }
java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }
tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 21
}
dependencies {
    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }

// Shared runtime for labs that exercise the baseline components. Aeron/SBE do not inherit it.
dependencies {
    implementation(project(":trading-orderbook"))
    implementation(project(":trading-market-data"))
    implementation("com.lmax:disruptor:4.0.0")
    implementation("org.agrona:agrona:2.6.1")
    implementation("io.netty:netty-transport:4.2.20.Final")
}
// Recompile baseline queue tests for instrumented variants; baseline execution belongs to market-data.
val queueBaselineTest = sourceSets.create("queueBaselineTest") {
    java.srcDir("../trading-market-data/src/test/java")
    java.include("org/hft/concurrent/**")
}
configurations.named(queueBaselineTest.implementationConfigurationName) {
    extendsFrom(configurations.testImplementation.get(), configurations.implementation.get())
}
configurations.named(queueBaselineTest.runtimeOnlyConfigurationName) {
    extendsFrom(configurations.testRuntimeOnly.get())
}
tasks.withType<Test>().configureEach {
    jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
        "--add-opens=java.base/java.util.zip=ALL-UNNAMED")
}

apply(from = "gradle/transports.gradle.kts")
apply(from = "gradle/itch.gradle.kts")
apply(from = "gradle/fix.gradle.kts")
apply(from = "gradle/ouch.gradle.kts")
apply(from = "gradle/risk.gradle.kts")
apply(from = "gradle/gateway.gradle.kts")
apply(from = "gradle/matching.gradle.kts")
apply(from = "gradle/strategy.gradle.kts")
apply(from = "gradle/concurrency.gradle.kts")
apply(from = "gradle/queue-variants.gradle.kts")
apply(from = "gradle/system.gradle.kts")
apply(from = "gradle/sbe.gradle.kts")
apply(from = "gradle/jmh.gradle.kts")

// Physical directories follow topics; source-set names preserve dependency/version isolation.
val sourceLocations = mapOf(
    "experiments" to listOf("concurrency/jmm/src/experiments/java"),
    "abaTest" to listOf("concurrency/jmm/src/abaTest/java"),
    "backpressureTest" to listOf("concurrency/jmm/src/backpressureTest/java"),
    "casContentionTest" to listOf("concurrency/jmm/src/casContentionTest/java"),
    "linearizabilityTest" to listOf("concurrency/jmm/src/linearizabilityTest/java"),
    "mpscContention" to listOf("concurrency/queues/src/mpscContention/java"),
    "mpscContentionTest" to listOf("concurrency/queues/src/mpscContentionTest/java"),
    "spscLatency" to listOf("concurrency/queues/src/spscLatency/java"),
    "spscLatencyTest" to listOf("concurrency/queues/src/spscLatencyTest/java"),
    "agronaLab" to listOf("concurrency/agrona/src/lab/java"),
    "agronaTest" to listOf("concurrency/agrona/src/test/java"),
    "disruptorLab" to listOf("concurrency/disruptor/src/lab/java"),
    "disruptorTest" to listOf("concurrency/disruptor/src/test/java"),
    "jctoolsLab" to listOf("concurrency/jctools/src/lab/java"),
    "jctoolsTest" to listOf("concurrency/jctools/src/test/java"),
    "transportBenchmark" to listOf("transport/comparison/src/main/java"),
    "transportBenchmarkTest" to listOf("transport/comparison/src/test/java"),
    "aeronExamples" to listOf("transport/aeron/src/examples/java"),
    "aeronLab" to listOf("transport/aeron/src/lab/java"),
    "aeronTest" to listOf("transport/aeron/src/test/java"),
    "nioExamples" to listOf("transport/nio/src/examples/java"),
    "nioExamplesTest" to listOf("transport/nio/src/examplesTest/java"),
    "nettyExamples" to listOf("transport/netty/src/examples/java"),
    "nettyExamplesTest" to listOf("transport/netty/src/examplesTest/java"),
    "sbeLab" to listOf("transport/sbe/src/lab/java"),
    "sbeTest" to listOf("transport/sbe/src/test/java"),
    "sbeJmh" to listOf("transport/sbe/src/jmh/java"),
    "jitLab" to listOf("jvm/jit/src/main/java"),
    "jitLabTest" to listOf("jvm/jit/src/test/java"),
    "schedulerLab" to listOf("jvm/system/src/main/java", "transport/network/src/main/java"),
    "schedulerLabTest" to listOf("jvm/system/src/test/java", "transport/network/src/test/java"),
    "jmh" to listOf("jvm/benchmarks/src/jmh/java", "transport/network/src/jmh/java")
)
sourceLocations.forEach { (name, directories) ->
    sourceSets.named(name) {
        java.setSrcDirs(directories)
        // Generated variant sources stay additional roots.
        if (name == "mpscContention") java.srcDir(layout.buildDirectory.dir("generated/sources/countedMpsc"))
        if (name == "sbeLab") java.srcDir(layout.buildDirectory.dir("generated/sources/sbe"))
    }
}
