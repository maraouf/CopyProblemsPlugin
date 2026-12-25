import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

// Force jackson off the buildscript classpath onto the patched line. jackson-core 2.20.2 arrives
// transitively via the intellij-platform Gradle plugin and trips a Dependabot DoS alert
// (GHSA async-parser maxNumberLength bypass). It is a build-time-only dependency — not bundled into
// the plugin zip — and the vulnerable async-parser sink isn't reached by a normal build, but we pin
// the whole jackson family in lockstep to keep the alert quiet and the versions aligned.
buildscript {
    configurations.classpath {
        resolutionStrategy.force(
            "com.fasterxml.jackson.core:jackson-core:2.23.1",
            "com.fasterxml.jackson.core:jackson-databind:2.23.1",
            "com.fasterxml.jackson.core:jackson-annotations:2.23",
            "com.fasterxml.jackson.module:jackson-module-kotlin:2.23.1",
            // undertow-core 2.3.24.Final (transitive via the same plugin) trips a Dependabot DoS
            // alert (multipart/form-data on HTTP GET). Also build-time-only with an unreachable sink;
            // the fix is in the 2.4.x line.
            "io.undertow:undertow-core:2.4.4.Final",
        )
    }
}

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.2.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "com.moraouf"
version = "1.0.17"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        intellijIdeaCommunity("2022.3")
    }
}

java {
    // Select the compiler JDK only. JDK 17 isn't installed and we avoid downloading one, so build with
    // the installed JDK 21; the bytecode *target* is pinned to 17 on the Kotlin compile tasks below.
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// Pin the bytecode target to Java 17 (v61) so the plugin loads on the JBR 17 of 2022.2+ (build 222).
// 17 bytecode also runs on the JBR 21 of 2024.2+, so one build spans the whole 222–263.* range. Set on
// the compile tasks rather than via kotlin.jvmToolchain, because jvmToolchain couples the target to the
// compiler JDK and forces v65 (Java 21) bytecode that won't load on JBR 17 — verified the hard way.
// Expose sample/ as a Kotlin source root so the IDE gives SampleWithProblems.kt full code analysis.
// Outside a source root the Kotlin plugin turns code insight OFF (no module classpath to resolve
// against), which is why the demo file showed zero problems. It joins the main source set so it
// inherits the platform's bundled kotlin-stdlib on the analysis classpath; the file is excluded from
// the compile task below, since it deliberately contains errors and must not break the build or ship.
kotlin {
    sourceSets["main"].kotlin.srcDir("sample")
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    exclude("**/SampleWithProblems.kt")
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        // Pin language/API to 1.8 even though the compiler is 2.2.21. The plugin runs against the IDE's
        // OWN bundled kotlin-stdlib (1.7.x on the 222/223 floor — see kotlin.stdlib.default.dependency
        // in gradle.properties), not a stdlib we ship. The default 2.x language version makes the
        // compiler emit the stabilized enum `entries` member, which references kotlin.enums.EnumEntries
        // / EnumEntriesKt — a package added only in stdlib 1.9, absent at runtime on the older IDEs. That
        // is the "Package 'kotlin.enums' is not found" verifier failure / runtime NoClassDefFoundError.
        // EnumEntries is a 1.9 language feature, so 1.8 suppresses its generation; 1.8 is also the lowest
        // version the 2.2.x compiler accepts, and newer compilers reject it (2.5.0 needs 2.2+), so stay on
        // Kotlin 2.2.x until the platform floor moves. No code uses `.entries` (only individual constants and
        // exhaustive `when`s), so nothing depends on it. Re-check if the platform floor / compiler moves.
        apiVersion = KotlinVersion.KOTLIN_1_8
        languageVersion = KotlinVersion.KOTLIN_1_8
    }
}

intellijPlatform {
    sandboxContainer = file("${System.getProperty("user.home")}/.cache/copyproblems-sandbox")
    // Disabled: launches a full headless IDE that instantiates every Configurable to scrape searchable
    // text, which (a) adds a slow heavy step to every build and (b) crashes when an unrelated IDE-side
    // Configurable hits user-environment edge cases (e.g. a malformed Windows PATH tripping the Gradle
    // plugin's path parser). Our single Configurable is still findable by its display name in the
    // Settings search without this index. Set via the extension property — NOT by disabling the task,
    // which leaves prepareJarSearchableOptions expecting a build dir that the disabled task never makes.
    buildSearchableOptions = false
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "222"
            untilBuild = "263.*"
        }
    }
    // Which IDEs `verifyPlugin` runs the IntelliJ Plugin Verifier against. 2026.2 (build 262) is the
    // new until-build ceiling and the one we need to confirm; the community 2022.3 base covers the floor.
    pluginVerification {
        ides {
            // Community/Ultimate merged into one "IntelliJ IDEA" distribution as of 2025.3 (253); the
            // old IntellijIdeaCommunity coordinates stop at 2025.2, so 2026.2 must use the unified type.
            create(org.jetbrains.intellij.platform.gradle.IntelliJPlatformType.IntellijIdea, "2026.2")
            create(org.jetbrains.intellij.platform.gradle.IntelliJPlatformType.IntellijIdea, "2026.3")
            create(org.jetbrains.intellij.platform.gradle.IntelliJPlatformType.IntellijIdeaCommunity, "2022.3")
        }
    }
}

// The Gradle plugin refuses to launch IDEs older than 2023.3, so the default `runIde` fails against our
// 2022.3 build target. This task runs the plugin in a sandboxed 2026.3 instead (same IDE the verifier uses).
intellijPlatformTesting.runIde.register("runLatestIde") {
    type = org.jetbrains.intellij.platform.gradle.IntelliJPlatformType.IntellijIdea
    version = "2026.3"
}

// Stamp the Gradle `version` into version.properties so the settings panel can show it without the
// PluginManager/PluginManagerCore.getPlugin descriptor lookup (marked @ApiStatus.Internal on 2026.2+).
// Captured into a local so the execution-time filter closure doesn't read the Project (config cache).
tasks.processResources {
    val pluginVersion = project.version.toString()
    filesMatching("com/moraouf/copyproblems/version.properties") {
        filter<org.apache.tools.ant.filters.ReplaceTokens>("tokens" to mapOf("version" to pluginVersion))
    }
}

tasks.buildPlugin {
    destinationDirectory = layout.projectDirectory.dir("dist")
}
