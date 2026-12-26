pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
rootProject.name = "kairo-mesh"
include(":kairomesh") // the mesh itself
include(":app")       // our own app: only the library's public API (KairoMesh)
