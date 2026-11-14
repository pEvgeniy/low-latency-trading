import org.gradle.api.tasks.SourceSetContainer

val sourceSets = extensions.getByType<SourceSetContainer>()
val fixLab = sourceSets.create("fixLab") { java.srcDir("../trading-simulation/components/fix") }
val fixTest = sourceSets.create("fixTest") { java.srcDir("transport/fix/src/test/java") }
dependencies {
    add(fixTest.implementationConfigurationName, fixLab.output)
    add(fixTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(fixTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(fixTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testFix = tasks.register<Test>("testFix") {
    group = "verification"
    description = "FIX 4.4 application-level own-order lifecycle correctness; no session engine."
    testClassesDirs = fixTest.output.classesDirs
    classpath = fixTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testFix) }
tasks.register<JavaExec>("fixLifecycleDemo") {
    group = "application"
    description = "Deterministic cancel/fill race through the logical FIX adapter and mock exchange."
    classpath = fixLab.runtimeClasspath
    mainClass.set("org.hft.experiments.fix.StrategySimulator")
}
