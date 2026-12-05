plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "top.geek_studio.chenlongcould.musicplayer.benchmark"
    compileSdk = 37

    defaultConfig {
        minSdk = 23
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testInstrumentationRunnerArguments["androidx.benchmark.suppressErrors"] = "EMULATOR"
        testInstrumentationRunnerArguments["androidx.benchmark.output.enable"] = "true"
    }

    targetProjectPath = ":app"
    experimentalProperties["android.experimental.self-instrumenting"] = true

    buildTypes {
        create("benchmark") {
            isDebuggable = true
            matchingFallbacks += listOf("release")
        }
    }

    testOptions {
        animationsDisabled = true
        managedDevices {
            localDevices {
                create("pixel2Api35") {
                    device = "Pixel 2"
                    apiLevel = 35
                    // FrameTimingMetric needs SurfaceFlinger frame timelines. ATD images disable hardware rendering.
                    systemImageSource = "google"
                    testedAbi = "x86_64"
                }
            }
        }
    }
}

androidComponents.finalizeDsl { extension ->
    // AndroidX creates this test variant with a release fallback. The app's benchmark
    // build is signed and contains the media provider used by the 10k and recovery tests.
    extension.buildTypes.getByName("benchmarkBenchmark").matchingFallbacks.apply {
        clear()
        add("benchmark")
    }
}

baselineProfile {
    managedDevices.clear()
    managedDevices += "pixel2Api35"
    useConnectedDevices = false
    skipBenchmarksOnEmulator = false
}

dependencies {
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.uiautomator)
}
