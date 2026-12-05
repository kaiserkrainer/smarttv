plugins {
    id("com.android.application") version "8.6.1" apply false
    id("org.jetbrains.kotlin.android") version "2.0.20" apply false
    id("org.jetbrains.kotlin.jvm") version "2.0.20" apply false
}

// Windows path-length limit: pass -PbuildRoot=<short folder> to put build output somewhere with a short path.
(findProperty("buildRoot") as String?)?.let { root ->
    allprojects { layout.buildDirectory.set(file("$root/${project.name}")) }
}
