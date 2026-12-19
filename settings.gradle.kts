pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("androidx.*")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
  }
}

rootProject.name = "NexoTransV"

include(
  ":app",
  ":core:model",
  ":core:common",
  ":core:ui",
  ":core:speech",
  ":core:media",
  ":core:translate",
  ":feature:models:api",
  ":feature:models:impl",
  ":feature:dubbing:api",
  ":feature:dubbing:impl",
  ":feature:settings:api",
  ":feature:settings:impl",
)
