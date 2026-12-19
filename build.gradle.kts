import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
	id("net.fabricmc.fabric-loom")
	`maven-publish`
	id("org.jetbrains.kotlin.jvm")
}

version = providers.gradleProperty("mod_version").get()
group = providers.gradleProperty("maven_group").get()

repositories {
	// Add repositories to retrieve artifacts from in here.
	// You should only use this when depending on other mods because
	// Loom adds the essential maven repositories to download Minecraft and libraries from automatically.
	// See https://docs.gradle.org/current/userguide/declaring_repositories.html
	// for more information about repositories.
}

loom {
	mods {
		register("drop-stacker") {
			sourceSet(sourceSets.main.get())
		}
	}
}

fabricApi {
	// Server gametests live in their own `gametest` source set and mod, so none of it ships in the
	// release jar. Loom wires `runGameTest` into `check`, which means `./gradlew build` runs them.
	configureTests {
		createSourceSet = true
		modId = "drop-stacker-gametest"
		enableGameTests = true
		enableClientGameTests = false
		eula = true
	}
}

dependencies {
	// To change the versions see the gradle.properties file
	minecraft("com.mojang:minecraft:${providers.gradleProperty("minecraft_version").get()}")
	implementation("net.fabricmc:fabric-loader:${providers.gradleProperty("loader_version").get()}")

	// Fabric API. This is technically optional, but you probably want it anyway.
	// Loom 1.19 has no modImplementation: intermediary is 0.0.0 for this Minecraft
	// era, so mod dependencies are consumed directly with no remapping step.
	implementation("net.fabricmc.fabric-api:fabric-api:${providers.gradleProperty("fabric_api_version").get()}")
	implementation("net.fabricmc:fabric-language-kotlin:${providers.gradleProperty("fabric_kotlin_version").get()}")
}

tasks.processResources {
	val props = mapOf(
		"version" to project.version,
		"loader_version" to providers.gradleProperty("loader_version").get(),
		"minecraft_version" to providers.gradleProperty("minecraft_version").get(),
		"fabric_api_version" to providers.gradleProperty("fabric_api_version").get().substringBefore("+"),
		"fabric_kotlin_version" to providers.gradleProperty("fabric_kotlin_version").get(),
	)
	props.forEach { (k, v) -> inputs.property(k, v) }

	filesMatching("fabric.mod.json") {
		expand(props)
	}
}

tasks.withType<JavaCompile>().configureEach {
	options.release = 25
}

kotlin {
	compilerOptions {
		jvmTarget = JvmTarget.JVM_25
	}
}

java {
	// Minecraft 26.4 runs on Java 25. Pinning the toolchain means compilation and the run tasks all
	// use it, rather than silently falling back to whatever JVM Gradle happens to be running on.
	toolchain {
		languageVersion = JavaLanguageVersion.of(25)
	}

	// Loom will automatically attach sourcesJar to a RemapSourcesJar task and to the "build" task
	// if it is present.
	// If you remove this line, sources will not be generated.
	withSourcesJar()

	sourceCompatibility = JavaVersion.VERSION_25
	targetCompatibility = JavaVersion.VERSION_25
}

tasks.jar {
	inputs.property("projectName", project.name)

	from("LICENSE") {
		rename { "${it}_${project.name}" }
	}
}

// configure the maven publication
publishing {
	publications {
		register<MavenPublication>("mavenJava") {
			from(components["java"])
		}
	}

	// See https://docs.gradle.org/current/userguide/publishing_maven.html for information on how to set up publishing.
	repositories {
		// Add repositories to publish to here.
		// Notice: This block does NOT have the same function as the block in the top level.
		// The repositories here will be used for publishing your artifact, not for
		// retrieving dependencies.
	}
}
