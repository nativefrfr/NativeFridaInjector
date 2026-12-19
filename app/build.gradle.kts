plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.nativepy.fridainjector"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.nativepy.fridainjector"
        minSdk = 30 // wireless debugging needs Android 11+
        targetSdk = 35
        versionCode = 16
        versionName = "1.15"
    }
    buildFeatures { compose = true }
    packaging { resources.excludes += setOf("META-INF/*") }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("com.github.MuntashirAkon:sun-security-android:1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    implementation("com.android.tools.build:apksig:8.7.3")
    implementation("org.tukaani:xz:1.10")

    testImplementation("junit:junit:4.13.2")
}
