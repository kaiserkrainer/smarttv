import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The computer version: the same engine as the TV box (../app/src/main/java), with a browser window as the screen.
plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

val appVersion = "0.1"
version = appVersion

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

sourceSets["main"].apply {
    // the engine is shared with the box; only its Android screens and service stay behind
    kotlin.srcDir("../app/src/main/java")
    kotlin.exclude("**/PlayerActivity.kt", "**/SmartService.kt", "**/Look.kt", "**/Candy.kt", "**/KeyWatcher.kt", "**/RemoteButtons.kt", "**/SantaHats.kt", "**/Festive.kt", "**/FestiveSound.kt")
}

// the tablet/phone page (shared with the box) goes in with the player page
tasks.processResources { from("../../web") { into("assets") } }

dependencies {
    implementation("org.json:json:20240303")                 // built into Android, needed on a computer
    implementation("org.xerial:sqlite-jdbc:3.47.1.0")         // the database
    implementation("com.google.code.gson:gson:2.10.1")        // streaming JSON reader (as Android's)
    implementation("net.sf.kxml:kxml2:2.3.0")                 // XML pull parser (the one Android uses)
    implementation("com.anthropic:anthropic-java:3.8.0")
}

application {
    mainClass.set("tv.smartchannel.DesktopKt")
    applicationName = "smart-channel"
    applicationDefaultJvmArgs = listOf("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
}

tasks.jar { manifest { attributes("Implementation-Version" to appVersion) } }

// The parts of Java the app uses (found with jdeps), so the Java built into the package stays small. Extra character
// sets are for guides in Baltic and other encodings; elliptic-curve crypto is for https.
val javaModules = listOf("java.base", "java.desktop", "java.logging", "java.management", "java.naming", "java.net.http",
    "java.sql", "java.xml", "jdk.charsets", "jdk.crypto.ec", "jdk.unsupported").joinToString(",")

// A ready-to-run app for the system this is run on, with its own Java inside (nothing else to install):
//   gradle :desktop:packageApp  ->  <build>/package/Smart Channel Player  (Smart Channel Player.app on a Mac)
// Each system's package has to be made on that system (Windows on Windows, and so on).
tasks.register<Exec>("packageApp") {
    group = "distribution"
    description = "Builds a self-contained Smart Channel Player for this system."
    dependsOn("installDist")
    val os = System.getProperty("os.name").lowercase()
    val win = "win" in os
    val mac = "mac" in os
    val lib = layout.buildDirectory.dir("install/smart-channel/lib").get().asFile
    val dest = layout.buildDirectory.dir("package").get().asFile
    val icon = file("icons/smart-channel." + when { win -> "ico"; mac -> "icns"; else -> "png" })
    doFirst { dest.deleteRecursively() }
    executable = File(System.getProperty("java.home"), "bin/jpackage" + if (win) ".exe" else "").path
    args(listOf(
        "--type", "app-image", "--name", "Smart Channel Player", "--app-version", appVersion,
        "--vendor", "Smart Channel", "--description", "One channel that picks what's worth watching",
        "--input", lib.path, "--main-jar", "desktop-$appVersion.jar", "--main-class", "tv.smartchannel.DesktopKt",
        "--java-options", "-Dfile.encoding=UTF-8", "--icon", icon.path,
        "--add-modules", javaModules,
        "--jlink-options", "--strip-debug --no-man-pages --no-header-files --strip-native-commands",
        "--dest", dest.path))
}
