import java.util.jar.JarFile

plugins {
    alias(libs.plugins.shadow)
}

val sherpaVersion = libs.versions.sherpa.onnx.get()

fun currentSherpaNativeArtifact(): String {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    val isArm = arch.contains("aarch64") || arch.contains("arm64")
    return when {
        os.contains("linux") -> if (isArm) "sherpa-onnx-native-lib-linux-aarch64" else "sherpa-onnx-native-lib-linux-x64"
        os.contains("mac") || os.contains("darwin") -> if (isArm) "sherpa-onnx-native-lib-osx-aarch64" else "sherpa-onnx-native-lib-osx-x64"
        os.contains("win") -> if (isArm) "sherpa-onnx-native-lib-win-arm64" else "sherpa-onnx-native-lib-win-x64"
        else -> "sherpa-onnx-native-lib-linux-x64"
    }
}

repositories {
    ivy {
        name = "sherpa-onnx-github"
        url = uri("https://github.com/k2-fsa/sherpa-onnx/releases/download")
        patternLayout {
            artifact("v[revision]/[artifact]-[revision].[ext]")
        }
        metadataSources {
            artifact()
        }
        content {
            includeGroup("com.k2fsa.sherpa.onnx")
        }
    }
    exclusiveContent {
        forRepository {
            ivy {
                name = "sherpa-onnx-models"
                url = uri("https://github.com/k2-fsa/sherpa-onnx/releases/download")
                patternLayout {
                    artifact("[revision]/[artifact].[ext]")
                }
                metadataSources {
                    artifact()
                }
            }
        }
        filter {
            includeGroup("com.k2fsa.sherpa.onnx.models")
        }
    }
}

val vadTestAssets: Configuration by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    implementation(project(":voicewarden-api"))
    implementation(project(":voicewarden-core")) {
        isTransitive = false
    }
    implementation("com.k2fsa.sherpa.onnx:sherpa-onnx-jvm:$sherpaVersion@jar")
    implementation(libs.commons.compress)
    implementation(libs.gson)
    implementation(libs.slf4j.api)
    implementation(libs.slf4j.simple)

    testRuntimeOnly("com.k2fsa.sherpa.onnx:${currentSherpaNativeArtifact()}:$sherpaVersion@jar")
    vadTestAssets("com.k2fsa.sherpa.onnx.models:silero_vad:asr-models@onnx")
    vadTestAssets("com.k2fsa.sherpa.onnx.models:Obama:asr-models@wav")
    vadTestAssets("com.k2fsa.sherpa.onnx.models:sherpa-onnx-ced-tiny-audio-tagging-2024-04-19:audio-tagging-models@tar.bz2")
}

tasks.test {
    inputs.files(vadTestAssets)
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        val files = vadTestAssets.files
        listOf(
            "-Dvoicewarden.test.sileroVad=${files.single { it.name.startsWith("silero_vad") }.absolutePath}",
            "-Dvoicewarden.test.speechWav=${files.single { it.name.startsWith("Obama") }.absolutePath}",
            "-Dvoicewarden.test.cedTiny=${files.single { it.name.startsWith("sherpa-onnx-ced-tiny") }.absolutePath}",
        )
    })
}

fun isAllowedEngineVoiceWardenClass(path: String): Boolean {
    if (path.startsWith("dev/voicewarden/engine/")) {
        return true
    }
    if (path.startsWith("dev/voicewarden/api/ConfirmationState")) {
        return true
    }
    if (path.startsWith("dev/voicewarden/core/moderation/TranscriptAlignment")) {
        return true
    }
    if (path.startsWith("dev/voicewarden/core/ipc/Ipc") && !path.startsWith("dev/voicewarden/core/ipc/IpcAuthException")) {
        return true
    }
    return false
}

val engineExcludes = listOf(
    "default-config.yml",
    "default-messages.yml",
    "default-wordlist.txt",
    "default-rules.yml",
    "dev/voicewarden/api/event/**",
    "dev/voicewarden/api/FlagSeverity*.class",
    "dev/voicewarden/api/VoiceAction*.class",
    "dev/voicewarden/api/VoiceMuteRecord*.class",
    "dev/voicewarden/api/VoiceWardenAPI*.class",
    "dev/voicewarden/api/VoiceWardenProvider*.class",
    "dev/voicewarden/core/audio/**",
    "dev/voicewarden/core/config/**",
    "dev/voicewarden/core/discord/**",
    "dev/voicewarden/core/storage/**",
    "dev/voicewarden/core/wordlist/**",
    "dev/voicewarden/core/ipc/Engine*.class",
    "dev/voicewarden/core/ipc/IpcAuthException*.class",
    "dev/voicewarden/core/moderation/Consent*.class",
    "dev/voicewarden/core/moderation/Conversation*.class",
    "dev/voicewarden/core/moderation/CustomCommand*.class",
    "dev/voicewarden/core/moderation/Detection*.class",
    "dev/voicewarden/core/moderation/DurationParser*.class",
    "dev/voicewarden/core/moderation/EscalationStep*.class",
    "dev/voicewarden/core/moderation/MatchedWord*.class",
    "dev/voicewarden/core/moderation/Moderation*.class",
    "dev/voicewarden/core/moderation/MuteLadder*.class",
    "dev/voicewarden/core/moderation/Strike*.class",
    "dev/voicewarden/core/moderation/TranscriptBuffer*.class",
    "dev/voicewarden/core/moderation/TranscriptEntry*.class",
    "dev/voicewarden/core/moderation/UtteranceVerdict*.class",
    "dev/voicewarden/core/moderation/ViolationCategory*.class",
    "META-INF/*.SF",
    "META-INF/*.DSA",
    "META-INF/*.RSA",
    "module-info.class",
    "META-INF/versions/*/module-info.class",
)

tasks.processResources {
    val props = mapOf("version" to project.version.toString())
    inputs.properties(props)
    filesMatching("dev/voicewarden/engine/engine-version.properties") {
        expand(props)
    }
}

tasks.shadowJar {
    archiveBaseName.set("voicewarden-engine")
    archiveClassifier.set("all")
    manifest {
        attributes["Main-Class"] = "dev.voicewarden.engine.VoiceWardenEngineMain"
    }
    inputs.property("engineExcludes", engineExcludes)
    exclude(engineExcludes)
    mergeServiceFiles()
}

val verifyEngineShadowJar by tasks.registering {
    group = "verification"
    description = "Verify voicewarden-engine shadow JAR excludes plugin-only dependencies and declares Main-Class."
    dependsOn(tasks.shadowJar)
    val jarFile = tasks.shadowJar.flatMap { it.archiveFile }
    inputs.file(jarFile)
    doLast {
        val file = jarFile.get().asFile
        val allowedThirdPartyRoots = listOf(
            "com/k2fsa/sherpa/",
            "org/apache/commons/",
            "com/google/gson/",
            "com/google/errorprone/",
            "org/slf4j/",
        )
        val forbiddenPrefixes = listOf(
            "org/sqlite/",
            "com/mysql/",
            "org/mariadb/",
            "com/google/protobuf/",
            "google/protobuf/",
            "com/zaxxer/hikari/",
            "org/yaml/snakeyaml/",
            "io/github/jaredmdobson/",
        )
        JarFile(file).use { jar ->
            val mainClass = jar.manifest?.mainAttributes?.getValue("Main-Class")
            if (mainClass != "dev.voicewarden.engine.VoiceWardenEngineMain") {
                throw GradleException(
                    "${file.name} manifest Main-Class must be 'dev.voicewarden.engine.VoiceWardenEngineMain', got '$mainClass'.",
                )
            }
            if (jar.getEntry("dev/voicewarden/engine/VoiceWardenEngineMain.class") == null) {
                throw GradleException("${file.name} is missing VoiceWardenEngineMain.class.")
            }
            if (jar.getEntry("META-INF/services/org.slf4j.spi.SLF4JServiceProvider") == null) {
                throw GradleException("${file.name} is missing SLF4JServiceProvider service file.")
            }
            val names = jar.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toList()
            val normalizedNames = names.map { it.replace(Regex("^META-INF/versions/\\d+/"), "") }
            for (forbidden in forbiddenPrefixes) {
                val leaked = normalizedNames.firstOrNull { it.startsWith(forbidden) }
                if (leaked != null) {
                    throw GradleException(
                        "Plugin-only entry '$leaked' leaked into ${file.name}. " +
                            "Keep voicewarden-engine decoupled from plugin storage/config/audio deps.",
                    )
                }
            }
            val unexpectedClasses = normalizedNames
                .filter { it.endsWith(".class") }
                .filter { className ->
                    if (className.startsWith("dev/voicewarden/")) {
                        !isAllowedEngineVoiceWardenClass(className)
                    } else {
                        allowedThirdPartyRoots.none { className.startsWith(it) }
                    }
                }
            if (unexpectedClasses.isNotEmpty()) {
                throw GradleException(
                    "Unexpected classes in ${file.name}: ${unexpectedClasses.take(10)}",
                )
            }
        }
    }
}

tasks.named("check") {
    dependsOn(verifyEngineShadowJar)
}

val speechBenchmark = sourceSets.create("speechBenchmark") {
    java.srcDir(rootProject.file("benchmark/src"))
    val coreTests = project(":voicewarden-core").the<SourceSetContainer>()["test"].output
    compileClasspath += sourceSets["main"].output + coreTests
    runtimeClasspath += sourceSets["main"].output + coreTests
}
configurations[speechBenchmark.implementationConfigurationName].extendsFrom(configurations["implementation"])
dependencies {
    testImplementation(speechBenchmark.output)
    add(speechBenchmark.implementationConfigurationName, libs.concentus)
    add(speechBenchmark.implementationConfigurationName, libs.snakeyaml)
    add(speechBenchmark.runtimeOnlyConfigurationName, "com.k2fsa.sherpa.onnx:${currentSherpaNativeArtifact()}:$sherpaVersion@jar")
}

tasks.register<JavaExec>("benchmarkSpeech") {
    group = "verification"
    description = "Score recorded speech through Opus, segmentation, Silero and final recognition."
    classpath = speechBenchmark.runtimeClasspath
    mainClass.set("dev.voicewarden.core.audio.SpeechBenchmark")
    workingDir = rootProject.projectDir
    args(providers.gradleProperty("profiles").getOrElse("ENGLISH_ACCURATE"))
}
