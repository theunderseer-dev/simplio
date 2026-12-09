import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
    alias(libs.plugins.kover)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
}

kotlin {
    jvm("desktop")
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain {
            dependencies {
                api(libs.androidx.room.runtime)
                api(libs.androidx.lifecycle.viewmodel)

                implementation(project(":shared"))
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.kotlinx.datetime)
                implementation(libs.androidx.sqlite.bundled)
                implementation(libs.compose.runtime)
                implementation(libs.compose.foundation)
                implementation(libs.compose.material3)
                implementation(libs.compose.components.resources)
                implementation(libs.koin.core)
                implementation(libs.koin.core.viewmodel)
                implementation(libs.koin.compose.viewmodel)
            }
        }

        commonTest {
            dependencies {
                implementation(libs.ktor.client.mock)
                implementation(libs.kotlin.test)
                implementation(libs.kotlinx.coroutines.test)
                implementation(libs.compose.ui.test)
            }
        }

        val desktopTest by getting {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.androidx.room.testing)
            }
        }
    }
}

dependencies {
    add("kspDesktop", libs.androidx.room.compiler)
    add("kspIosArm64", libs.androidx.room.compiler)
    add("kspIosSimulatorArm64", libs.androidx.room.compiler)
}

room {
    schemaDirectory("$projectDir/schemas")
}

val roomSchemaDirectory: String = layout.projectDirectory.dir("schemas").asFile.absolutePath
val firestoreEmulatorHost = providers.environmentVariable("FIRESTORE_EMULATOR_HOST")

tasks.withType<Test>().configureEach {
    systemProperty("simplio.room.schemaDirectory", roomSchemaDirectory)
    systemProperty("user.language", "en")
    systemProperty("user.country", "US")
    inputs.property("firestoreEmulatorHost", firestoreEmulatorHost.orElse(""))
    firestoreEmulatorHost.orNull?.let { host -> environment("FIRESTORE_EMULATOR_HOST", host) }
}

// Material3 DatePicker formats day semantics using Apple's simulator NSLocale on iOS;
// these Desktop-locale DatePicker UI tests are verified on desktopTest with en_US pinned.
tasks.withType<KotlinNativeSimulatorTest>().configureEach {
    filter.excludeTestsMatching("*.dialog.AttendanceDatePickerDialogUiTest")
    filter.excludeTestsMatching("*.dialog.GroupScheduleInputValidationUiTest")
    filter.excludeTestsMatching("*.dialog.StudentRegistrationDialogExpirationUiTest")
    filter.excludeTestsMatching("*.dialog.StudentRegistrationDialogScheduleUiTest")
    filter.excludeTestsMatching("*.dialog.StudentRegistrationDialogUiTest")
    filter.excludeTestsMatching("*.screen.AttendanceScreenMarkAttendanceUiTest")
    filter.excludeTestsMatching("*.screen.AttendanceScreenPackageRenewalUiTest")
    filter.excludeTestsMatching("*.screen.AttendanceScreenRegistrationUiTest")
    // Probes 700 years of NSTimeZone DST transitions (~22s locally, >60s runTest timeout on CI runners);
    // verified on desktopTest and tracked for optimization in fix/stability-and-ci.
    filter.excludeTestsMatching("*.ScheduleOverlapTest.disjoint seasonal patterns*")
}

kover {
    reports {
        verify {
            rule {
                minBound(85)
            }
        }
    }
}

ktlint {
    val separator = File.separator

    filter {
        exclude { element ->
            element.file.path.contains("${separator}build${separator}generated$separator")
        }
    }
}

compose.resources {
    packageOfResClass = "com.theunderseer.simplio.feature.attendance.resources"
}
