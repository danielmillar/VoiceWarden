tasks.register<Exec>("commentCheck") {
    group = "verification"
    description = "Fail on commented-out code and banner comments."
    val targets = if (project == rootProject) {
        listOf(
            rootProject.file("build.gradle.kts").absolutePath,
            rootProject.file("settings.gradle.kts").absolutePath,
            rootProject.file("gradle/project-checks.gradle.kts").absolutePath,
        )
    } else {
        listOf(
            project.file("src").absolutePath,
            project.file("build.gradle.kts").absolutePath,
        )
    }
    commandLine(
        listOf("python3", rootProject.file("scripts/check-comments.py").absolutePath, "--all-banners") + targets,
    )
}

tasks.matching { it.name == "check" }.configureEach {
    dependsOn("commentCheck")
}
