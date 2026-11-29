plugins {
    base
    alias(libs.plugins.shadow) apply false
    alias(libs.plugins.minotaur) apply false
    alias(libs.plugins.hangar.publish) apply false
}

allprojects {
    group = "dev.voicewarden"
    version = "1.2.0"

    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
        maven("https://maven.maxhenkel.de/repository/public")
        maven("https://repo.plasmoverse.com/releases")
        maven("https://repo.opencollab.dev/main/")
        maven("https://repo.extendedclip.com/content/repositories/placeholderapi/")
    }
}

apply(from = "gradle/project-checks.gradle.kts")

subprojects {
    apply(plugin = "java-library")

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(21))
        }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(21)
        options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-serial", "-Werror"))
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }

    dependencies {
        val junitBom = rootProject.libs.junit.bom
        "testImplementation"(platform(junitBom))
        "testImplementation"(rootProject.libs.junit.jupiter)
        "testRuntimeOnly"(rootProject.libs.junit.platform.launcher)
        "testImplementation"(rootProject.libs.mockito.core)
        "testImplementation"(rootProject.libs.mockito.junit.jupiter)
    }

    apply(from = rootProject.file("gradle/project-checks.gradle.kts"))
}
