// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
}

if (System.getProperty("os.name").contains("Windows", ignoreCase = true) &&
    rootDir.absolutePath.contains("OneDrive", ignoreCase = true)
) {
    val externalBuildRoot = file("C:/GradleBuilds/AppAR")
    layout.buildDirectory.set(externalBuildRoot.resolve("root"))
    subprojects {
        layout.buildDirectory.set(externalBuildRoot.resolve(name))
    }
}