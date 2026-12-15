plugins {
    java
    application
}

// Phone sync code shared with NewPipe Sync on Android (see android/README.md).
sourceSets {
    main {
        java.srcDir(rootProject.file("sync/java"))
    }
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.release.set(17)
}

dependencies {
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    implementation("org.xerial:sqlite-jdbc:3.55.0.0")
    // the JSON library NewPipe Extractor itself uses, at the same version
    implementation("com.github.TeamNewPipe:nanojson:e9d656ddb49a412a5a0a5d5ef20ca7ef09549996")
}

// The window's pages, served by the backend from inside the jar.
tasks.processResources {
    from(rootProject.file("web")) { into("web") }
}

application {
    mainClass.set("npd.Main")
}

// One self-contained jar with every dependency inside.
tasks.register<Jar>("fatJar") {
    archiveFileName.set("newpipe-desktop.jar")
    destinationDirectory.set(layout.buildDirectory.dir("dist"))
    manifest { attributes("Main-Class" to "npd.Main") }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(sourceSets.main.get().output)
    dependsOn(configurations.runtimeClasspath)
    from({ configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) } }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/9/module-info.class", "module-info.class")
        // SQLite ships native code for every system; keep only Linux and macOS (x86-64 and ARM).
        exclude("org/sqlite/native/Windows/**", "org/sqlite/native/FreeBSD/**", "org/sqlite/native/Linux-Android/**",
            "org/sqlite/native/Linux-Musl/**", "org/sqlite/native/Linux/x86/**", "org/sqlite/native/Linux/arm/**",
            "org/sqlite/native/Linux/armv6/**", "org/sqlite/native/Linux/armv7/**", "org/sqlite/native/Linux/ppc64/**",
            "org/sqlite/native/Linux/riscv64/**", "org/sqlite/native/Linux/s390x/**")
    }
}
