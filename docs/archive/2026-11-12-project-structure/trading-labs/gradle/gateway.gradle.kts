import org.gradle.api.tasks.SourceSetContainer

val sourceSets = extensions.getByType<SourceSetContainer>()
val riskLab = sourceSets.getByName("riskLab")
val fixLab = sourceSets.getByName("fixLab")
val gatewayLab = sourceSets.create("gatewayLab") { java.srcDir("../trading-simulation/components/gateway") }
val gatewayTest = sourceSets.create("gatewayTest") { java.srcDir("gateway/src/test/java") }
dependencies {
    add(gatewayLab.implementationConfigurationName, riskLab.output)
    add(gatewayLab.implementationConfigurationName, fixLab.output)
    add(gatewayTest.implementationConfigurationName, gatewayLab.output)
    add(gatewayTest.implementationConfigurationName, riskLab.output)
    add(gatewayTest.implementationConfigurationName, fixLab.output)
    add(gatewayTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(gatewayTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(gatewayTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
tasks.register<Test>("testGatewayControl") {
    group = "verification"
    description = "Fail-closed gateway control, deterministic token bucket, kill and reconciliation."
    testClassesDirs = gatewayTest.output.classesDirs
    classpath = gatewayTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn("testGatewayControl") }
