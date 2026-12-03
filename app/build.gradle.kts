plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.pococam"
    compileSdk = 34
    defaultConfig { applicationId = "com.pococam"; minSdk = 29; targetSdk = 34; versionCode = 1; versionName = "1.0" }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    val v = "1.3.4"
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.camera:camera-core:$v")
    implementation("androidx.camera:camera-camera2:$v")
    implementation("androidx.camera:camera-lifecycle:$v")
    implementation("androidx.camera:camera-video:$v")
    implementation("androidx.camera:camera-view:$v")
    implementation("com.google.mlkit:segmentation-selfie:16.0.0-beta6")
}
