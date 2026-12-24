import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Android only installs an update if this hidden number is higher. CI passes its run number.
val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.hackeresq.photobridge"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.hackeresq.photobridge"
        minSdk = 31
        targetSdk = 36
        versionCode = buildNumber
        versionName = rootProject.file("version.txt").readText().trim()

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // The release key lives outside the repository. CI takes it from GitHub secrets.
    // Without it, release builds come out unsigned and debug builds use the local debug key.
    val signingKey = System.getenv("SIGNING_KEY_FILE")
    if (signingKey != null) {
        signingConfigs {
            create("release") {
                storeFile = file(signingKey)
                storePassword = System.getenv("SIGNING_PASSWORD")
                keyAlias = "photobridge"
                keyPassword = System.getenv("SIGNING_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/INDEX.LIST",
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// The Android runtime the screen tests run on. Left to itself Robolectric downloads this during the
// tests, without retries or a cache, so one network hiccup fails the build.
val testRuntime: Configuration by configurations.creating { isTransitive = false }
val prepareTestRuntime by tasks.registering(Sync::class) {
    from(testRuntime)
    into(layout.buildDirectory.dir("robolectric"))
}
tasks.withType<Test>().configureEach {
    dependsOn(prepareTestRuntime)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric").get().asFile.path)
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-ktx:1.11.0")
    implementation("androidx.fragment:fragment-ktx:1.8.9")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("com.google.android.material:material:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.apache.ftpserver:ftpserver-core:1.2.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    // Must match the Robolectric version and the SDK set in ScreensTest.
    testRuntime("org.robolectric:android-all-instrumented:15-robolectric-13954326-i7")
    testImplementation("androidx.exifinterface:exifinterface:1.4.1")
    testImplementation("commons-net:commons-net:3.12.0")
    testRuntimeOnly("org.slf4j:slf4j-simple:1.7.36")
}
