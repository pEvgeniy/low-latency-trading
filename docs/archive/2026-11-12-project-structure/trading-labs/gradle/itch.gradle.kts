import org.gradle.api.tasks.SourceSetContainer

val sourceSets = extensions.getByType<SourceSetContainer>()
val itchLab = sourceSets.create("itchLab") { java.srcDir("../trading-simulation/components/itch") }
val itchTest = sourceSets.create("itchTest") { java.srcDir("transport/itch/src/test/java") }
dependencies {
    add(itchLab.implementationConfigurationName, project(":trading-orderbook"))
    add(itchTest.implementationConfigurationName, itchLab.output)
    add(itchTest.implementationConfigurationName, itchLab.runtimeClasspath)
    add(itchTest.implementationConfigurationName, platform("org.junit:junit-bom:6.0.0"))
    add(itchTest.implementationConfigurationName, "org.junit.jupiter:junit-jupiter")
    add(itchTest.runtimeOnlyConfigurationName, "org.junit.platform:junit-platform-launcher")
}
val testItch = tasks.register<Test>("testItch") {
    group = "verification"
    description = "Deterministic MoldUDP64 / ITCH decoding and bounded replay recovery; no sockets."
    testClassesDirs = itchTest.output.classesDirs
    classpath = itchTest.runtimeClasspath
    useJUnitPlatform()
}
tasks.named("check") { dependsOn(testItch) }
