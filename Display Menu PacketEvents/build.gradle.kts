plugins { `java-library` }

group = "org.broken.arrow.library"
version = "3.0.0-SNAPSHOT"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.codemc.io/repository/maven-releases/")
}
val paperApiVersion = providers.gradleProperty("displayPaperApiVersion").orElse("26.3.build.249-stable")
dependencies {
    api(project(":display-menu-library"))
    compileOnly("io.papermc.paper:paper-api:${paperApiVersion.get()}")
    compileOnly("com.github.retrooper:packetevents-spigot:2.14.0")
}
