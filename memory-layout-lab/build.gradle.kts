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
