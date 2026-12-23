import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI passes its run number so every build installs over the previous one.
val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.hackeresq.photobridge"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.hackeresq.photobridge"
        minSdk = 31
        targetSdk = 36
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"
    }

    signingConfigs {
        // A fixed key kept in the repo so every build has the same signature and
        // updates install over each other. This is a personal sideloaded app.
        create("bridge") {
            storeFile = rootProject.file("signing/bridge.jks")
            storePassword = "photobridge"
            keyAlias = "bridge"
            keyPassword = "photobridge"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("bridge")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("bridge")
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
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-ktx:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("com.google.android.material:material:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.apache.ftpserver:ftpserver-core:1.2.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("commons-net:commons-net:3.12.0")
    testRuntimeOnly("org.slf4j:slf4j-simple:1.7.36")
}
