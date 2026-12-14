// Off-device test harness for Prism's engine, filesystem and game scan.
//
// It compiles the app's own Kotlin sources (core/, root/, game/RootScan.kt and
// game/GameInstall.kt) on a plain JVM, so the install pipeline and the root
// filesystem are exercised without a device. Everything that needs Android
// (the Compose UI and game/GameLocator.kt) is excluded, and android.util.Log
// has a stub in src/main/kotlin/android/util/Log.kt.
//
//   gradle -p tools/harness run        engine: install, uninstall, reorder, rollback
//   gradle -p tools/harness rootFs     root filesystem against a local sh
//   gradle -p tools/harness rootEngine engine driven through RootFs
//   gradle -p tools/harness scripts    the su script lines
//   gradle -p tools/harness scan       the game scan script and its parser
//   gradle -p tools/harness shell      the persistent root shell stays alive
//   gradle -p tools/harness allChecks  every suite

plugins {
    kotlin("jvm") version "2.0.21"
}

repositories {
    mavenCentral()
}

dependencies {
    // The app uses Android's bundled org.json; this is the same API on a JVM.
    implementation("org.json:json:20240303")
}

kotlin {
    jvmToolchain(17)
}

sourceSets["main"].kotlin.srcDir("../../app/src/main/java/org/vekendian/prism")
sourceSets["main"].kotlin.exclude("ui/**", "game/GameLocator.kt", "MainActivity.kt")

val suites = listOf(
    "run" to "HarnessKt",
    "rootFs" to "RootFsTestKt",
    "rootEngine" to "RootEngineTestKt",
    "scripts" to "ScriptTestKt",
    "scan" to "ScanTestKt",
    "shell" to "ShellTestKt"
)

suites.forEach { (name, main) ->
    tasks.register<JavaExec>(name) {
        group = "verification"
        description = "Runs the $name checks"
        mainClass.set(main)
        classpath = sourceSets["main"].runtimeClasspath
    }
}

tasks.register("allChecks") {
    group = "verification"
    description = "Runs every suite"
    dependsOn(suites.map { it.first })
}
