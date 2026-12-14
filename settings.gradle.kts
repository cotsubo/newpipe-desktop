rootProject.name = "newpipe-desktop"

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven(url = "https://jitpack.io")
    }
}

include("backend")
