pluginManagement {
    repositories {
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "graft"

// 终端模组：可单独装、可被别的模组（含本仓库的 graft）用 jarJar 内嵌
include(":gterm")
