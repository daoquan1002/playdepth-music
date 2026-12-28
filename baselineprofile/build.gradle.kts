import java.io.File
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.test")
    id("org.jetbrains.kotlin.android")
    id("androidx.baselineprofile")
}

android {
    namespace = "com.quandot.musicplayer.baselineprofile"
    compileSdk = 36

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        minSdk = 28
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    targetProjectPath = ":app"
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

baselineProfile {
    useConnectedDevices = true
}

dependencies {
    implementation("androidx.test.ext:junit:1.3.0")
    implementation("androidx.test.espresso:espresso-core:3.7.0")
    implementation("androidx.test.uiautomator:uiautomator:2.3.0")
    implementation("androidx.benchmark:benchmark-macro-junit4:1.4.1")
}

androidComponents {
    onVariants { v ->
        val artifactsLoader = v.artifacts.getBuiltArtifactsLoader()
        v.instrumentationRunnerArguments.put(
            "targetAppId",
            v.testedApks.map { artifactsLoader.load(it)?.applicationId ?: "com.quandot.playdepth.music" }
        )
    }
}

// Baseline Profile UTP fallback: CollectBaselineProfileTask only scans root test-result.pb for
// additionaltestoutput.benchmark.trace entries, which some AGP/UTP builds omit even after pulling the
// generated *-baseline-prof-*.txt / *-startup-prof-*.txt files to additional output.
// If CollectBaselineProfileTask leaves outputDir empty, copy the pulled profiles into outputDir
// so MergeBaselineProfileTask & CopyBaselineProfileIntoSrc run normally.
tasks.configureEach {
    if (name.startsWith("collect") && name.endsWith("BaselineProfile")) {
        val additionalOutputDir = layout.buildDirectory.dir("outputs/connected_android_test_additional_output")
        doLast {
            val outDir = outputs.files.singleFile
            val existing = outDir.listFiles()?.any { it.extension == "txt" } == true
            if (!existing) {
                val root = additionalOutputDir.get().asFile
                val pulled = root.walkTopDown()
                    .filter {
                        it.isFile &&
                            it.extension == "txt" &&
                            ("-baseline-prof-" in it.name || "-startup-prof-" in it.name)
                    }
                    .toList()
                if (pulled.isNotEmpty()) {
                    outDir.mkdirs()
                    pulled.forEach { src ->
                        src.copyTo(File(outDir, src.name), overwrite = true)
                    }
                    logger.lifecycle(
                        "BaselineProfile fallback copied ${pulled.size} profile artifact(s) into ${outDir.absolutePath}"
                    )
                }
            }
        }
    }
}
