plugins { kotlin("jvm"); application; id("org.openjfx.javafxplugin") version "0.1.0" }

kotlin { jvmToolchain(21) }
application { mainClass.set("ru.documentvault.desktop.FxLauncherKt") }

javafx { version = "21.0.6"; modules = listOf("javafx.controls") }

dependencies {
    implementation(project(":core"))
    implementation("com.fasterxml.jackson.core:jackson-databind:2.19.2")
    implementation("net.sourceforge.tess4j:tess4j:5.13.0")
    implementation("org.openpnp:opencv:4.9.0-0")
    implementation("com.drewnoakes:metadata-extractor:2.19.0")
    implementation("org.apache.pdfbox:pdfbox:3.0.5")
    implementation("net.java.dev.jna:jna-platform:5.14.0")
    testImplementation(kotlin("test"))
    testImplementation(project(":server"))
    testImplementation("io.javalin:javalin:7.2.4")
}
tasks.test { useJUnitPlatform() }
