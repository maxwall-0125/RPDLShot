plugins { id("com.android.application") }

import java.util.Properties
import java.io.FileInputStream

// 发布签名配置：从仓库根 keystore.properties 读取（该文件与 *.jks 均已 gitignore，不入库）。
// 密钥缺失（干净 clone / 无密钥环境）时，release 构建回退 debug 签名，保证工程仍可编译。
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties()
if (keystorePropsFile.exists()) {
    FileInputStream(keystorePropsFile).use { keystoreProps.load(it) }
}
val releaseStoreFile = keystoreProps.getProperty("storeFile")?.let { rootProject.file(it) }
val hasReleaseKey = keystorePropsFile.exists() && releaseStoreFile != null && releaseStoreFile.exists()

android {
    namespace = "io.github.maxwall.rpdlshot"
    compileSdk = 36
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "io.github.maxwall.rpdlshot"
        minSdk = 30
        targetSdk = 34
        versionCode = 50
        versionName = "1.7.1β"
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        encoding = "UTF-8"
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    signingConfigs {
        create("release") {
            if (hasReleaseKey) {
                storeFile = releaseStoreFile
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = if (hasReleaseKey) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = false
        }
        debug {
            // debug 沿用默认调试签名
        }
    }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation(files("libs/hiddenapibypass-6.2.jar"))
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("androidx.core:core:1.16.0")
}

