plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "app.icam.camera"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.icam.camera"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    implementation("androidx.camera:camera-video:1.4.2")
    implementation("androidx.camera:camera-extensions:1.4.2")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
}
