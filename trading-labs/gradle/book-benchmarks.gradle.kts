import org.gradle.api.tasks.SourceSetContainer
import org.gradle.jvm.toolchain.JavaToolchainService

val sourceSets = extensions.getByType<SourceSetContainer>()
val javaToolchains = extensions.getByType<JavaToolchainService>()

val experimentalBook = configurations.create("experimentalBook") {
    isCanBeConsumed = false
    isCanBeResolved = true
}


dependencies { add(experimentalBook.name, "it.unimi.dsi:fastutil:8.5.18") }

// JMH has its own sources, dependencies and generated harness; test/build never run it.
val bookJmh = sourceSets.create("bookJmh") { java.setSrcDirs(listOf("src/jmh/java")) }

configurations.named(bookJmh.implementationConfigurationName) {
    extendsFrom(configurations.getByName("implementation"))
}

dependencies {
    add(bookJmh.implementationConfigurationName, sourceSets.getByName("main").output)
    add(bookJmh.implementationConfigurationName, "org.openjdk.jmh:jmh-core:1.37")
    add(bookJmh.annotationProcessorConfigurationName, "org.openjdk.jmh:jmh-generator-annprocess:1.37")
}

val jmhOutputDir = providers.gradleProperty("jmhOutputDir")
    .map { rootProject.file(it) }
    .orElse(layout.buildDirectory.dir("reports/book-jmh").map { it.asFile })

// Frozen pre-fastutil book compiled separately: production sources are never switched for A/B.
val boxedBookSources = layout.buildDirectory.dir("generated/sources/jmhBoxedBook")
val prepareBoxedBook = tasks.register<Copy>("prepareBoxedBook") {
    from(rootProject.file("docs/benchmarks/2026-10-17-orderbook-fastutil/before/OrderBook.java.txt"))
    rename { "OrderBook.java" }
    filter { line: String -> line.replace("package org.hft.orderbook;", "package org.hft.experiments.orderbook;") }
    into(boxedBookSources)
}
val compileBoxedBook = tasks.register<JavaCompile>("compileBoxedBook") {
    dependsOn(prepareBoxedBook, tasks.named("classes"))
    source(boxedBookSources)
    classpath = sourceSets.getByName("main").output
    destinationDirectory = layout.buildDirectory.dir("classes/java/jmhBoxedBook")
    javaCompiler = javaToolchains.compilerFor { languageVersion = JavaLanguageVersion.of(21) }
}
tasks.register<Test>("testBoxedBook") {
    group = "verification"
    description = "Runs the same correctness tests against the frozen boxed-index book."
    dependsOn(compileBoxedBook, tasks.named("testClasses"))
    testClassesDirs = sourceSets.getByName("test").output.classesDirs
    classpath = files(compileBoxedBook.flatMap { it.destinationDirectory }) + sourceSets.getByName("test").runtimeClasspath
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    useJUnitPlatform()
    include("org/hft/experiments/orderbook/**")
}
// Preserve the fastutil experiment without making it a production dependency.
val primitiveBookSources = layout.buildDirectory.dir("generated/sources/jmhPrimitiveBook")
val preparePrimitiveBook = tasks.register<Copy>("preparePrimitiveBook") {
    from(rootProject.file("docs/benchmarks/2026-10-17-orderbook-fastutil/after/OrderBook.java.txt"))
    rename { "OrderBook.java" }
    filter { line: String -> line.replace("package org.hft.orderbook;", "package org.hft.experiments.orderbook;") }
    into(primitiveBookSources)
}
val compilePrimitiveBook = tasks.register<JavaCompile>("compilePrimitiveBook") {
    dependsOn(preparePrimitiveBook, tasks.named("classes"))
    source(primitiveBookSources)
    classpath = sourceSets.getByName("main").output + experimentalBook
    destinationDirectory = layout.buildDirectory.dir("classes/java/jmhPrimitiveBook")
    javaCompiler = javaToolchains.compilerFor { languageVersion = JavaLanguageVersion.of(21) }
}
tasks.register<Test>("testPrimitiveBook") {
    group = "verification"
    description = "Runs the same correctness tests against the preserved fastutil experiment."
    dependsOn(compilePrimitiveBook, tasks.named("testClasses"))
    testClassesDirs = sourceSets.getByName("test").output.classesDirs
    classpath = files(compilePrimitiveBook.flatMap { it.destinationDirectory }) +
            sourceSets.getByName("test").runtimeClasspath + experimentalBook
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    useJUnitPlatform()
    include("org/hft/experiments/orderbook/**")
}
val jmhBookVariant = providers.gradleProperty("jmhBookVariant").orElse("boxed")

tasks.register<JavaExec>("bookJmh") {
    group = "benchmark"
    description = "Runs selected JMH benchmarks with the GC profiler, independently of unit tests."
    dependsOn(tasks.named(bookJmh.classesTaskName))
    when (jmhBookVariant.get()) {
        "boxed" -> Unit
        "primitive" -> dependsOn(compilePrimitiveBook)
        else -> throw GradleException("jmhBookVariant must be boxed or primitive")
    }
    classpath = bookJmh.runtimeClasspath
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
            providers.gradleProperty("jmhInclude").getOrElse("org.hft.benchmarks.OrderBook.*"),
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
