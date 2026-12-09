plugins {
    kotlin("jvm") version "2.5.0"
    id("com.gradleup.shadow") version "9.6.1"
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.thenextlvl.net/releases")
}

dependencies {
    compileOnly("dev.folia:folia-api:26.3.+")
    compileOnly("net.thenextlvl:worlds:4.5.1")
    implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8")
    implementation("com.zaxxer:HikariCP:7.0.2")
    implementation("org.xerial:sqlite-jdbc:3.49.1.0")
    implementation("com.mysql:mysql-connector-j:26.10.0")

    testImplementation(kotlin("test"))
    testImplementation("dev.folia:folia-api:26.3.+")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(25)
}

tasks {
    build {
        dependsOn(shadowJar)
    }

    shadowJar {
        mergeServiceFiles()
        // sqlite-jdbc 使用 JNI，重定位后 native 类名不匹配（org.sqlite.core.NativeDB），保持原包名
        relocate("com.zaxxer.hikari", "com.luminolcraft.speedRunMatch.shaded.hikari")
        relocate("com.mysql", "com.luminolcraft.speedRunMatch.shaded.mysql")
    }

    test {
        useJUnitPlatform()
    }

    processResources {
        val props = mapOf("version" to version)
        filesMatching("plugin.yml") {
            expand(props)
        }
    }
}
