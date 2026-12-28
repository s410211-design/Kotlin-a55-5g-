plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.a55.autoboost"
    compileSdk = 35
    defaultConfig { applicationId = "dev.a55.autoboost"; minSdk = 26; targetSdk = 35; versionCode = 1; versionName = "0.1.0" }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies { testImplementation("junit:junit:4.13.2") }
