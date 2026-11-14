import org.gradle.api.tasks.SourceSetContainer
import org.gradle.jvm.toolchain.JavaToolchainService

val sourceSets = extensions.getByType<SourceSetContainer>()
val javaToolchains = extensions.getByType<JavaToolchainService>()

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
    extendsFrom(configurations.getByName("implementation"))
}
configurations.named(schedulerLabTest.implementationConfigurationName) {
    extendsFrom(configurations.getByName("implementation"))
}
dependencies {
    add(schedulerLab.implementationConfigurationName, sourceSets.getByName("main").runtimeClasspath)
    add(schedulerLabTest.implementationConfigurationName, sourceSets.getByName("main").runtimeClasspath)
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
