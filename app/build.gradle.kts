import java.util.Properties
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}
android {
    namespace = "com.energy.ledger"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "com.energy.ledger"
        resValue("string", "ledger_package", "com.energy.ledger")
        minSdk = 26
        targetSdk = 34
        versionCode = 15
        versionName = "3.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true; buildConfig = true }
    val localSigning = rootProject.file("keystore.properties")
    if (localSigning.isFile) {
        val keys = Properties().apply { localSigning.inputStream().use { load(it) } }
        signingConfigs.create("production") {
            storeFile = rootProject.file(keys.getProperty("storeFile"))
            storePassword = keys.getProperty("storePassword")
            keyAlias = keys.getProperty("keyAlias")
            keyPassword = keys.getProperty("keyPassword")
            storeType = "JKS"
        }
    }
    buildTypes.getByName("release") {
        signingConfig = signingConfigs.findByName("production")
        isMinifyEnabled = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
    tasks.matching { it.name == "preReleaseBuild" }.configureEach {
        doFirst { check(localSigning.isFile) { "Release requires the original local keystore.properties" } }
    }
    // Keep on-device verification independent of the installed ledger and its data.
    if (providers.gradleProperty("isolatedLedger").isPresent) {
        buildTypes.getByName("debug") {
            applicationIdSuffix = ".verification"
            resValue("string", "ledger_package", "com.energy.ledger.verification")
        }
    }
    // Fixtures belong only to the two test variants, never to the installable app.
    sourceSets.getByName("test").java.srcDir("src/sharedTest/java")
    sourceSets.getByName("androidTest").apply {
        java.srcDir("src/sharedTest/java")
        assets.srcDir("$projectDir/schemas")
    }
    // Optional host-side Android verification. No device image or test framework is packaged.
    if (providers.gradleProperty("hostAndroid").isPresent) {
        sourceSets.getByName("test").apply {
            java.srcDirs("src/hostTest/java", "src/androidTest/java")
            resources.srcDir("src/hostTest/resources")
            resources.srcDir("$projectDir/schemas")
        }
        testOptions.unitTests.isIncludeAndroidResources = true
        tasks.withType<Test>().configureEach {
            systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
            systemProperty("ledger.hostAndroid", "true")
            maxHeapSize = "2g"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("androidx.datastore:datastore-preferences:1.1.6")
    implementation("androidx.work:work-runtime-ktx:2.10.2")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    if (providers.gradleProperty("hostAndroid").isPresent) {
        testImplementation("org.robolectric:robolectric:4.16.1")
        testImplementation("androidx.test.ext:junit:1.2.1")
        testImplementation("androidx.compose.ui:ui-test-junit4")
    }
    testImplementation("org.xerial:sqlite-jdbc:3.41.2.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}

// Windows JDK reads @argfiles in the system code page. Use ASCII file URIs
// in a manifest so a UTF-8 project directory works even on legacy locales.
if (System.getProperty("os.name").startsWith("Windows") && projectDir.path.any { it.code > 127 }) {
    tasks.withType<Test>().configureEach {
        doFirst {
            val pathJar = File(System.getProperty("java.io.tmpdir"), "ledger-${projectDir.path.hashCode()}-$name.jar")
            val manifest = Manifest()
            manifest.mainAttributes.putValue("Manifest-Version", "1.0")
            manifest.mainAttributes.putValue("Class-Path", classpath.files.joinToString(" ") {
                it.toURI().toASCIIString()
            })
            JarOutputStream(pathJar.outputStream(), manifest).close()
            classpath = files(pathJar)
        }
    }
}
