import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.tasks.SourceSetContainer

plugins { base }

allprojects {
    group = "org.hft"
    version = "1.0-SNAPSHOT"
}

// Each project owns its sources. Root lifecycle simply aggregates the three builds.
for (phase in listOf("check", "assemble", "clean")) {
    tasks.named(phase) {
        dependsOn(subprojects.map { "${it.path}:$phase" })
    }
}

// The lab and the system are independent workspaces, not shared-code libraries.
subprojects {
    if (name in setOf("trading-system", "trading-labs")) {
        val owner = this
        pluginManager.withPlugin("java") {
            val verifyIsolation = tasks.register("verifyIsolation") {
                group = "verification"
                description = "Rejects project dependencies and source/classpath files owned by other modules."
                doLast {
                    val projectDependencies = owner.configurations.flatMap {
                        it.dependencies.withType(ProjectDependency::class.java)
                    }
                    check(projectDependencies.isEmpty()) { "${owner.path} must not depend on another project: $projectDependencies" }
                    val ownRoot = owner.projectDir.toPath().toAbsolutePath().normalize()
                    val repository = rootProject.projectDir.toPath().toAbsolutePath().normalize()
                    for (sourceSet in owner.extensions.getByType<SourceSetContainer>()) {
                        check(sourceSet.allSource.srcDirs.all { it.toPath().toAbsolutePath().normalize().startsWith(ownRoot) }) {
                            "${owner.path}:${sourceSet.name} uses sources outside its module"
                        }
                        val foreignFiles = (sourceSet.compileClasspath + sourceSet.runtimeClasspath).files.filter {
                            val path = it.toPath().toAbsolutePath().normalize()
                            path.startsWith(repository) && !path.startsWith(ownRoot)
                        }
                        check(foreignFiles.isEmpty()) { "${owner.path}:${sourceSet.name} uses foreign module files: $foreignFiles" }
                    }
                }
            }
            tasks.named("check") { dependsOn(verifyIsolation) }
        }
    }
}
