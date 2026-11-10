import org.gradle.api.tasks.SourceSetContainer
import org.gradle.jvm.toolchain.JavaToolchainService

val sourceSets = extensions.getByType<SourceSetContainer>()
val javaToolchains = extensions.getByType<JavaToolchainService>()

val aeronExamples = sourceSets.getByName("aeronExamples")
val aeronLab = sourceSets.getByName("aeronLab")
val aeronTest = sourceSets.getByName("aeronTest")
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
    val schemas = files("transport/sbe/schema/market-event-v0.xml", "transport/sbe/schema/market-event-v1.xml",
        "transport/book-pipeline/schema/l3-event.xml")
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
val bookPipeline = sourceSets.create("bookPipeline") {
    java.srcDir("transport/book-pipeline/src/main/java")
}
val bookPipelineTest = sourceSets.create("bookPipelineTest") {
    java.srcDir("transport/book-pipeline/src/test/java")
}
val bookPipelineMetrics = sourceSets.create("bookPipelineMetrics") {
    java.srcDir("transport/book-pipeline/src/metrics/java")
    // Reuse the existing Windows affinity adapter; do not duplicate native bindings.
    java.srcDir("transport/aeron/src/lab/java")
    java.include("org/hft/experiments/aeron/WorkerAffinity.java", "org/hft/experiments/aeron/BookPipeline*.java")
}
val bookPipelineMetricsTest = sourceSets.create("bookPipelineMetricsTest") {
    java.srcDir("transport/book-pipeline/src/metricsTest/java")
}
tasks.named(sbeLab.compileJavaTaskName) { dependsOn(generateSbe) }
dependencies {
    add(bookPipelineMetrics.implementationConfigurationName, bookPipeline.output)
    add(bookPipelineMetrics.implementationConfigurationName, bookPipeline.runtimeClasspath)
    add(bookPipelineMetrics.implementationConfigurationName, "net.java.dev.jna:jna:5.17.0")
    add(bookPipelineMetricsTest.implementationConfigurationName, bookPipelineMetrics.output)
    add(bookPipelineMetricsTest.implementationConfigurationName, bookPipelineMetrics.runtimeClasspath)
    add(bookPipelineMetricsTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(bookPipelineMetricsTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(bookPipelineMetricsTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
    add(bookPipeline.implementationConfigurationName, sbeLab.output)
    add(bookPipeline.implementationConfigurationName, sbeLab.runtimeClasspath)
    add(bookPipeline.implementationConfigurationName, project(":trading-orderbook"))
    // Only the existing queue is used; do not import the quote pipeline's Agrona 2.6.1.
    add(bookPipeline.implementationConfigurationName, project(":trading-market-data")) { isTransitive = false }
    add(bookPipelineTest.implementationConfigurationName, bookPipeline.output)
    add(bookPipelineTest.implementationConfigurationName, bookPipeline.runtimeClasspath)
    add(bookPipelineTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(bookPipelineTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(bookPipelineTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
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
            .plus(listOf(bookPipeline.compileClasspathConfigurationName to "2.4.0",
                bookPipeline.runtimeClasspathConfigurationName to "2.4.0",
                bookPipelineTest.runtimeClasspathConfigurationName to "2.4.0",
                bookPipelineMetrics.compileClasspathConfigurationName to "2.4.0",
                bookPipelineMetrics.runtimeClasspathConfigurationName to "2.4.0",
                bookPipelineMetricsTest.runtimeClasspathConfigurationName to "2.4.0"))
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

val testBookPipeline = tasks.register<Test>("testBookPipeline") {
    group = "verification"
    testClassesDirs = bookPipelineTest.output.classesDirs
    classpath = bookPipelineTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testBookPipeline) }
val testBookPipelineMetrics = tasks.register<Test>("testBookPipelineMetrics") {
    group = "verification"
    testClassesDirs = bookPipelineMetricsTest.output.classesDirs
    classpath = bookPipelineMetricsTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testBookPipelineMetrics) }
tasks.register("prepareBookPipelineMetrics") {
    dependsOn(tasks.named(bookPipelineMetrics.classesTaskName), verifySbeDependencies)
    doLast {
        layout.buildDirectory.file("book-pipeline-classpath.txt").get().asFile
            .writeText(bookPipelineMetrics.runtimeClasspath.asPath)
        layout.buildDirectory.file("book-pipeline-java.txt").get().asFile.writeText(
            javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
                .get().executablePath.asFile.absolutePath)
    }
}
tasks.register<JavaExec>("bookPipelineDemo") {
    group = "application"
    classpath = bookPipeline.runtimeClasspath
    mainClass = "org.hft.experiments.pipeline.BookPipelineDemo"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED")
}

tasks.register<JavaExec>("multicastSmoke") {
    group = "verification"
    description = "Optional interface-dependent 1 publisher / 2 subscribers multicast smoke"
    classpath = bookPipeline.runtimeClasspath
    mainClass = "org.hft.experiments.pipeline.MulticastSmoke"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED")
    args(providers.gradleProperty("multicastInterface").getOrElse(""))
}
tasks.register<JavaExec>("recoverySmoke") {
    group = "verification"
    classpath = bookPipeline.runtimeClasspath
    mainClass = "org.hft.experiments.pipeline.RecoverySmoke"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED")
}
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
