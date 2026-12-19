import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
	id("net.neoforged.moddev")
	id("org.jetbrains.kotlin.jvm")
}

version = providers.gradleProperty("mod_version").get()
group = providers.gradleProperty("maven_group").get()
base.archivesName = "drop-stacker-neoforge"

val shared = rootProject.file("src/main")

sourceSets {
	main {
		// The loader-neutral code lives in the root (Fabric) project. Only the Fabric entrypoint is left out.
		kotlin.srcDir(shared.resolve("kotlin"))
		kotlin.exclude("dev/suwizx/dropstacker/DropStacker.kt")
		java.srcDir(shared.resolve("java"))
		resources.srcDir(shared.resolve("resources"))
		resources.exclude("fabric.mod.json")
	}
	// The gametest mod compiles against the shared classes but runs against the built jar, dropped
	// into the run's mods folder, so the run proves the release jar (and its jar-in-jar stdlib) loads.
	create("gametest") {
		compileClasspath += main.get().output
		// The same gametests the Fabric build runs, compiled unchanged against a stand-in @GameTest.
		kotlin.srcDir(rootProject.file("src/gametest/kotlin"))
	}
}

configurations["gametestCompileOnly"].extendsFrom(configurations.implementation.get())
configurations["gametestRuntimeClasspath"].exclude(group = "org.jetbrains.kotlin")

val installJar = tasks.register<Sync>("installJarForGameTest") {
	from(tasks.jar)
	into(layout.projectDirectory.dir("run/gametest/mods"))
}

neoForge {
	version = providers.gradleProperty("neoforge_version").get()
	addModdingDependenciesTo(sourceSets["gametest"])

	mods {
		register("drop_stacker") { sourceSet(sourceSets.main.get()) }
		register("drop_stacker_gametest") { sourceSet(sourceSets["gametest"]) }
	}

	runs {
		register("client") {
			client()
			gameDirectory = project.file("run/client")
		}
		register("gameTestServer") {
			type = "gameTestServer"
			sourceSet = sourceSets["gametest"]
			gameDirectory = project.file("run/gametest")
			loadedMods = listOf(mods["drop_stacker_gametest"])
		}
	}
}

// The same Kotlin that fabric-language-kotlin ships, so both jars are compiled and run on one version.
val kotlinVersion = providers.gradleProperty("fabric_kotlin_version").get().substringAfter("+kotlin.")

dependencies {
	// No KotlinForForge build accepts Minecraft 26.4 yet, so ship the stdlib inside the jar instead.
	implementation("org.jetbrains.kotlin:kotlin-stdlib:$kotlinVersion")
	"jarJar"("org.jetbrains.kotlin:kotlin-stdlib") {
		version {
			strictly("[$kotlinVersion,)")
			prefer(kotlinVersion)
		}
	}
}

tasks.processResources {
	val mcVersion = providers.gradleProperty("minecraft_version").get()
	val mcParts = mcVersion.split(".")
	val mcNextMinor = "${mcParts[0]}.${mcParts[1].toInt() + 1}"
	val props = mapOf(
		"version" to project.version,
		"minecraft_version" to mcVersion,
		"minecraft_next_minor" to mcNextMinor,
		"neoforge_version" to providers.gradleProperty("neoforge_version").get(),
	)
	props.forEach { (k, v) -> inputs.property(k, v) }

	filesMatching("META-INF/neoforge.mods.toml") {
		expand(props)
	}
}

tasks.jar {
	manifest { attributes("Implementation-Version" to project.version) }
	from(rootProject.file("LICENSE")) { rename { "LICENSE_drop-stacker" } }
}

tasks.withType<JavaCompile>().configureEach { options.release = 25 }
kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_25 } }
java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }

tasks.named("runGameTestServer") { dependsOn(installJar) }
tasks.check { dependsOn("runGameTestServer") }
