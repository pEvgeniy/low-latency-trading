import org.gradle.api.tasks.SourceSetContainer

val sourceSets = extensions.getByType<SourceSetContainer>()
val fixLab = sourceSets.getByName("fixLab")
val ouchLab = sourceSets.create("ouchLab") { java.srcDir("../trading-simulation/components/ouch") }
val ouchTest = sourceSets.create("ouchTest") { java.srcDir("transport/ouch/src/test/java") }
dependencies {
    add(ouchLab.implementationConfigurationName, fixLab.output)
    add(ouchTest.implementationConfigurationName, ouchLab.output)
    add(ouchTest.implementationConfigurationName, fixLab.output)
    add(ouchTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(ouchTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(ouchTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
tasks.register<Test>("testOuch") {
    group = "verification"
    description = "OUCH 5.0 golden bytes and own-order lifecycle correctness; no transport."
    testClassesDirs = ouchTest.output.classesDirs
    classpath = ouchTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn("testOuch") }
