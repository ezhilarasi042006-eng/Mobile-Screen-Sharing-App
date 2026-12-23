plugins {
    alias(libs.plugins.android.application)
}

// The local web server's browser-viewer password. Not hardcoded in a .kt
// file: it's injected at build time from a Gradle property, so it never
// appears in application source and can be overridden per-build without
// touching code, e.g.:
//   ./gradlew assembleDebug -PROOM_PASSWORD=YourSecurePassword123
// or by adding ROOM_PASSWORD=YourSecurePassword123 to your (untracked)
// local gradle.properties. If neither is set, an insecure DEVELOPMENT-ONLY
// fallback is used - do not distribute/demo the APK like that.
val roomPassword: String = (project.findProperty("ROOM_PASSWORD") as String?)
    ?: "dev-only-change-me".also {
        logger.warn("WARNING: ROOM_PASSWORD Gradle property is not set.")
        logger.warn("Using an insecure DEVELOPMENT-ONLY fallback password - do not distribute/demo this APK like this.")
        logger.warn("Set a real password with: ./gradlew assembleDebug -PROOM_PASSWORD=YourSecurePassword123")
    }

android {
    namespace = "com.example.mobilescreensharing"

    compileSdk = 37

    defaultConfig {
        applicationId = "com.example.mobilescreensharing"
        minSdk = 24
        //noinspection EditedTargetSdkVersion
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "ROOM_PASSWORD", "\"$roomPassword\"")
        buildConfigField("int", "SERVER_PORT", "2222")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.constraintlayout)

    // NOTE: io.socket:socket.io-client is no longer needed. Signaling is now
    // handled in-process via SignalingHub + the embedded LocalWebServer
    // (NanoHTTPD WebSocket) instead of a Socket.IO client talking to a
    // laptop-run Node.js server. Removed since it is fully replaced below.

    implementation("com.google.code.gson:gson:2.10.1")
    implementation("io.getstream:stream-webrtc-android:1.3.10")

    // Embedded HTTP + WebSocket server so the phone itself can host the
    // browser viewer page and local signaling (replaces the laptop-run
    // Node.js/Express/Socket.IO server for the LAN demo).
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("org.nanohttpd:nanohttpd-websocket:2.3.1")

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}