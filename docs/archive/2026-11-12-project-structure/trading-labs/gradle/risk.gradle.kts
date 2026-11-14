import org.gradle.api.tasks.SourceSetContainer

val sourceSets = extensions.getByType<SourceSetContainer>()
val fixLab = sourceSets.getByName("fixLab")
val riskLab = sourceSets.create("riskLab") { java.srcDir("../trading-simulation/components/risk") }
val riskTest = sourceSets.create("riskTest") { java.srcDir("risk/src/test/java") }
dependencies {
    add(riskLab.implementationConfigurationName, fixLab.output)
    add(riskTest.implementationConfigurationName, riskLab.output)
    add(riskTest.implementationConfigurationName, fixLab.output)
    add(riskTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(riskTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(riskTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
tasks.register<Test>("testRisk") {
    group = "verification"
    description = "Fixed-point pre-trade risk, atomic reservations and lifecycle accounting."
    testClassesDirs = riskTest.output.classesDirs
    classpath = riskTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn("testRisk") }
