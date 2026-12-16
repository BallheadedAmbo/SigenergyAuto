import java.io.File

plugins {
    id("com.android.application") version "8.7.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
}

// OneDrive sync locks Gradle intermediate directories on Windows; store build outputs in LOCALAPPDATA.
if (rootDir.absolutePath.contains("OneDrive", ignoreCase = true)) {
    val localBase = System.getenv("LOCALAPPDATA") ?: System.getProperty("java.io.tmpdir")
    allprojects {
        layout.buildDirectory.set(File(localBase, "SigenergyAutoBuild/${project.name}"))
    }
}
