plugins { `java-library` }

group = "org.broken.arrow.library"
version = "3.0.0-SNAPSHOT"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}
val paperApiVersion = providers.gradleProperty("displayPaperApiVersion").orElse("26.3.build.249-stable")
dependencies {
    api(project(":menu-core"))
    compileOnly("io.papermc.paper:paper-api:${paperApiVersion.get()}")
    testImplementation("io.papermc.paper:paper-api:${paperApiVersion.get()}")
    testImplementation("org.junit.jupiter:junit-jupiter:5.12.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.12.2")
}
tasks.test { useJUnitPlatform() }
