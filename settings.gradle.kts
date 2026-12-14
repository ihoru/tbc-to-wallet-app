pluginManagement {
    repositories {
        google()
        // CI runners often get HTTP 429 from Maven Central; there, read Central's artifacts from
        // Google's official mirror of it first. Local builds use Maven Central directly.
        if (System.getenv("CI") != null) maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Same Maven Central mirror on CI as in pluginManagement above.
        if (System.getenv("CI") != null) maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "TbcToWallet"
include(":app")
