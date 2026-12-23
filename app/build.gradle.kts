plugins { id("com.android.application") version "9.5.3" }

val tvAbis = setOf("armeabi-v7a", "arm64-v8a")

android {
    namespace = "com.parmesh.livetv"
    compileSdk = 37
    ndkVersion = "28.2.13676358"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    sourceSets["main"].jniLibs.directories.add("../build/mpv/jni")
    sourceSets["main"].assets.directories.add("../build/mpv/assets")
    sourceSets["main"].jniLibs.directories.add("../build/phone/jni")
    sourceSets["main"].assets.directories.add("../build/phone/assets")
    packaging.jniLibs.useLegacyPackaging =
        true // Android executes the signed setup helper from nativeLibraryDir.
    packaging.jniLibs.keepDebugSymbols.add("**/libphonesetup.so")
    defaultConfig {
        applicationId = "com.parmesh.livetv"
        minSdk = 23
        targetSdk = 37
        externalNativeBuild { cmake { abiFilters += tvAbis } }
        versionCode = 51
        versionName = "1.3.5"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
}

val mpvNativeFiles =
    tvAbis.flatMap {
        listOf(
            rootProject.file("build/mpv/jni/$it/libmpv.so"),
            rootProject.file("build/mpv/jni/$it/libavcodec.so"),
        )
    } + rootProject.file("build/mpv/assets/cacert.pem")
val phoneNativeFiles = tvAbis.map { rootProject.file("build/phone/jni/$it/libphonesetup.so") }
val phoneLicensesDir = rootProject.file("build/phone/assets/phone-licenses")
val verifyNativeAssets =
    tasks.register("verifyNativeAssets") {
        doLast {
            check(mpvNativeFiles.all { it.isFile }) {
                "Run python3 tools/prepare-mpv.py first."
            }
            check(
                phoneNativeFiles.all { it.isFile } &&
                    phoneLicensesDir.isDirectory &&
                    !phoneLicensesDir.listFiles().isNullOrEmpty()
            ) {
                "Run python3 tools/prepare-phone.py first."
            }
        }
    }

tasks.matching { it.name.matches(Regex("merge.*(JniLibFolders|Assets)")) }.configureEach {
    dependsOn(verifyNativeAssets)
}

dependencies {
    implementation("com.google.zxing:core:3.5.4")
    implementation("androidx.activity:activity:1.13.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.media:media:1.8.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    testImplementation("junit:junit:4.13.2")
}
