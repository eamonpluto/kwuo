pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "kwuo"
include(":core-session")
include(":core-catalog")
include(":core-exec")
include(":core-sftp")
include(":core-terminal:terminal-emulator")
include(":core-terminal:terminal-view")
include(":app")
