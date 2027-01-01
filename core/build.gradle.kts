plugins { kotlin("jvm") }

kotlin { jvmToolchain(21) }
sourceSets.main { java.srcDirs("../shared/ocr", "../shared/sync") }

dependencies {
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
