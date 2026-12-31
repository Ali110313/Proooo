plugins { id("com.android.application") }

android {
    namespace = "com.example.proxyturbo"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.proxyturbo"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "3.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
