rootProject.name = "okhttp-testbed"

pluginManagement {
  repositories {
    // Google first, limited to its own groups, so the Android plugin is never looked up on the plugin
    // portal or Maven Central. Under load those answer 429 instead of 404, which fails the build.
    google {
      mavenContent {
        includeGroupAndSubgroups("androidx")
        includeGroupAndSubgroups("com.android")
        includeGroupAndSubgroups("com.google")
      }
    }
    gradlePluginPortal()
    mavenCentral()
  }
}

dependencyResolutionManagement {
  repositories {
    google {
      mavenContent {
        includeGroupAndSubgroups("androidx")
        includeGroupAndSubgroups("com.android")
        includeGroupAndSubgroups("com.google")
      }
    }
    mavenCentral()
    maven("https://central.sonatype.com/repository/maven-snapshots/") {
      mavenContent {
        snapshotsOnly()
      }
    }
  }
}

include(":containers")
include(":network")
include(":ech-fixture")
include(":android-ech")
include(":android-ech:min-sdk")
