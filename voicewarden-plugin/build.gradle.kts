import java.security.MessageDigest
import java.util.jar.JarFile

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
    manifest {
        attributes["Multi-Release"] = "true"
    }
    from(stageEngineBinary) {
        into("META-INF")
    }
    dependencies {
        exclude(dependency("org.xerial:sqlite-jdbc"))
        exclude(dependency("org.yaml:snakeyaml"))
        exclude(dependency("org.slf4j:slf4j-api"))
    }
    relocate("com.zaxxer.hikari", "dev.voicewarden.libs.hikari")
    relocate("io.github.jaredmdobson", "dev.voicewarden.libs.concentus")
    relocate("com.google.gson", "dev.voicewarden.libs.gson")
    relocate("com.google.errorprone", "dev.voicewarden.libs.errorprone")
    relocate("com.mysql", "dev.voicewarden.libs.mysql")
    relocate("org.mariadb", "dev.voicewarden.libs.mariadb")
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    exclude("module-info.class", "META-INF/versions/*/module-info.class")
    exclude("google/protobuf/**")
    mergeServiceFiles()
}

val verifyShadowJar by tasks.registering {
    group = "verification"
    description = "Verify shaded relocations, absence of leaked packages, and bundled engine binary in the plugin jar."
    dependsOn(tasks.shadowJar, ":voicewarden-engine:verifyEngineShadowJar")
    val jarFile = tasks.shadowJar.flatMap { it.archiveFile }
    val engineJarFile = project(":voicewarden-engine").tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar")
        .flatMap { it.archiveFile }
    inputs.file(jarFile)
    inputs.file(engineJarFile)
    doLast {
        val file = jarFile.get().asFile
        val expectedEngineFile = engineJarFile.get().asFile
        val maxJarBytes = 20L * 1024L * 1024L
        if (file.length() >= maxJarBytes) {
            throw GradleException(
                "${file.name} is ${file.length() / (1024 * 1024)} MiB, exceeding the 20 MiB budget.",
            )
        }
        JarFile(file).use { jar ->
            val maxUncompressedBytes = 20_000_000L
            val uncompressedBytes = jar.entries().asSequence()
                .filter { !it.isDirectory && it.size > 0L }
                .sumOf { it.size }
            if (uncompressedBytes >= maxUncompressedBytes) {
                throw GradleException(
                    "${file.name} uncompressed size is $uncompressedBytes bytes, exceeding Hangar's 20 MB budget (21 MB hard limit).",
                )
            }
            if (jar.manifest?.mainAttributes?.getValue("Multi-Release") != "true") {
                throw GradleException("${file.name} manifest must declare Multi-Release: true for relocated multi-release dependencies.")
            }
            val engineEntry = jar.getEntry("META-INF/voicewarden-engine.jar.bin")
            if (engineEntry == null || engineEntry.size <= 0L) {
                throw GradleException(
                    "Shaded plugin jar is missing META-INF/voicewarden-engine.jar.bin. " +
                        "Keep stageEngineBinary wired into shadowJar in voicewarden-plugin/build.gradle.kts.",
                )
            }
            val expectedDigest = MessageDigest.getInstance("SHA-256").digest(expectedEngineFile.readBytes())
            val embeddedDigest = jar.getInputStream(engineEntry).use { input ->
                MessageDigest.getInstance("SHA-256").digest(input.readAllBytes())
            }
            if (!expectedDigest.contentEquals(embeddedDigest)) {
                throw GradleException(
                    "META-INF/voicewarden-engine.jar.bin in ${file.name} does not match verified ${expectedEngineFile.name}.",
                )
            }
            val names = jar.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toList()
            val nameSet = names.toSet()
            val normalizedNames = names.map { it.replace(Regex("^META-INF/versions/\\d+/"), "") }
            val normalizedSet = normalizedNames.toSet()
            val relocations = listOf(
                "com/zaxxer/hikari/" to "dev/voicewarden/libs/hikari/",
                "io/github/jaredmdobson/" to "dev/voicewarden/libs/concentus/",
                "com/google/gson/" to "dev/voicewarden/libs/gson/",
                "com/google/errorprone/" to "dev/voicewarden/libs/errorprone/",
                "com/mysql/" to "dev/voicewarden/libs/mysql/",
                "org/mariadb/" to "dev/voicewarden/libs/mariadb/",
            )
            for ((original, relocated) in relocations) {
                if (normalizedNames.any { it.startsWith(original) }) {
                    throw GradleException(
                        "Unrelocated dependency '$original' leaked into ${file.name}. " +
                            "Relocate it under '$relocated' in voicewarden-plugin/build.gradle.kts so it cannot collide with other plugins.",
                    )
                }
                if (normalizedNames.none { it.startsWith(relocated) }) {
                    throw GradleException(
                        "Expected relocated package '$relocated' is missing from ${file.name}. " +
                            "Check shadowJar relocation rules in voicewarden-plugin/build.gradle.kts.",
                    )
                }
            }
            val providedByPaper = listOf("org/sqlite/", "org/yaml/snakeyaml/", "org/slf4j/", "com/google/protobuf/", "dev/voicewarden/libs/protobuf/")
            for (provided in providedByPaper) {
                val leaked = normalizedNames.firstOrNull { it.startsWith(provided) }
                if (leaked != null) {
                    throw GradleException(
                        "Paper-provided dependency '$leaked' leaked into ${file.name}. Exclude it from shadowJar.",
                    )
                }
            }
            val unexpectedClasses = normalizedNames
                .filter { it.endsWith(".class") }
                .filter { !it.startsWith("dev/voicewarden/") }
            if (unexpectedClasses.isNotEmpty()) {
                throw GradleException(
                    "Unrelocated classes leaked into ${file.name}: ${unexpectedClasses.take(10)}",
                )
            }
            fun readServiceProviders(descriptor: String): List<String> {
                val entry = jar.getEntry(descriptor)
                    ?: throw GradleException("Required service descriptor '$descriptor' is missing from ${file.name}.")
                val providers = jar.getInputStream(entry).bufferedReader().readLines()
                    .map { it.substringBefore('#').trim() }
                    .filter { it.isNotEmpty() }
                if (providers.isEmpty()) {
                    throw GradleException("Service descriptor '$descriptor' in ${file.name} is empty.")
                }
                for (provider in providers) {
                    val classPath = provider.replace('.', '/') + ".class"
                    if (classPath !in nameSet && classPath !in normalizedSet) {
                        throw GradleException(
                            "Service descriptor '$descriptor' references missing class '$provider' in ${file.name}.",
                        )
                    }
                }
                return providers
            }

            val drivers = readServiceProviders("META-INF/services/java.sql.Driver")
            val unrelocatedDrivers = drivers.filter { !it.startsWith("dev.voicewarden.libs.") }
            if (unrelocatedDrivers.isNotEmpty()) {
                throw GradleException(
                    "Unrelocated JDBC drivers in META-INF/services/java.sql.Driver: $unrelocatedDrivers",
                )
            }
            val requiredDrivers = setOf(
                "dev.voicewarden.libs.mysql.cj.jdbc.Driver",
                "dev.voicewarden.libs.mariadb.jdbc.Driver",
            )
            if (!drivers.containsAll(requiredDrivers)) {
                throw GradleException(
                    "META-INF/services/java.sql.Driver must contain $requiredDrivers, found $drivers.",
                )
            }
            val mariaServices = listOf(
                "META-INF/services/dev.voicewarden.libs.mariadb.jdbc.plugin.AuthenticationPluginFactory",
                "META-INF/services/dev.voicewarden.libs.mariadb.jdbc.plugin.Codec",
                "META-INF/services/dev.voicewarden.libs.mariadb.jdbc.plugin.CredentialPlugin",
                "META-INF/services/dev.voicewarden.libs.mariadb.jdbc.plugin.TlsSocketPlugin",
            )
            for (descriptor in mariaServices) {
                val providers = readServiceProviders(descriptor)
                val unrelocated = providers.filter { !it.startsWith("dev.voicewarden.libs.mariadb.") }
                if (unrelocated.isNotEmpty()) {
                    throw GradleException(
                        "Service descriptor '$descriptor' has unrelocated providers: $unrelocated",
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
                jar.set(tasks.shadowJar.flatMap { it.archiveFile })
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
