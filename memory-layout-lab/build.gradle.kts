plugins {
    application
}

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 21
}

dependencies {
    implementation("org.openjdk.jol:jol-core:0.17")
}

application {
    mainClass = "org.hft.experiments.layout.LayoutDemo"
}
