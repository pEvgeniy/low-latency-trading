plugins { java }

repositories { mavenCentral() }
java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }
tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 21
}
dependencies {
    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }

dependencies {
    implementation("com.lmax:disruptor:4.0.0")
    implementation("org.agrona:agrona:2.6.1")
}
tasks.withType<Test>().configureEach {
    jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
        "--add-opens=java.base/java.util.zip=ALL-UNNAMED")
}
tasks.register<JavaExec>("agronaQuotesDemo") {
    group = "application"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "org.hft.marketdata.agrona.AgronaQuotesDemo"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
        "--add-opens=java.base/java.util.zip=ALL-UNNAMED")
}
