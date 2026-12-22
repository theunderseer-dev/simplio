import dev.detekt.gradle.Detekt
import dev.detekt.gradle.DetektCreateBaselineTask
import dev.detekt.gradle.extensions.DetektExtension

plugins {
    // this is necessary to avoid the plugins to be loaded multiple times
    // in each subproject's classloader
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.composeCompiler) apply false
    alias(libs.plugins.kotlinJvm) apply false
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.kover) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.androidx.room) apply false
    alias(libs.plugins.kotlinSerialization) apply false
}

subprojects {
    pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
        extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension> {
            jvmToolchain(21)
        }
    }

    pluginManager.withPlugin("dev.detekt") {
        val detektConfig = rootProject.file("config/detekt/detekt.yml")
        val baselineFile = layout.projectDirectory.file("detekt-baseline.xml").asFile

        extensions.configure<DetektExtension> {
            buildUponDefaultConfig = true
            config.setFrom(detektConfig)
            baseline.set(baselineFile)
        }

        tasks.withType<Detekt>().configureEach {
            exclude { it.file.invariantSeparatorsPath.contains("/build/generated/") }
        }

        tasks.withType<DetektCreateBaselineTask>().configureEach {
            exclude { it.file.invariantSeparatorsPath.contains("/build/generated/") }
        }

        tasks.named("detekt").configure {
            dependsOn(
                tasks.matching {
                    it is Detekt && it.name in setOf(
                        "detektCommonMainSourceSet",
                        "detektCommonTestSourceSet",
                        "detektDesktopMainSourceSet",
                        "detektDesktopTestSourceSet",
                        "detektJvmMainSourceSet",
                        "detektJvmTestSourceSet",
                    )
                },
            )
        }
    }
}
