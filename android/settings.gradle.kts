pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    resolutionStrategy {
        eachPlugin {
            // Resolve the same published KSP module directly if the marker lookup is unavailable.
            if (requested.id.id == "com.google.devtools.ksp" && requested.version == "2.2.21-2.0.4") {
                useModule("com.google.devtools.ksp:symbol-processing-gradle-plugin:2.2.21-2.0.4")
            }
        }
    }
}
dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }
rootProject.name = "Vuelty"
include(":app")
