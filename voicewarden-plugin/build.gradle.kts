import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.shadow)
    alias(libs.plugins.minotaur)
    alias(libs.plugins.hangar.publish)
}

dependencies {
    implementation(project(":voicewarden-api"))
    implementation(project(":voicewarden-core"))

    compileOnly(libs.paper.api)
    compileOnly(libs.voicechat.api)
    compileOnly(libs.plasmovoice.api)
    // PlasmoVoice API classes carry @kotlin.Metadata and @kotlin.annotation.* needed by javac -Xlint:all.
    compileOnly(libs.kotlin.stdlib)
    compileOnly(libs.floodgate.api)
    compileOnly(libs.luckperms.api)
    compileOnly(libs.placeholderapi)

    testImplementation(libs.paper.api)
    testImplementation(libs.voicechat.api)
    testImplementation(libs.plasmovoice.api)
    testCompileOnly(libs.kotlin.stdlib)
    testImplementation(libs.floodgate.api)
    testImplementation(libs.luckperms.api)
    testImplementation(libs.placeholderapi)
}

tasks.processResources {
    val props = mapOf("version" to project.version.toString())
    inputs.properties(props)
    filesMatching("plugin.yml") {
        expand(props)
    }
}

val stageEngineBinary by tasks.registering(Sync::class) {
    from(project(":voicewarden-engine").tasks.named("shadowJar"))
    into(layout.buildDirectory.dir("generated-engine-resource/META-INF"))
    rename { "voicewarden-engine.jar.bin" }
}

tasks.shadowJar {
    archiveBaseName.set("VoiceWarden")
    archiveClassifier.set("")
    from(stageEngineBinary) {
        into("META-INF")
    }
    relocate("com.zaxxer.hikari", "dev.voicewarden.libs.hikari")
    relocate("io.github.jaredmdobson", "dev.voicewarden.libs.concentus")
    relocate("com.google.gson", "dev.voicewarden.libs.gson")
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    mergeServiceFiles()
}

val verifyShadowJar by tasks.registering {
    group = "verification"
    description = "Verify shaded relocations and bundled engine binary in the plugin jar."
    dependsOn(tasks.shadowJar)
    val jarFile = tasks.shadowJar.flatMap { it.archiveFile }
    inputs.file(jarFile)
    doLast {
        val file = jarFile.get().asFile
        ZipFile(file).use { zip ->
            val engineEntry = zip.getEntry("META-INF/voicewarden-engine.jar.bin")
            if (engineEntry == null || engineEntry.size <= 0L) {
                throw GradleException(
                    "Shaded plugin jar is missing META-INF/voicewarden-engine.jar.bin. " +
                        "Keep stageEngineBinary wired into shadowJar in voicewarden-plugin/build.gradle.kts.",
                )
            }
            val names = zip.entries().asSequence().map { it.name }.toList()
            val relocations = listOf(
                "com/zaxxer/hikari/" to "dev/voicewarden/libs/hikari/",
                "io/github/jaredmdobson/" to "dev/voicewarden/libs/concentus/",
                "com/google/gson/" to "dev/voicewarden/libs/gson/",
            )
            for ((original, relocated) in relocations) {
                if (names.any { it.startsWith(original) }) {
                    throw GradleException(
                        "Unrelocated dependency '$original' leaked into ${file.name}. " +
                            "Relocate it under '$relocated' in voicewarden-plugin/build.gradle.kts so it cannot collide with other plugins.",
                    )
                }
                if (names.none { it.startsWith(relocated) }) {
                    throw GradleException(
                        "Expected relocated package '$relocated' is missing from ${file.name}. " +
                            "Check shadowJar relocation rules in voicewarden-plugin/build.gradle.kts.",
                    )
                }
            }
        }
    }
}

tasks.named("check") {
    dependsOn(verifyShadowJar)
}

fun csvEnv(name: String) = providers.environmentVariable(name)
    .map { raw -> raw.split(",").map(String::trim).filter(String::isNotEmpty) }
    .orElse(emptyList())

val releaseVersion = project.version.toString()

modrinth {
    token.set(providers.environmentVariable("MODRINTH_TOKEN"))
    projectId.set("voicewarden")
    versionNumber.set(releaseVersion)
    versionName.set("VoiceWarden v$releaseVersion")
    versionType.set("release")
    uploadFile.set(tasks.shadowJar)
    loaders.addAll("paper", "folia")
    gameVersions.set(csvEnv("MODRINTH_GAME_VERSIONS"))
    changelog.set(providers.environmentVariable("RELEASE_CHANGELOG").orElse(""))
}

hangarPublish {
    publications.register("plugin") {
        version.set(releaseVersion)
        channel.set("Release")
        id.set("VoiceWarden")
        apiKey.set(providers.environmentVariable("HANGAR_API_TOKEN"))
        changelog.set(providers.environmentVariable("RELEASE_CHANGELOG").orElse(""))
        platforms {
            paper {
                // VoiceWarden's shaded JAR (~45 MB with bundled engine) exceeds Hangar's 20 MB upload cap.
                url.set(
                    "https://github.com/danielmillar/VoiceWarden/releases/download/" +
                        "v$releaseVersion/VoiceWarden-$releaseVersion.jar",
                )
                platformVersions.set(csvEnv("HANGAR_PAPER_VERSIONS"))
                dependencies {
                    hangar("SimpleVoiceChat") {
                        required.set(false)
                    }
                }
            }
        }
    }
}
