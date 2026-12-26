plugins {
  alias(libs.plugins.android.library)
}

// The oldest Android that OkHttp supports, API 21. It can't do ECH, so the suites in `android-ech`
// have nothing to say there, and TestBalloon, which they are written with, starts at API 23. What is
// worth knowing is that OkHttp set up for ECH still works on it, which is one JUnit 4 test.

// The same version as `android-ech`, for the same reason.
val okhttpVersion =
  providers
    .gradleProperty("okhttpVersion")
    .getOrElse(libs.versions.ech.okhttp.get())

if (okhttpVersion.endsWith("-SNAPSHOT")) {
  configurations.configureEach {
    resolutionStrategy.cacheChangingModulesFor(0, "seconds")
  }
}

android {
  namespace = "okhttp.testbed.android.minsdk"

  compileSdk {
    version = release(37)
  }

  defaultConfig {
    minSdk = 21
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  compileOptions {
    sourceCompatibility(JavaVersion.VERSION_11)
    targetCompatibility(JavaVersion.VERSION_11)
  }

  testOptions {
    targetSdk = 37
  }
}

dependencies {
  androidTestImplementation("com.squareup.okhttp3:okhttp:$okhttpVersion")
  androidTestImplementation("com.squareup.okhttp3:okhttp-android:$okhttpVersion")
  androidTestImplementation("com.squareup.okhttp3:okhttp-tls:$okhttpVersion")
  androidTestImplementation("com.squareup.okhttp3:mockwebserver3:$okhttpVersion")

  androidTestImplementation(libs.assertk)
  androidTestImplementation(libs.junit4)
  androidTestImplementation(libs.androidx.test.runner)
}

tasks
  .matching { it.name.startsWith("connected") && it.name.endsWith("AndroidTest") }
  .configureEach {
    dependsOn("checkPublicApiOnly")
  }
