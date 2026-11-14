import org.gradle.api.tasks.SourceSetContainer

val sourceSets = extensions.getByType<SourceSetContainer>()
val strategyLab = sourceSets.create("strategyLab") { java.srcDir("../trading-simulation/components/strategy") }
val strategyTest = sourceSets.create("strategyTest") { java.srcDir("strategy/src/test/java") }
dependencies {
    for (name in listOf("fixLab", "riskLab", "gatewayLab", "matchingLab")) {
        add(strategyLab.implementationConfigurationName, sourceSets.getByName(name).output)
        add(strategyLab.implementationConfigurationName, sourceSets.getByName(name).runtimeClasspath)
    }
    add(strategyTest.implementationConfigurationName, strategyLab.output)
    add(strategyTest.implementationConfigurationName, strategyLab.runtimeClasspath)
    add(strategyTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(strategyTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(strategyTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
tasks.register<Test>("testStrategy") {
    group = "verification"
    description = "Inventory-aware quotes, guarded lifecycle, matching executions and deterministic accounting."
    testClassesDirs = strategyTest.output.classesDirs
    classpath = strategyTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn("testStrategy") }
