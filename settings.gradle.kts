pluginManagement {
	repositories {
		maven {
			name = "Fabric"
			url = uri("https://maven.fabricmc.net/")
		}
		maven {
			name = "NeoForged"
			url = uri("https://maven.neoforged.net/releases")
		}
		mavenCentral()
		gradlePluginPortal()
	}

	plugins {
		id("net.fabricmc.fabric-loom") version providers.gradleProperty("loom_version")
		id("net.neoforged.moddev") version providers.gradleProperty("moddevgradle_version")
		id("org.jetbrains.kotlin.jvm") version providers.gradleProperty("fabric_kotlin_version").map { it.substringAfter("+kotlin.") }
	}
}

// Lets Gradle provision the Java 25 toolchain this Minecraft version needs, so the build and the
// runClient/runServer tasks work without a system-wide JDK 25 install.
plugins {
	id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

// Should match your modid
rootProject.name = "drop-stacker"

include("neoforge")
