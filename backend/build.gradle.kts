plugins {
    java
    application
}

// NewPipe Sync's plain-Java parts (no Android), shared as they are: Save to Home Media's progress
// rows, Find torrents' search engine (Torrent Finder's port: sources, matching, web, finder), and
// the music player's genres, holidays, listening patterns, mixes and radio.
val phoneCode = tasks.register<Sync>("phoneCode") {
    from(rootProject.file("android/app/src/main/java")) {
        include("org/schabi/newpipe/homemedia/SaveProgress.java")
        include("org/schabi/newpipe/torrents/TorrentResult.java", "org/schabi/newpipe/torrents/Matching.java",
            "org/schabi/newpipe/torrents/FinderSettings.java", "org/schabi/newpipe/torrents/Web.java",
            "org/schabi/newpipe/torrents/PirateBay.java", "org/schabi/newpipe/torrents/Sources.java",
            "org/schabi/newpipe/torrents/Finder.java")
        include("org/schabi/newpipe/music/MusicSong.java", "org/schabi/newpipe/music/MusicGenres.java",
            "org/schabi/newpipe/music/MusicSeasons.java", "org/schabi/newpipe/music/MusicPatterns.java",
            "org/schabi/newpipe/music/MusicMix.java", "org/schabi/newpipe/music/MusicRadio.java",
            "org/schabi/newpipe/music/SongsLike.java")
    }
    into(layout.buildDirectory.dir("generated/phone"))
}

// Code shared with NewPipe Sync on Android (see android/README.md): phone sync, and the Home
// Media and Internet Archive services (NewPipe Extractor services, the same on both).
sourceSets {
    main {
        java.srcDir(rootProject.file("sync/java"))
        java.srcDir(rootProject.file("android/extractor/home"))
        java.srcDir(rootProject.file("android/extractor/archive"))
        java.srcDir(phoneCode)
    }
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.release.set(17)
}

dependencies {
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.2")
    implementation("org.xerial:sqlite-jdbc:3.55.0.0")
    // the JSON library NewPipe Extractor itself uses, at the same version
    implementation("com.github.TeamNewPipe:nanojson:e9d656ddb49a412a5a0a5d5ef20ca7ef09549996")
    // @Nonnull / @Nullable, as NewPipe Extractor's own code (and the shared Home Media and
    // Internet Archive services) use them
    compileOnly("com.google.code.findbugs:jsr305:3.0.2")
    // HTML parsing for Find torrents (NewPipe Extractor brings it at run time, at this version)
    compileOnly("org.jsoup:jsoup:1.24.1")
}

// The window's pages, served by the backend from inside the jar.
tasks.processResources {
    from(rootProject.file("web")) { into("web") }
    // the home media server's addresses and id, as NewPipe Sync has them
    from(rootProject.file("android/upstream.properties")) { into("npd") }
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
        // SQLite ships native code for every system; keep only Linux and macOS (x86-64 and ARM) and
        // Windows (x86-64, which Windows on ARM runs too).
        exclude("org/sqlite/native/Windows/x86/**", "org/sqlite/native/Windows/armv7/**", "org/sqlite/native/Windows/aarch64/**",
            "org/sqlite/native/FreeBSD/**", "org/sqlite/native/Linux-Android/**",
            "org/sqlite/native/Linux-Musl/**", "org/sqlite/native/Linux/x86/**", "org/sqlite/native/Linux/arm/**",
            "org/sqlite/native/Linux/armv6/**", "org/sqlite/native/Linux/armv7/**", "org/sqlite/native/Linux/ppc64/**",
            "org/sqlite/native/Linux/riscv64/**", "org/sqlite/native/Linux/s390x/**")
    }
}
