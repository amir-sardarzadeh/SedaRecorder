plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// OneDrive locks and uploads files while they are being written, which breaks builds.
// When the project lives there, keep the build output in the user's home folder instead.
val nativeStaging: File? = if (rootDir.path.contains("OneDrive")) {
    val outside = File(System.getProperty("user.home"), "AndroidDev/build/SedaRecorder")
    layout.buildDirectory.set(outside.resolve("app"))
    outside.resolve("cxx")
} else {
    null
}

// Tests run against tools/mock-server.mjs: ./gradlew assembleRelease -PmockServer=http://10.0.2.2:8765
val mockServer = providers.gradleProperty("mockServer").orNull

// Phones need only the ARM code. Add -Pemulator to also run on an emulator.
val processors = listOf("arm64-v8a", "armeabi-v7a") + if (providers.gradleProperty("emulator").isPresent) listOf("x86_64") else emptyList()

android {
    namespace = "com.seda.recorder"
    compileSdk = 37
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "com.seda.recorder"
        minSdk = 29
        targetSdk = 36
        versionCode = 5
        versionName = "1.4"
        ndk { abiFilters += processors }

        fun url(name: String, real: String, mockPath: String) =
            buildConfigField("String", name, "\"${mockServer?.plus(mockPath) ?: real}\"")
        url("OPENAI_URL", "https://api.openai.com", "/openai")
        url("GOOGLE_SPEECH_URL", "https://REGION-speech.googleapis.com", "/google-REGION")
        url("GOOGLE_TOKEN_URL", "https://oauth2.googleapis.com/token", "/google-token")
        url("MODEL_SERVER", "", "/models/")
        url("TEST_MICROPHONE", "", "/mic")
        manifestPlaceholders["allowHttp"] = mockServer != null
        if (mockServer != null) applicationIdSuffix = ".mock"
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
            nativeStaging?.let { buildStagingDirectory = it }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Good enough to install on your own phone. Google Play needs your own key.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Packed libraries make the download a third of the size.
    packaging {
        jniLibs.useLegacyPackaging = true
        // Both speech recognition and sheet music bring this one along, and no phone needs it.
        jniLibs.excludes += "lib/x86/**"
    }
}

tasks.withType<Test>().configureEach {
    // Tests leave sound files here, to be checked with other programs.
    systemProperty("samples", layout.buildDirectory.dir("samples").get().asFile.path)
    testLogging { showStandardStreams = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-session:1.11.2")
    implementation("org.apache.commons:commons-compress:1.28.0") // unpacks speech models
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0") // runs the networks that write sheet music
    implementation(files("libs/sherpa-onnx.aar")) // speech recognition, github.com/k2-fsa/sherpa-onnx 2.0.4

    testImplementation("junit:junit:4.13.2")
}
