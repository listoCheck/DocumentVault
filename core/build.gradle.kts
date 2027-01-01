plugins { kotlin("jvm") }

kotlin { jvmToolchain(21) }
sourceSets.main { java.srcDir("../shared/ocr") }

dependencies {
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
