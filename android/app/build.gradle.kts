import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val lanPreview = providers.gradleProperty("crownLanPreview").orNull == "true"
val ocrInput = providers.gradleProperty("crownOcrCandidateDir").orNull?.let { file(it) }
val ocrAssets by tasks.registering(Copy::class) {
    onlyIf { ocrInput != null }
    val hashes = mapOf(
        "tesseract4android-4.9.0.aar" to "bce5d6413a1a5ae3d7240033fbbc851ba3217d0a08d9769400e17a077f42cb2a",
        "rus.traineddata" to "e16e5e036cce1d9ec2b00063cf8b54472625b9e14d893a169e2b0dedeb4df225",
        "eng.traineddata" to "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2",
    )
    ocrInput?.let { dir ->
        inputs.files(hashes.keys.map(dir::resolve))
        from(dir) { include("rus.traineddata", "eng.traineddata"); into("tessdata") }
        from(dir.resolve("licenses")) { include("*.txt"); into("licenses/ocr") }
    }
    into(layout.buildDirectory.dir("generated/embedded-ocr"))
    doFirst {
        for ((name, expected) in hashes) {
            val digest = MessageDigest.getInstance("SHA-256")
            requireNotNull(ocrInput).resolve(name).inputStream().use { input ->
                val buffer = ByteArray(65_536)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            check(digest.digest().joinToString("") { "%02x".format(it) } == expected) { "Неверный SHA-256 OCR: $name" }
        }
    }
}

android {
    namespace = "ru.crown.finance"
    compileSdk = 36

    defaultConfig {
        applicationId = "ru.crown.finance.preview"
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = 30
        versionName = if (ocrInput != null) "0.1.0-dev30-ocr" else "0.1.0-dev30"
        if (ocrInput != null) ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    if (lanPreview) {
        flavorDimensions += "network"
        productFlavors.create("lan") {
            dimension = "network"
            applicationIdSuffix = ".lan"
            versionNameSuffix = "-lan"
            versionCode = 35
            versionName = if (ocrInput == null) "0.1.0-dev35" else "0.1.0-dev35-ocr"
        }
    } else {
        sourceSets["main"].java.srcDir("src/noLan/java")
    }

    buildFeatures { compose = true }
    sourceSets["main"].assets.srcDir(rootProject.file("../shared/android-fixtures"))
    sourceSets["androidTest"].assets.srcDir(layout.projectDirectory.dir("schemas"))
    sourceSets["main"].java.srcDir(if (ocrInput == null) "src/noOcr/java" else "src/offlineOcr/java")
    if (ocrInput != null) {
        sourceSets["debug"].manifest.srcFile("src/offlineOcr/AndroidManifest.xml")
        sourceSets["main"].java.srcDir(rootProject.file("../tools/android-ocr-probe/src/main/java"))
        sourceSets["main"].java.exclude("**/OcrLifecycleHostActivity.java")
        sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/embedded-ocr"))
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

ksp { arg("room.schemaLocation", layout.projectDirectory.dir("schemas").asFile.path) }

if (ocrInput != null) {
    tasks.named("preBuild") { dependsOn(ocrAssets) }
    tasks.matching { it.name.startsWith("pre") && it.name.endsWith("ReleaseBuild") }.configureEach {
        doFirst { error("Локальный OCR-кандидат доступен в проверочной debug-сборке") }
    }
}

dependencies {
    if (lanPreview) add("lanImplementation", "com.google.zxing:core:3.5.4")
    ocrInput?.let { dir ->
        implementation(files(dir.resolve("tesseract4android-4.9.0.aar")))
        implementation("androidx.exifinterface:exifinterface:1.4.2")
    }
    implementation(platform("androidx.compose:compose-bom:2025.12.01"))
    implementation("androidx.activity:activity-compose:1.12.2")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0")
    implementation("androidx.room:room-runtime:2.8.4")
    ksp("androidx.room:room-compiler:2.8.4")
    implementation("net.zetetic:sqlcipher-android:4.13.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.83")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
