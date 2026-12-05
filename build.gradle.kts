plugins {
    java
    id("xyz.jpenilla.run-paper") version "3.1.0"
}

group = "brokoli5191"
version = project.property("version") as String

base.archivesName = "ClaudeChat"

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

val sqliteVersion = "3.54.1.0"

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.+")
    compileOnly("org.xerial:sqlite-jdbc:$sqliteVersion")

    testImplementation("io.papermc.paper:paper-api:26.3.build.+")
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.xerial:sqlite-jdbc:$sqliteVersion")
}

tasks.test {
    useJUnitPlatform()
}

tasks.processResources {
    inputs.property("version", project.version)
    filesMatching("plugin.yml") {
        expand("version" to project.version, "sqliteVersion" to sqliteVersion)
    }
}

tasks.runServer {
    minecraftVersion("26.3")
    jvmArgs("-Xmx2G")
}
