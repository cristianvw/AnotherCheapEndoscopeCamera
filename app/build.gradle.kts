plugins {
    id("com.android.application")
}

android {
    namespace = "com.example.endoscope"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.cristianvw.endoscope2"
        minSdk = 24
        targetSdk = 36
        versionCode = 2
        versionName = "1.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val keystorePropsFile = rootProject.file("keystore.properties")
            if (keystorePropsFile.exists()) {
                val props = mutableMapOf<String, String>()
                keystorePropsFile.forEachLine { line ->
                    val t = line.trim()
                    if (t.isNotEmpty() && !t.startsWith("#") && t.contains("=")) {
                        val idx = t.indexOf("=")
                        props[t.substring(0, idx).trim()] = t.substring(idx + 1).trim()
                    }
                }
                storeFile = rootProject.file(props["storeFile"] ?: "")
                storePassword = props["storePassword"] ?: ""
                keyAlias = props["keyAlias"] ?: ""
                keyPassword = props["keyPassword"] ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            val keystoreProps = rootProject.file("keystore.properties")
            if (keystoreProps.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        jniLibs {
            pickFirsts += listOf(
                "**/libUVCCamera.so",
                "**/libuvc.so",
                "**/libusb100.so",
                "**/libjpeg-turbo1500.so",
                "**/libnativelib.so",
                "**/libc++_shared.so"
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.0")

    // UVC camera support (USB endoscopes)
    implementation("com.github.ernestp.AndroidUSBCamera:libausbc:3.6.0")
    implementation("com.github.ernestp.AndroidUSBCamera:libuvc:3.6.0")
    implementation("com.herohan:UVCAndroid:1.0.13")
}

// Workaround: libausbc/libuvc 3.6.0 and UVCAndroid ship conflicting libUVCCamera.so/libuvc.so with different JNI symbols.
tasks.register("fixUvcNativeConflict") {
    doLast {
        val gradleCaches = File(System.getProperty("user.home"), ".gradle/caches")
        if (!gradleCaches.exists()) return@doLast
        gradleCaches.walkTopDown()
            .filter { it.isFile && it.parentFile?.path?.contains("libuvc-3.6.0") == true && (it.name == "libUVCCamera.so" || it.name == "libuvc.so") && it.path.contains("jni") }
            .forEach { println("fixUvcNativeConflict: deleting ${it.path}"); it.delete() }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn("fixUvcNativeConflict") }
