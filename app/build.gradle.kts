plugins { id("com.android.application") }

android {
    namespace = "io.github.maxwall.rpdlshot"
    compileSdk = 36
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "io.github.maxwall.rpdlshot"
        minSdk = 30
        targetSdk = 34
        versionCode = 10
        versionName = "1.5.3"
    }

    buildFeatures { aidl = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        encoding = "UTF-8"
    }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("androidx.core:core:1.16.0")
}
