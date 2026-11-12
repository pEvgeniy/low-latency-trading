import org.gradle.api.tasks.SourceSetContainer

val sourceSets = extensions.getByType<SourceSetContainer>()
val fixLab = sourceSets.getByName("fixLab")
val matchingLab = sourceSets.create("matchingLab") { java.srcDir("../trading-simulation/components/matching") }
val matchingTest = sourceSets.create("matchingTest") { java.srcDir("matching/src/test/java") }
dependencies {
    add(matchingLab.implementationConfigurationName, project(":trading-orderbook"))
    add(matchingLab.implementationConfigurationName, fixLab.output)
    add(matchingTest.implementationConfigurationName, matchingLab.output)
    add(matchingTest.implementationConfigurationName, matchingLab.runtimeClasspath)
    add(matchingTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(matchingTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(matchingTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
tasks.register<Test>("testMatching") {
    group = "verification"
    description = "Single-owner FIFO matching, independent reconstruction, own-order outputs and deterministic replay."
    testClassesDirs = matchingTest.output.classesDirs
    classpath = matchingTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn("testMatching") }
