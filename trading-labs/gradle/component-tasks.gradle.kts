import org.gradle.api.tasks.SourceSetContainer

val sourceSets = extensions.getByType<SourceSetContainer>()
val main = sourceSets.getByName("main")
val test = sourceSets.getByName("test")

// Components now use standard main/test roots; focused tasks select the existing test output.
mapOf(
    "testBook" to "orderbook", "testItch" to "itch", "testFix" to "fix",
    "testOuch" to "ouch", "testRisk" to "risk", "testGatewayControl" to "gateway",
    "testMatching" to "matching", "testStrategy" to "strategy"
).forEach { (taskName, component) ->
    tasks.register<Test>(taskName) {
        group = "verification"
        testClassesDirs = test.output.classesDirs
        classpath = test.runtimeClasspath
        useJUnitPlatform()
        filter { includeTestsMatching("org.hft.experiments.$component.*") }
    }
}

tasks.register<JavaExec>("fixLifecycleDemo") {
    group = "application"
    classpath = main.runtimeClasspath
    mainClass.set("org.hft.experiments.fix.StrategySimulator")
}
