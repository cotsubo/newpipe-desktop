#!/usr/bin/env python3
"""
Turns a checkout of the official NewPipe into NewPipe Sync: copies in the sync code and makes a
few small edits to NewPipe's own files. Every edit looks for one exact piece of NewPipe's code;
if a newer NewPipe moved or changed it, this stops with an error instead of building something
half-patched. Fix the anchor here and run again on a fresh checkout.

    python3 android/apply.py path/to/NewPipe [--cert-sha256 HEX]

Prints the versionCode and versionName to build with (see android.yml).
"""
import argparse
import pathlib
import re
import shutil
import subprocess
import sys

HERE = pathlib.Path(__file__).resolve().parent
REPO = HERE.parent
UPDATE_URL = "https://github.com/cotsubo/newpipe-desktop/releases/download/android-update/data.json"


def props():
    out = {}
    for line in (HERE / "upstream.properties").read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("newpipe", help="a checkout of TeamNewPipe/NewPipe at the tag in upstream.properties")
    ap.add_argument("--cert-sha256", help="SHA-256 of the signing certificate (default: upstream.properties)")
    args = ap.parse_args()
    p = props()
    cert = (args.cert_sha256 or p.get("cert_sha256") or "").lower()
    np = pathlib.Path(args.newpipe).resolve()
    main_dir = np / "app/src/main"
    if not (main_dir / "java/org/schabi/newpipe/App.kt").exists():
        sys.exit(f"apply: {np} is not a NewPipe checkout")
    if (main_dir / "java/org/schabi/newpipe/sync").exists():
        sys.exit("apply: NewPipe Sync is already applied here; use a fresh checkout")

    def edit(rel, old, new):
        f = np / rel
        s = f.read_text(encoding="utf-8")
        n = s.count(old)
        if n != 1:
            sys.exit(f"apply: {rel}: expected this exactly once, found it {n} times:\n{old}")
        f.write_text(s.replace(old, new), encoding="utf-8")

    # 1. the code: NewPipe Sync's Android part, and the sync code shared with the Mac app
    shutil.copytree(HERE / "app/src/main", main_dir, dirs_exist_ok=True)
    shutil.copytree(REPO / "sync/java/npd", main_dir / "java/npd")

    # 2. start syncing when the app starts
    edit("app/src/main/java/org/schabi/newpipe/App.kt",
         "        configureRxJavaErrorHandler()\n",
         "        configureRxJavaErrorHandler()\n\n"
         "        // NewPipe Sync: sync with the paired Mac. Not in the crash reporter's own process\n"
         "        // (ACRA): WorkManager isn't set up there, so after any crash that process crashed\n"
         "        // too, at every start (\"NewPipe Sync keeps stopping\").\n"
         "        if (!isACRASenderServiceProcess()) {\n"
         "            org.schabi.newpipe.sync.NpdSync.init(this)\n"
         "        }\n")

    # 3. "Import database" replaces the library: the next sync starts afresh. Marked just before
    #    the file is replaced (the rest of the import may never finish), and again at the end.
    backup = "app/src/main/java/org/schabi/newpipe/settings/BackupRestoreSettingsFragment.java"
    edit(backup,
         "            // replace the current database\n            if (!manager.extractDb(file)) {",
         "            // NewPipe Sync: the next sync starts afresh\n"
         "            org.schabi.newpipe.sync.NpdSync.databaseReplaced(requireContext());\n"
         "            // replace the current database\n            if (!manager.extractDb(file)) {")
    edit(backup,
         "    private void finishImport(final Uri importDataUri) {\n",
         "    private void finishImport(final Uri importDataUri) {\n"
         "        org.schabi.newpipe.sync.NpdSync.databaseReplaced(requireContext());\n"
         "        // NewPipe Sync: its own data in the file, as chosen before (backup/BackupUi)\n"
         "        org.schabi.newpipe.backup.BackupUi.atFinish(requireContext());\n")

    # 4. Settings → Sync with your Mac (above Backup and restore)
    edit("app/src/main/res/xml/main_settings.xml",
         '    <PreferenceScreen\n        android:fragment="org.schabi.newpipe.settings.BackupRestoreSettingsFragment"',
         '    <PreferenceScreen\n'
         '        android:fragment="org.schabi.newpipe.homemedia.HomeMediaSettingsFragment"\n'
         '        android:icon="@drawable/ic_home"\n'
         '        android:title="Home media"\n'
         '        app:iconSpaceReserved="false" />\n\n'
         '    <PreferenceScreen\n'
         '        android:fragment="org.schabi.newpipe.sync.SyncSettingsFragment"\n'
         '        android:icon="@drawable/ic_computer"\n'
         '        android:title="Sync with your Mac"\n'
         '        app:iconSpaceReserved="false" />\n\n'
         '    <PreferenceScreen\n        android:fragment="org.schabi.newpipe.settings.BackupRestoreSettingsFragment"')

    # 5. the screen the Mac's pairing code opens
    edit("app/src/main/AndroidManifest.xml",
         "    </application>",
         "        <!-- NewPipe Sync: the Mac's pairing page opens this -->\n"
         "        <activity\n"
         '            android:name=".sync.PairActivity"\n'
         '            android:configChanges="orientation|screenSize|screenLayout|keyboardHidden"\n'
         '            android:excludeFromRecents="true"\n'
         '            android:exported="true"\n'
         '            android:label="Pair with your Mac"\n'
         '            android:taskAffinity=""\n'
         '            android:theme="@style/RouterActivityThemeDark">\n'
         "            <intent-filter>\n"
         '                <action android:name="android.intent.action.VIEW" />\n'
         '                <category android:name="android.intent.category.DEFAULT" />\n'
         '                <category android:name="android.intent.category.BROWSABLE" />\n'
         '                <data android:scheme="newpipesync" android:host="pair" />\n'
         "            </intent-filter>\n"
         "        </activity>\n"
         "    </application>")

    # 6. the app's name (built with -DpackageSuffix=.sync, so it installs beside NewPipe)
    edit("app/build.gradle.kts",
         'resValue("string", "app_name", "NewPipe $suffix")',
         'resValue("string", "app_name", "NewPipe Sync")')

    # 7. NewPipe's own update check looks at NewPipe Sync's releases instead of newpipe.net
    edit("app/src/main/java/org/schabi/newpipe/NewVersionWorker.kt",
         '"https://newpipe.net/api/data.json"', f'"{UPDATE_URL}"')
    if cert:
        if not re.fullmatch(r"[0-9a-f]{64}", cert):
            sys.exit("apply: --cert-sha256 must be 64 hex digits")
        edit("app/src/main/java/org/schabi/newpipe/util/ReleaseVersionUtil.kt",
             '"cb84069bd68116bafae5ee4ee5b08a567aa6d898404e7cb12f9e756df5cf5cab"', f'"{cert}"')
    # … about every hour, not every 6 (GitHub's downloads carry no Expires header, so NewPipe's
    #   minimum is what applies), so a new version is installed within an hour or two …
    edit("app/src/main/java/org/schabi/newpipe/util/ReleaseVersionUtil.kt",
         "        val nowPlus6Hours = ZonedDateTime.now().plusHours(6)\n",
         "        val nowPlus6Hours = ZonedDateTime.now().plusHours(1) // NewPipe Sync: hourly\n")
    # … and installs what it finds itself (sync/SelfUpdate.java): unasked while the app isn't in
    #   use (Android 12+, once allowed to install apps), else one tap on a notification. Not the
    #   browser, which NewPipe opens (still the fallback if this fails).
    edit("app/src/main/java/org/schabi/newpipe/NewVersionWorker.kt",
         "        // A pending intent to open the apk location url in the browser.\n",
         "        // NewPipe Sync: downloads and installs the update itself (sync/SelfUpdate.java)\n"
         "        if (apkLocationUrl != null && org.schabi.newpipe.sync.SelfUpdate.handle(\n"
         "                applicationContext, versionName, apkLocationUrl, versionCode,\n"
         "                inputData.getBoolean(IS_MANUAL, false)\n"
         "            )\n"
         "        ) {\n"
         "            return\n"
         "        }\n\n"
         "        // A pending intent to open the apk location url in the browser.\n")
    edit("app/src/main/AndroidManifest.xml",
         '    <uses-permission android:name="android.permission.INTERNET" />\n',
         '    <uses-permission android:name="android.permission.INTERNET" />\n'
         "    <!-- NewPipe Sync installs its own updates (sync.SelfUpdate) -->\n"
         '    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />\n'
         '    <uses-permission android:name="android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION" />\n')
    edit("app/src/main/AndroidManifest.xml",
         "    </application>",
         "        <!-- NewPipe Sync: how its own updates went, and that one was installed -->\n"
         "        <receiver\n"
         '            android:name=".sync.SelfUpdateReceiver"\n'
         '            android:exported="false">\n'
         "            <intent-filter>\n"
         '                <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />\n'
         "            </intent-filter>\n"
         "        </receiver>\n"
         "    </application>")
    edit("app/src/main/res/values/strings.xml",
         '<string name="updates_setting_description">Show a notification to prompt app update '
         'when a new version is available</string>',
         '<string name="updates_setting_description">Download and install new versions by '
         'themselves</string>')

    # 8. keep classes only named in XML (R8 would drop them; NewPipe keeps its own the same way)
    with open(np / "app/proguard-rules.pro", "a", encoding="utf-8") as f:
        f.write("\n## NewPipe Sync\n-keep class org.schabi.newpipe.sync.** { *; }\n-keep class npd.sync.** { *; }\n-keep class org.schabi.newpipe.homemedia.** { *; }\n-keep class org.schabi.newpipe.extractor.services.home.** { *; }\n")

    # 9. NewPipe Extractor with our fixes (android/extractor/*.patch, e.g. videos that stop after a
    #    minute): a copy of the extractor version this NewPipe uses (or the newer one
    #    upstream.properties names in extractor_tag), next to the checkout, built in with
    #    NewPipe's own switch for a local extractor.
    patches = sorted((HERE / "extractor").glob("*.patch"))
    if True:   # always now: Home Media (android/extractor/home) is added to the extractor too
        toml = (np / "gradle/libs.versions.toml").read_text(encoding="utf-8")
        ref = re.search(r'^teamnewpipe-newpipe-extractor = "([^"]+)"', toml, re.M)
        if not ref:
            sys.exit("apply: could not find NewPipe Extractor's version in gradle/libs.versions.toml")
        version = p.get("extractor_tag") or ref.group(1)
        print(f"apply: NewPipe Extractor {version}", file=sys.stderr)
        ext = np.parent / "NewPipeExtractor"
        if ext.exists():
            sys.exit(f"apply: {ext} exists already; remove it (apply.py makes a fresh copy)")
        url = "https://github.com/TeamNewPipe/NewPipeExtractor.git"
        git = dict(check=True, stdout=sys.stderr)   # stdout carries the version lines below
        if re.fullmatch(r"[0-9a-f]{7,40}", version):   # pinned to a commit, not a tag
            subprocess.run(["git", "init", "-q", str(ext)], **git)
            subprocess.run(["git", "-C", str(ext), "fetch", "-q", "--depth", "1", url, version], **git)
            subprocess.run(["git", "-C", str(ext), "checkout", "-q", "FETCH_HEAD"], **git)
        else:
            subprocess.run(["git", "clone", "-q", "--depth", "1", "--branch", version, url, str(ext)], **git)
        for patch in patches:
            subprocess.run(["git", "-C", str(ext), "apply", str(patch)], **git)
        add_home_media_to_extractor(ext)
        edit("settings.gradle.kts",
             '//    includeBuild("../NewPipeExtractor") {\n'
             '//        dependencySubstitution {\n'
             '//            substitute(module("com.github.TeamNewPipe:NewPipeExtractor"))\n'
             '//                .using(project(":extractor"))\n'
             '//        }\n'
             '//    }',
             'includeBuild("../NewPipeExtractor") {\n'
             '    dependencySubstitution {\n'
             '        substitute(module("com.github.TeamNewPipe:NewPipeExtractor"))\n'
             '            .using(project(":extractor"))\n'
             '    }\n'
             '}')

    # 10. Home Media: the family's own movies, courses and music (android/app/.../homemedia)
    add_home_media_to_app(np, edit, p)

    # 11. Find torrents: Torrent Finder's search inside the app (android/app/.../torrents)
    add_find_torrents(np, edit)

    # 12. Smart shuffle: a playlist's Smart shuffle buttons, and the player's shuffle button
    #     (android/app/.../shuffle)
    add_smart_shuffle(np, edit)

    # 13. the music player (android/app/.../music), and long-press menus that fit what is held
    #     (android/app/.../menus)
    add_music(np, edit)
    load_queue_ahead(np, edit)
    play_films_in_auto(np, edit)
    keep_films_playing(np, edit)
    start_songs_at_once(np, edit)
    explain_refused_vpn(np, edit)
    fit_menus(np, edit)

    # 14. one file moves a whole phone: Export and Import database also carry NewPipe Sync's own
    #     data, and the settings import keeps decimals (android/app/.../backup)
    add_backup(np, edit)

    # the version to build with: NewPipe's versionCode × 100 + our revision
    config = (np / "buildSrc/src/main/kotlin/ProjectConfig.kt").read_text(encoding="utf-8")
    m = re.search(r"NEWPIPE_VERSION_CODE = (\d+)", config)
    vn = re.search(r'NEWPIPE_VERSION_NAME = "([^"]+)"', config)
    if not m or not vn:
        sys.exit("apply: could not find NewPipe's version in buildSrc/src/main/kotlin/ProjectConfig.kt")
    rev = int(p["sync_revision"])
    if not 1 <= rev <= 99:
        sys.exit("apply: sync_revision must be 1 to 99")
    if "v" + vn.group(1) != p["newpipe_tag"]:
        sys.exit(f"apply: this checkout is NewPipe {vn.group(1)}, upstream.properties says {p['newpipe_tag']}")
    print(f"version_code={int(m.group(1)) * 100 + rev}")
    print(f"version_name={vn.group(1)}-sync.{rev}")
    print(f"version_suffix=-sync.{rev}")
    print(f"update_check={'on' if cert else 'off'}")


def edit_file(path, old, new):
    s = path.read_text(encoding="utf-8")
    n = s.count(old)
    if n != 1:
        sys.exit(f"apply: {path}: expected this exactly once, found it {n} times:\n{old}")
    path.write_text(s.replace(old, new), encoding="utf-8")


def add_home_media_to_extractor(ext):
    """Home Media (id 5) and the Internet Archive (id 6) as NewPipe services in the extractor copy,
    plus two small additions: a Matroska (.mkv) format for original movie files, and categories
    kept in the order given."""
    src = ext / "extractor/src/main/java"
    shutil.copytree(HERE / "extractor/home", src, dirs_exist_ok=True)
    shutil.copytree(HERE / "extractor/archive", src, dirs_exist_ok=True)
    pkg = src / "org/schabi/newpipe/extractor"
    # the list of services is Kotlin since NewPipe Extractor 0.27.2 (the services stay Java)
    services = ext / "extractor/src/main/kotlin/org/schabi/newpipe/extractor/ServiceList.kt"
    edit_file(services,
              "import org.schabi.newpipe.extractor.services.bandcamp.BandcampService\n",
              "import org.schabi.newpipe.extractor.services.bandcamp.BandcampService\n"
              "import org.schabi.newpipe.extractor.services.home.HomeMediaService\n"
              "import org.schabi.newpipe.extractor.services.archive.ArchiveService\n")
    edit_file(services,
              "    @JvmField\n"
              "    public val Bandcamp: BandcampService = BandcampService(4)\n",
              "    @JvmField\n"
              "    public val Bandcamp: BandcampService = BandcampService(4)\n"
              "\n"
              "    @JvmField\n"
              "    public val HomeMedia: HomeMediaService = HomeMediaService(5)\n"
              "\n"
              "    @JvmField\n"
              "    public val InternetArchive: ArchiveService = ArchiveService(6)\n")
    edit_file(services,
              "        PeerTube,\n"
              "        Bandcamp\n"
              "    )",
              "        PeerTube,\n"
              "        Bandcamp,\n"
              "        HomeMedia,\n"
              "        InternetArchive\n"
              "    )")
    edit_file(pkg / "MediaFormat.java",
              '    WEBM      (0x20,  "WebM",      "webm", "video/webm"),\n',
              '    WEBM      (0x20,  "WebM",      "webm", "video/webm"),\n'
              '    MATROSKA  (0x30,  "Matroska",  "mkv",  "video/x-matroska"),\n')
    edit_file(pkg / "kiosk/KioskList.java",
              "private final HashMap<String, KioskEntry> kioskList = new HashMap<>();",
              "private final Map<String, KioskEntry> kioskList = new LinkedHashMap<>();")
    edit_file(pkg / "kiosk/KioskList.java", "import java.util.HashMap;",
              "import java.util.LinkedHashMap;\nimport java.util.Map;")


def add_home_media_to_app(np, edit, p):
    """Settings → Home media, the service's icon and colour, category icons, Smart Play in the
    player, and (for the home Wi-Fi address) plain-http access to that one address."""
    java = "app/src/main/java/org/schabi/newpipe/"
    edit(java + "util/ServiceHelper.kt",
         "            4 -> R.drawable.ic_placeholder_bandcamp\n",
         "            4 -> R.drawable.ic_placeholder_bandcamp\n"
         "            5 -> R.drawable.ic_home\n"
         "            6 -> R.drawable.ic_internet_archive\n")
    edit(java + "util/ServiceHelper.kt",
         "    fun initService(context: Context, serviceId: Int) {\n",
         "    fun initService(context: Context, serviceId: Int) {\n"
         "        if (serviceId == ServiceList.HomeMedia.serviceId) {\n"
         "            // NewPipe Sync: the home media server's addresses and sign-in\n"
         "            org.schabi.newpipe.homemedia.HomeMedia.init(context)\n"
         "            return\n"
         "        }\n")
    edit(java + "util/KioskTranslator.kt",
         '            "trending_podcasts_episodes" -> R.drawable.ic_podcasts\n',
         '            "trending_podcasts_episodes" -> R.drawable.ic_podcasts\n'
         '            "Movies" -> R.drawable.ic_movie\n'
         '            "Continue watching" -> R.drawable.ic_history\n'
         '            "Courses" -> R.drawable.ic_school\n'
         '            "Shows" -> R.drawable.ic_tv\n'
         '            "Music" -> R.drawable.ic_music_note\n'
         '            "Playlists" -> R.drawable.ic_playlist_play\n'
         '            "Feature films", "Silent films" -> R.drawable.ic_movie\n'
         '            "Audiobooks" -> R.drawable.ic_menu_book\n'
         '            "Old-time radio" -> R.drawable.ic_radio\n'
         '            "Classic TV" -> R.drawable.ic_tv\n'
         '            "Cartoons" -> R.drawable.ic_live_tv\n'
         '            "Educational films" -> R.drawable.ic_school\n')
    # Home Media's own colour (res/values/home_media_styles.xml)
    edit(java + "util/ThemeHelper.java",
         "            default -> baseTheme;\n",
         '            case "LightTheme.Home Media" -> R.style.LightTheme_HomeMedia;\n'
         '            case "DarkTheme.Home Media" -> R.style.DarkTheme_HomeMedia;\n'
         '            case "BlackTheme.Home Media" -> R.style.BlackTheme_HomeMedia;\n'
         '            case "LightTheme.Internet Archive" -> R.style.LightTheme_InternetArchive;\n'
         '            case "DarkTheme.Internet Archive" -> R.style.DarkTheme_InternetArchive;\n'
         '            case "BlackTheme.Internet Archive" -> R.style.BlackTheme_InternetArchive;\n'
         "            default -> baseTheme;\n")
    edit(java + "player/resolver/PlaybackResolver.java",
         "            return createYoutubeMediaSource(stream, streamInfo, dataSource, cacheKey, metadata);\n"
         "        }\n",
         "            return createYoutubeMediaSource(stream, streamInfo, dataSource, cacheKey, metadata);\n"
         "        }\n"
         "        if (streamInfo.getServiceId() == ServiceList.HomeMedia.getServiceId()) {\n"
         "            // NewPipe Sync: Home Media plays through Smart Play (downloads ahead, no pauses)\n"
         "            return org.schabi.newpipe.homemedia.SmartPlay.buildMediaSource(\n"
         "                    stream, streamInfo, cacheKey, metadata, null);\n"
         "        }\n")
    # At home the server is reached over the Wi-Fi even when Android has gone over to mobile data
    # because the Wi-Fi has no internet (homemedia/LanRoute): lists, pictures, video, subtitles
    edit(java + "DownloaderImpl.java",
         "                builder != null ? builder : new OkHttpClient.Builder());\n",
         "                (builder != null ? builder : new OkHttpClient.Builder())\n"
         "                        // NewPipe Sync: addresses on the Wi-Fi go over the Wi-Fi, and\n"
         "                        // what the home media server sends says how fast it gets here.\n"
         "                        // Its pictures wait for a film that begins\n"
         "                        .addInterceptor(\n"
         "                                org.schabi.newpipe.homemedia.FilmLoad.pictures())\n"
         "                        .addNetworkInterceptor(\n"
         "                                org.schabi.newpipe.homemedia.FilmLoad.meter())\n"
         "                        .socketFactory(\n"
         "                                org.schabi.newpipe.homemedia.LanRoute.sockets()));\n")
    edit(java + "player/resolver/VideoPlaybackResolver.java",
         "                    final MediaSource textSource = dataSource.getSingleSampleMediaSourceFactory()\n",
         "                    final MediaSource textSource = org.schabi.newpipe.homemedia.SmartPlay\n"
         "                            .subtitles(info, dataSource.getSingleSampleMediaSourceFactory())\n")
    # When the internet goes out at home, go over to Home Media (homemedia/OfflineSwitch)
    edit(java + "App.kt",
         "            org.schabi.newpipe.sync.NpdSync.init(this)\n",
         "            org.schabi.newpipe.sync.NpdSync.init(this)\n"
         "            // when the internet goes out at home, go over to Home Media\n"
         "            org.schabi.newpipe.homemedia.OfflineSwitch.init(this)\n")
    edit(java + "error/ErrorPanelHelper.kt",
         "        errorTextView.setTextWithLinks(errorInfo.getMessage(context))\n",
         "        errorTextView.setTextWithLinks(errorInfo.getMessage(context))\n"
         "        // NewPipe Sync: \"Network error\" may mean the internet is out\n"
         "        org.schabi.newpipe.homemedia.OfflineSwitch.errorShown(\n"
         "            fragment,\n"
         "            errorInfo.serviceId,\n"
         "            errorInfo.getMessage(context).toString() == context.getString(R.string.network_error)\n"
         "        )\n")
    # Home Media's errors say what to do ("Sign in first: Settings → Home media"), not
    # "Content unavailable", and offer no "Report" button
    info = java + "error/ErrorInfo.kt"
    edit(info,
         "                throwable is ContentNotAvailableException ->\n"
         "                    ErrorMessage(R.string.content_not_available)\n",
         "                throwable is org.schabi.newpipe.extractor.services.home.HomeMediaException ->\n"
         "                    ErrorMessage(R.string.home_media_message, throwable.message ?: \"\")\n\n"
         "                throwable is ContentNotAvailableException ->\n"
         "                    ErrorMessage(R.string.content_not_available)\n")
    edit(info,
         "                // restrictions, video deleted, etc.), there is no use in letting users report it\n"
         "                is ContentNotAvailableException -> !isContentSurelyNotAvailable(throwable)\n",
         "                // restrictions, video deleted, etc.), there is no use in letting users report it\n"
         "                is org.schabi.newpipe.extractor.services.home.HomeMediaException -> false\n"
         "                is ContentNotAvailableException -> !isContentSurelyNotAvailable(throwable)\n")
    # no like/dislike row ("Disabled") on the page of your own movie or lesson
    edit(java + "fragments/detail/VideoDetailFragment.java",
         "        if (info.getDislikeCount() == -1 && info.getLikeCount() == -1) {\n",
         "        if (info.getDislikeCount() == -1 && info.getLikeCount() == -1\n"
         "                && info.getServiceId() != org.schabi.newpipe.extractor.ServiceList.HomeMedia\n"
         "                .getServiceId()\n"
         "                && info.getServiceId() != org.schabi.newpipe.extractor.ServiceList\n"
         "                .InternetArchive.getServiceId()) {\n")
    # Save to Home Media: Share → "Save to Home Media" (any app's share, NewPipe's player too) …
    edit("app/src/main/AndroidManifest.xml",
         "    </application>",
         "        <!-- NewPipe Sync: Share a YouTube or Internet Archive video, or a torrent, to\n"
         "             \"Save to Home Media\"; magnet links open it too -->\n"
         "        <activity\n"
         '            android:name=".homemedia.SaveToHomeActivity"\n'
         '            android:excludeFromRecents="true"\n'
         '            android:exported="true"\n'
         '            android:label="@string/save_to_home_media"\n'
         '            android:taskAffinity=""\n'
         '            android:theme="@style/RouterActivityThemeDark">\n'
         "            <intent-filter>\n"
         '                <action android:name="android.intent.action.SEND" />\n'
         '                <category android:name="android.intent.category.DEFAULT" />\n'
         '                <data android:mimeType="text/plain" />\n'
         "            </intent-filter>\n"
         "            <intent-filter>\n"
         '                <action android:name="android.intent.action.VIEW" />\n'
         '                <category android:name="android.intent.category.DEFAULT" />\n'
         '                <category android:name="android.intent.category.BROWSABLE" />\n'
         '                <data android:scheme="magnet" />\n'
         "            </intent-filter>\n"
         "        </activity>\n"
         "        <!-- NewPipe Sync: Saving to Home Media, a bar for each save while the laptop\n"
         "             downloads it -->\n"
         "        <activity\n"
         '            android:name=".homemedia.SavesActivity"\n'
         '            android:configChanges="orientation|screenSize|screenLayout|keyboardHidden|smallestScreenSize"\n'
         '            android:exported="false"\n'
         '            android:label="Saving to Home Media"\n'
         # after a share it opens in a task of its own (SavesActivity.open(…, true))
         '            android:taskAffinity="org.schabi.newpipe.sync.saves" />\n'
         "    </application>")
    # … and in the long-press menu of a YouTube or Internet Archive video
    edit(java + "info_list/dialog/StreamDialogDefaultEntry.java",
         "    DOWNLOAD(R.string.download, (fragment, item) ->\n",
         "    SAVE_TO_HOME_MEDIA(R.string.save_to_home_media, (fragment, item) ->\n"
         "            org.schabi.newpipe.homemedia.SaveToHome.ask(fragment.requireActivity(),\n"
         "                    item.getUrl(), item.getName(), item.getStreamType()\n"
         "                            == org.schabi.newpipe.extractor.stream.StreamType.AUDIO_STREAM,\n"
         "                    null)\n"
         "    ),\n\n"
         "    // NewPipe Sync: a Home Media video, put where it belongs by hand (LibraryMenu)\n"
         "    HOME_MOVE(R.string.home_media_move, (fragment, item) ->\n"
         "            org.schabi.newpipe.homemedia.LibraryMenu.move(fragment.requireActivity(),\n"
         "                    item.getUrl(), item.getName())\n"
         "    ),\n\n"
         "    HOME_ADD_TO(R.string.home_media_add_to, (fragment, item) ->\n"
         "            org.schabi.newpipe.homemedia.LibraryMenu.addTo(fragment.requireActivity(),\n"
         "                    item.getUrl(), item.getName())\n"
         "    ),\n\n"
         "    HOME_TAKE_OUT(R.string.home_media_take_out, (fragment, item) -> {\n"
         "        throw new UnsupportedOperationException(\"This needs to be implemented manually \"\n"
         "                + \"by using InfoItemDialog.Builder.setAction()\");\n"
         "    }),\n\n"
         "    DOWNLOAD(R.string.download, (fragment, item) ->\n")
    edit(java + "info_list/dialog/InfoItemDialog.java",
         "            addPlayWithKodiEntryIfNeeded();\n            addMarkAsWatchedEntryIfNeeded();\n",
         "            if (org.schabi.newpipe.homemedia.SaveToHome.offered(infoItem.getServiceId())) {\n"
         "                addEntry(StreamDialogDefaultEntry.SAVE_TO_HOME_MEDIA);   // NewPipe Sync\n"
         "            }\n"
         "            // NewPipe Sync: a Home Media video: move it (songs stay in Music), add it\n"
         "            if (org.schabi.newpipe.homemedia.LibraryMenu.offered(infoItem.getServiceId())) {\n"
         "                if (!StreamTypeUtil.isAudio(infoItem.getStreamType())) {\n"
         "                    addEntry(StreamDialogDefaultEntry.HOME_MOVE);\n"
         "                }\n"
         "                addEntry(StreamDialogDefaultEntry.HOME_ADD_TO);\n"
         "            }\n"
         "            addPlayWithKodiEntryIfNeeded();\n            addMarkAsWatchedEntryIfNeeded();\n")
    # … and a "Save to Home" button on a YouTube or Internet Archive video's page, beside Share
    # (tap the title)
    for layout in ("layout", "layout-large-land"):
        rel = f"app/src/main/res/{layout}/fragment_video_detail.xml"
        f = np / rel
        s = f.read_text(encoding="utf-8")
        found = list(re.finditer(r' *<org\.schabi\.newpipe\.views\.NewPipeTextView\n'
                                 r'\s*android:id="@\+id/detail_controls_open_in_browser".*?/>\n',
                                 s, re.S))
        if len(found) != 1:
            sys.exit(f"apply: {rel}: expected the Open in browser button once, found {len(found)}")
        block = found[0].group(0)
        attr = re.search(r'\n( *)android:id=', block).group(1)
        button = block
        for old, new in (("detail_controls_open_in_browser", "detail_controls_save_to_home"),
                         ('"@string/open_in_browser"', '"@string/save_to_home_media"'),
                         ('"@drawable/ic_language"', '"@drawable/ic_home"'),
                         ('android:text="@string/save_to_home_media"',
                          'android:text="@string/save_to_home_short"'),
                         (" />\n", f"\n{attr}android:visibility=\"gone\" />\n")):
            if old not in button:
                sys.exit(f"apply: {rel}: the Open in browser button changed ({old} is gone)")
            button = button.replace(old, new)
        f.write_text(s.replace(block, block + button), encoding="utf-8")
    detail = java + "fragments/detail/VideoDetailFragment.java"
    edit(detail,
         "                ShareUtils.openUrlInBrowser(requireContext(), info.getUrl())));\n",
         "                ShareUtils.openUrlInBrowser(requireContext(), info.getUrl())));\n"
         "        // NewPipe Sync: Save to Home (YouTube, archive.org), or for a Home Media video\n"
         "        // Move or add (to Movies, Shows or Saved videos; to a playlist or series)\n"
         "        binding.detailControlsSaveToHome.setOnClickListener(makeOnClickListener(info -> {\n"
         "            if (org.schabi.newpipe.homemedia.LibraryMenu.offered(info.getServiceId())) {\n"
         "                org.schabi.newpipe.homemedia.LibraryMenu.menu(requireActivity(),\n"
         "                        info.getUrl(), info.getName(), info.getStreamType()\n"
         "                                == StreamType.AUDIO_STREAM);\n"
         "                return;\n"
         "            }\n"
         "            org.schabi.newpipe.homemedia.SaveToHome.ask(requireActivity(),\n"
         "                    info.getUrl(), info.getName(), info.getStreamType()\n"
         "                            == StreamType.AUDIO_STREAM, null);\n"
         "        }));\n")
    edit(detail,
         "        updateTabs(info);\n",
         "        updateTabs(info);\n"
         "        final boolean ownVideo =                                    // NewPipe Sync\n"
         "                org.schabi.newpipe.homemedia.LibraryMenu.offered(info.getServiceId());\n"
         "        binding.detailControlsSaveToHome.setVisibility(ownVideo\n"
         "                || org.schabi.newpipe.homemedia.SaveToHome.offered(info.getServiceId())\n"
         "                        ? View.VISIBLE : View.GONE);\n"
         "        binding.detailControlsSaveToHome.setText(ownVideo\n"
         "                ? R.string.home_media_move_short : R.string.save_to_home_short);\n"
         "        binding.detailControlsSaveToHome.setContentDescription(getString(ownVideo\n"
         "                ? R.string.home_media_move_short : R.string.save_to_home_media));\n")
    edit(detail,
         "            binding.detailControlsPlayWithKodi.setBackgroundColor(transparent);\n",
         "            binding.detailControlsPlayWithKodi.setBackgroundColor(transparent);\n"
         "            binding.detailControlsSaveToHome.setBackgroundColor(transparent);\n")
    # … and a whole YouTube playlist: "Save to Home Media" on its page, under Play all …
    edit("app/src/main/res/layout/playlist_header.xml",
         '    <LinearLayout\n'
         '        android:layout_width="match_parent"\n'
         '        android:layout_height="wrap_content"\n'
         '        android:layout_below="@id/playlist_description_read_more">\n'
         '\n'
         '        <include\n'
         '            android:id="@+id/playlist_control"\n'
         '            layout="@layout/playlist_control" />\n'
         '    </LinearLayout>\n',
         '    <LinearLayout\n'
         '        android:layout_width="match_parent"\n'
         '        android:layout_height="wrap_content"\n'
         '        android:layout_below="@id/playlist_description_read_more"\n'
         '        android:orientation="vertical">\n'
         '\n'
         '        <include\n'
         '            android:id="@+id/playlist_control"\n'
         '            layout="@layout/playlist_control" />\n'
         '\n'
         '        <!-- NewPipe Sync: save the whole playlist to Home Media (YouTube, signed in) -->\n'
         '        <LinearLayout\n'
         '            android:id="@+id/playlist_save_to_home"\n'
         '            android:layout_width="match_parent"\n'
         '            android:layout_height="@dimen/playlist_ctrl_height"\n'
         '            android:background="?attr/selectableItemBackground"\n'
         '            android:clickable="true"\n'
         '            android:focusable="true"\n'
         '            android:gravity="center"\n'
         '            android:visibility="gone">\n'
         '\n'
         '            <org.schabi.newpipe.views.NewPipeTextView\n'
         '                android:layout_width="wrap_content"\n'
         '                android:layout_height="wrap_content"\n'
         '                android:drawableStart="@drawable/ic_home"\n'
         '                android:drawablePadding="4dp"\n'
         '                android:gravity="center_vertical"\n'
         '                android:text="@string/save_to_home_media"\n'
         '                android:textColor="?attr/colorAccent"\n'
         '                android:textSize="@dimen/channel_rss_title_size" />\n'
         '        </LinearLayout>\n'
         '    </LinearLayout>\n')
    edit(java + "fragments/list/playlist/PlaylistFragment.java",
         "        PlayButtonHelper.initPlaylistControlClickListener(activity, playlistControlBinding, this);\n",
         "        PlayButtonHelper.initPlaylistControlClickListener(activity, playlistControlBinding, this);\n"
         "        // NewPipe Sync: save the whole playlist to Home Media (a YouTube one, signed in)\n"
         "        headerBinding.playlistSaveToHome.setVisibility(org.schabi.newpipe.homemedia.SaveToHome\n"
         "                .playlistOffered(result.getServiceId(), result.getUrl()) ? View.VISIBLE : View.GONE);\n"
         "        headerBinding.playlistSaveToHome.setOnClickListener(v ->\n"
         "                org.schabi.newpipe.homemedia.SaveToHome.askPlaylist(requireActivity(),\n"
         "                        result.getUrl(), result.getName(), null));\n")
    # … in the long-press menu of a playlist in a list (search results, a channel's playlists),
    # which NewPipe doesn't have for playlists (a long-press did nothing) …
    edit(java + "fragments/list/BaseListFragment.java",
         "        infoListAdapter.setOnPlaylistSelectedListener(selectedItem -> {\n"
         "            try {\n"
         "                onItemSelected(selectedItem);\n"
         "                NavigationHelper.openPlaylistFragment(getFM(), selectedItem.getServiceId(),\n"
         "                        selectedItem.getUrl(), selectedItem.getName());\n"
         "            } catch (final Exception e) {\n"
         "                ErrorUtil.showUiErrorSnackbar(this, \"Opening playlist fragment\", e);\n"
         "            }\n"
         "        });\n",
         "        infoListAdapter.setOnPlaylistSelectedListener(new OnClickGesture<>() {\n"
         "            @Override\n"
         "            public void selected(\n"
         "                    final org.schabi.newpipe.extractor.playlist.PlaylistInfoItem selectedItem) {\n"
         "                try {\n"
         "                    onItemSelected(selectedItem);\n"
         "                    NavigationHelper.openPlaylistFragment(getFM(), selectedItem.getServiceId(),\n"
         "                            selectedItem.getUrl(), selectedItem.getName());\n"
         "                } catch (final Exception e) {\n"
         "                    ErrorUtil.showUiErrorSnackbar(BaseListFragment.this,\n"
         "                            \"Opening playlist fragment\", e);\n"
         "                }\n"
         "            }\n"
         "\n"
         "            @Override\n"
         "            public void held(\n"
         "                    final org.schabi.newpipe.extractor.playlist.PlaylistInfoItem selectedItem) {\n"
         "                // NewPipe Sync: Save to Home Media (a YouTube playlist, signed in)\n"
         "                org.schabi.newpipe.homemedia.SaveToHome.playlistMenu(requireActivity(),\n"
         "                        selectedItem.getServiceId(), selectedItem.getUrl(),\n"
         "                        selectedItem.getName(), null, null);\n"
         "            }\n"
         "        });\n")
    # … and in that of a bookmarked YouTube playlist (Library), beside Delete
    edit(java + "local/bookmark/BookmarkFragment.java",
         "    private void showRemoteDeleteDialog(final PlaylistRemoteEntity item) {\n"
         "        showDeleteDialog(item.getOrderingName(), item);\n",
         "    private void showRemoteDeleteDialog(final PlaylistRemoteEntity item) {\n"
         "        // NewPipe Sync: Save to Home Media or Delete (a YouTube playlist, signed in)\n"
         "        if (org.schabi.newpipe.homemedia.SaveToHome.playlistMenu(activity,\n"
         "                item.getServiceId(), item.getUrl(), item.getOrderingName(),\n"
         "                getString(R.string.delete),\n"
         "                () -> showDeleteDialog(item.getOrderingName(), item))) {\n"
         "            return;\n"
         "        }\n"
         "        showDeleteDialog(item.getOrderingName(), item);\n")
    # … and inside one of the server's playlists or movie series, a video's long-press menu has
    # "Remove from this playlist or series" (homemedia/LibraryMenu)
    edit(java + "fragments/list/playlist/PlaylistFragment.java",
         "            final InfoItemDialog.Builder dialogBuilder =\n"
         "                    new InfoItemDialog.Builder(getActivity(), context, this, item);\n",
         "            final InfoItemDialog.Builder dialogBuilder =\n"
         "                    new InfoItemDialog.Builder(getActivity(), context, this, item);\n"
         "            if (org.schabi.newpipe.homemedia.LibraryMenu.takeOutOffered(serviceId, url)) {\n"
         "                dialogBuilder.addEntry(StreamDialogDefaultEntry.HOME_TAKE_OUT);\n"
         "                dialogBuilder.setAction(StreamDialogDefaultEntry.HOME_TAKE_OUT,\n"
         "                        (f, infoItem) -> org.schabi.newpipe.homemedia.LibraryMenu.takeOut(\n"
         "                                requireActivity(), url, infoItem.getUrl(),\n"
         "                                infoItem.getName(), this::reloadContent));\n"
         "            }\n")
    # NewPipe bug (also in TeamNewPipe's dev branch on 2026-12-19): the player keeps calling a
    # video page whose views are gone (left with Back while it played, then background play from
    # a playlist) and the app crashes (NullPointerException, overlayPlayPauseButton). Skip those
    # calls, as NewPipe already does in onPlayerError and onServiceStopped.
    gone = ("        if (binding == null) {      // NewPipe Sync: the page's views are gone\n"
            "            return;\n"
            "        }\n")
    edit(detail,
         "        setOverlayPlayPauseImage(player != null && player.isPlaying());\n",
         gone + "        setOverlayPlayPauseImage(player != null && player.isPlaying());\n")
    edit(detail,
         "        if (!player.isPlaying() || playQueue == null) {\n",
         "        if (binding == null || !player.isPlaying() || playQueue == null) { // NewPipe Sync\n")
    edit(detail,
         "    public void onMetadataUpdate(final StreamInfo info, final PlayQueue queue) {\n",
         "    public void onMetadataUpdate(final StreamInfo info, final PlayQueue queue) {\n" + gone)
    edit(detail,
         "    public void onFullscreenStateChanged(final boolean fullscreen) {\n",
         "    public void onFullscreenStateChanged(final boolean fullscreen) {\n" + gone)
    load = java + "player/helper/LoadController.java"
    # Smart Play pauses the player while the download gets far enough ahead
    edit(java + "player/Player.java",
         "        simpleExoPlayer.addListener(this);\n",
         "        simpleExoPlayer.addListener(this);\n"
         "        // NewPipe Sync: Smart Play for Home Media, and its films in Auto. They may ask for\n"
         "        // the video to be looked up anew, to go on from where it is.\n"
         "        org.schabi.newpipe.homemedia.SmartPlay.attach(simpleExoPlayer, () -> {\n"
         "            if (playQueue != null && !exoPlayerIsNull()) {\n"
         "                setRecovery(playQueue.getIndex(),\n"
         "                        Math.max(0, simpleExoPlayer.getCurrentPosition()));\n"
         "                reloadPlayQueueManager();\n"
         "            }\n"
         "        });\n")
    edit(load,
         "    public void onStopped() {\n        preloadingEnabled = true;\n",
         "    public void onStopped() {\n        preloadingEnabled = true;\n"
         "        org.schabi.newpipe.homemedia.SmartPlay.stop();\n")
    edit(load,
         "    public void onReleased() {\n        preloadingEnabled = true;\n",
         "    public void onReleased() {\n        preloadingEnabled = true;\n"
         "        org.schabi.newpipe.homemedia.SmartPlay.released();\n")

    # the default addresses (upstream.properties), so signing in is one step
    values = np / "app/src/main/res/values/home_media_defaults.xml"
    values.write_text('<?xml version="1.0" encoding="utf-8"?>\n<resources>\n' + "".join(
        f'    <string name="home_media_default_{name}" translatable="false">'
        f'{xml(p.get("home_media_" + name, ""))}</string>\n'
        for name in ("server", "lan", "server_id")) + '</resources>\n', encoding="utf-8")
    # At home without Tailscale the server is reached over the Wi-Fi by plain http, at whatever
    # address the router gave it (found at run time), so Android must allow plain http
    (np / "app/src/main/res/xml/home_media_network.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n<network-security-config>\n'
        '    <base-config cleartextTrafficPermitted="true" />\n'
        '</network-security-config>\n', encoding="utf-8")
    edit("app/src/main/AndroidManifest.xml",
         '        android:name=".App"\n',
         '        android:name=".App"\n'
         '        android:networkSecurityConfig="@xml/home_media_network"\n')

    # Movies: a Category button (All, Kids & family, Action…) and a Sort button (A–Z with each
    # series together, Recently added, Year, Rating) in its toolbar (homemedia/MoviesMenu);
    # the title says the category ("Movies · Action")
    kiosk = java + "fragments/list/kiosk/KioskFragment.java"
    edit(kiosk,
         "        super.onCreateOptionsMenu(menu, inflater);\n",
         "        super.onCreateOptionsMenu(menu, inflater);\n"
         "        if (org.schabi.newpipe.homemedia.MoviesMenu.applies(serviceId, kioskId)) {\n"
         "            org.schabi.newpipe.homemedia.MoviesMenu.addTo(menu);\n"
         "        }\n")
    edit(kiosk,
         "    /*//////////////////////////////////////////////////////////////////////////\n"
         "    // Load and handle\n",
         "    @Override\n"
         "    public boolean onOptionsItemSelected(@NonNull final android.view.MenuItem item) {\n"
         "        if (org.schabi.newpipe.homemedia.MoviesMenu.applies(serviceId, kioskId)\n"
         "                && org.schabi.newpipe.homemedia.MoviesMenu.onSelected(requireContext(),\n"
         "                item, () -> {\n"
         "                    requireActivity().invalidateOptionsMenu();   // says what's chosen\n"
         "                    // the title says the category (on the main page too, where\n"
         "                    // setTitle() leaves the title to the tab's name)\n"
         "                    final androidx.appcompat.app.ActionBar bar =\n"
         "                            activity.getSupportActionBar();\n"
         "                    if (bar != null) {\n"
         "                        bar.setTitle(org.schabi.newpipe.homemedia.MoviesMenu.title(\n"
         "                                serviceId, kioskId, kioskTranslatedName));\n"
         "                    }\n"
         "                    reloadContent();\n"
         "                })) {\n"
         "            return true;\n"
         "        }\n"
         "        return super.onOptionsItemSelected(item);\n"
         "    }\n"
         "\n"
         "    /*//////////////////////////////////////////////////////////////////////////\n"
         "    // Load and handle\n")
    edit(kiosk,
         "        name = kioskTranslatedName;\n"
         "        setTitle(kioskTranslatedName);\n",
         "        name = kioskTranslatedName;\n"
         "        setTitle(org.schabi.newpipe.homemedia.MoviesMenu.title(serviceId, kioskId,\n"
         "                kioskTranslatedName));\n")
    # … and so does the main page's tab ("Movies · Kids & family"), its own or the default one
    tabs = java + "settings/tabs/Tab.java"
    edit(tabs,
         "            return KioskTranslator.getTranslatedKioskName(kioskId, context);\n",
         "            return org.schabi.newpipe.homemedia.MoviesMenu.title(kioskServiceId, kioskId,\n"
         "                    KioskTranslator.getTranslatedKioskName(kioskId, context));\n")
    edit(tabs,
         "            return KioskTranslator.getTranslatedKioskName(getDefaultKioskId(context), context);\n",
         "            return org.schabi.newpipe.homemedia.MoviesMenu.title(\n"
         "                    ServiceHelper.getSelectedServiceId(context), getDefaultKioskId(context),\n"
         "                    KioskTranslator.getTranslatedKioskName(getDefaultKioskId(context),\n"
         "                            context));\n")


def add_find_torrents(np, edit):
    """Find torrents (Torrent Finder's search: your sites, Jackett/Prowlarr/Torznab feeds and
    the Internet Archive; what it finds is saved to Home Media) in the menu, after History, and
    under it Saving to Home Media (each save's bar, stop and delete: homemedia/SavesActivity)."""
    main = "app/src/main/java/org/schabi/newpipe/MainActivity.java"
    edit(main,
         "    private static final int ITEM_ID_HISTORY = -5;\n",
         "    private static final int ITEM_ID_HISTORY = -5;\n"
         "    private static final int ITEM_ID_TORRENTS = -6;  // NewPipe Sync: Find torrents\n"
         "    private static final int ITEM_ID_HOME_SAVES = -7;  // NewPipe Sync: Saving to Home…\n")
    edit(main,
         "                .add(R.id.menu_tabs_group, ITEM_ID_HISTORY, ORDER, R.string.action_history)\n"
         "                .setIcon(R.drawable.ic_history);\n",
         "                .add(R.id.menu_tabs_group, ITEM_ID_HISTORY, ORDER, R.string.action_history)\n"
         "                .setIcon(R.drawable.ic_history);\n"
         "        drawerLayoutBinding.navigation.getMenu()\n"
         "                .add(R.id.menu_tabs_group, ITEM_ID_TORRENTS, ORDER, \"Find torrents\")\n"
         "                .setIcon(R.drawable.ic_search);\n"
         "        drawerLayoutBinding.navigation.getMenu()\n"
         "                .add(R.id.menu_tabs_group, ITEM_ID_HOME_SAVES, ORDER,\n"
         "                        \"Saving to Home Media\")\n"
         "                .setIcon(R.drawable.ic_cloud_download);\n")
    edit(main,
         "            case ITEM_ID_HISTORY:\n"
         "                NavigationHelper.openStatisticFragment(getSupportFragmentManager());\n"
         "                break;\n",
         "            case ITEM_ID_HISTORY:\n"
         "                NavigationHelper.openStatisticFragment(getSupportFragmentManager());\n"
         "                break;\n"
         "            case ITEM_ID_TORRENTS:\n"
         "                startActivity(new android.content.Intent(this,\n"
         "                        org.schabi.newpipe.torrents.TorrentsActivity.class));\n"
         "                break;\n"
         "            case ITEM_ID_HOME_SAVES:\n"
         "                org.schabi.newpipe.homemedia.SavesActivity.open(this, 0);\n"
         "                break;\n")
    activities = "".join(
        "        <activity\n"
        f'            android:name=".torrents.{name}"\n'
        '            android:configChanges="orientation|screenSize|screenLayout|keyboardHidden|smallestScreenSize"\n'
        '            android:exported="false"\n'
        f'            android:label="{label}"' + (
            '\n            android:windowSoftInputMode="adjustResize"' if name == "TorrentsActivity" else "")
        + " />\n"
        for name, label in (("TorrentsActivity", "Find torrents"),
                            ("TorrentSourcesActivity", "Torrent sources"),
                            ("TorrentRulesActivity", "Picking the best match"),
                            ("TorrentHistoryActivity", "Saved torrents")))
    edit("app/src/main/AndroidManifest.xml",
         "    </application>",
         "        <!-- NewPipe Sync: Find torrents (org.schabi.newpipe.torrents) -->\n"
         + activities + "    </application>")
    with open(np / "app/proguard-rules.pro", "a", encoding="utf-8") as f:
        f.write("-keep class org.schabi.newpipe.torrents.** { *; }\n")


def add_smart_shuffle(np, edit):
    """Smart shuffle (android/app/.../shuffle): every song once, not played lately first and just
    played last (NewPipe's history), no artist twice in a row. Two buttons under every playlist's
    Play all, and the player's own shuffle button (Settings → Video and audio: off = random)."""
    java = "app/src/main/java/org/schabi/newpipe/"
    queue = java + "player/playqueue/PlayQueue.java"
    # the player's shuffle button: Smart shuffle, the item playing first …
    edit(queue,
         "        Collections.shuffle(streams);\n\n"
         "        // Move currentItem to the head of the queue\n"
         "        streams.remove(currentItem);\n"
         "        streams.add(0, currentItem);\n"
         "        queueIndex.set(0);\n",
         "        // NewPipe Sync: Smart shuffle (org.schabi.newpipe.shuffle), or plain random when\n"
         "        // switched off in Settings; the item playing first either way\n"
         "        streams = new ArrayList<>(\n"
         "                org.schabi.newpipe.shuffle.SmartShuffle.order(streams, currentItem));\n"
         "        queueIndex.set(0);\n")
    # … and what is added to a shuffled queue (a playlist's next page) after the last item
    edit(queue,
         "        final List<PlayQueueItem> itemList = new ArrayList<>(items);\n\n"
         "        if (isShuffled()) {\n"
         "            backup.addAll(itemList);\n"
         "            Collections.shuffle(itemList);\n"
         "        }\n",
         "        List<PlayQueueItem> itemList = new ArrayList<>(items);\n\n"
         "        if (isShuffled()) {\n"
         "            backup.addAll(itemList);\n"
         "            // NewPipe Sync: Smart shuffle (or plain random), after the queue's last item\n"
         "            itemList = new ArrayList<>(org.schabi.newpipe.shuffle.SmartShuffle\n"
         "                    .orderAppended(itemList,\n"
         "                            streams.isEmpty() ? null : streams.get(streams.size() - 1)));\n"
         "        }\n")
    # a playlist's Smart shuffle buttons hand the player a queue that is shuffled already
    edit(queue,
         "    /**\n     * Unshuffles the current play queue if a backup play queue exists.\n",
         "    /**\n"
         "     * NewPipe Sync: plays the queue in this order (a playlist's Smart shuffle), as a\n"
         "     * shuffled queue: the player's shuffle button is on, and pressing it puts the queue back\n"
         "     * in its own order. For a queue that hasn't started playing.\n"
         "     *\n"
         "     * @param order the queue's items, all of them, in the order to play them\n"
         "     */\n"
         "    public synchronized void startShuffled(@NonNull final List<PlayQueueItem> order) {\n"
         "        if (!identical(order, streams)) {\n"
         "            return;   // not this queue's items: plays in its own order\n"
         "        }\n"
         "        if (backup == null) {\n"
         "            backup = new ArrayList<>(streams);\n"
         "        }\n"
         "        streams = new ArrayList<>(order);\n"
         "        queueIndex.set(0);\n"
         "        history.clear();\n"
         "        if (!streams.isEmpty()) {\n"
         "            history.add(streams.get(0));\n"
         "        }\n"
         "    }\n\n"
         "    /** NewPipe Sync: the same items (the same objects), in any order. */\n"
         "    private static boolean identical(final List<PlayQueueItem> a,\n"
         "                                     final List<PlayQueueItem> b) {\n"
         "        if (a.size() != b.size()) {\n"
         "            return false;\n"
         "        }\n"
         "        final java.util.Map<PlayQueueItem, Integer> left = new java.util.IdentityHashMap<>();\n"
         "        for (final PlayQueueItem item : a) {\n"
         "            final Integer n = left.get(item);\n"
         "            left.put(item, n == null ? 1 : n + 1);\n"
         "        }\n"
         "        for (final PlayQueueItem item : b) {\n"
         "            final Integer n = left.get(item);\n"
         "            if (n == null || n == 0) {\n"
         "                return false;\n"
         "            }\n"
         "            left.put(item, n - 1);\n"
         "        }\n"
         "        return true;\n"
         "    }\n\n"
         "    /**\n     * Unshuffles the current play queue if a backup play queue exists.\n")

    player = java + "player/Player.java"
    edit(player,
         "        UIs.call(PlayerUi::initPlayback);\n\n"
         "        simpleExoPlayer.setVolume(isMuted() ? 0 : 1);\n",
         "        UIs.call(PlayerUi::initPlayback);\n\n"
         "        // NewPipe Sync: a queue that comes shuffled (a playlist's Smart shuffle) shows as\n"
         "        // shuffled: the shuffle button is on, and pressing it puts the queue back in order\n"
         "        if (playQueue.isShuffled()) {\n"
         "            simpleExoPlayer.setShuffleModeEnabled(true);\n"
         "        }\n\n"
         "        simpleExoPlayer.setVolume(isMuted() ? 0 : 1);\n")
    edit(player,
         "            if (shuffleModeEnabled) {\n"
         "                playQueue.shuffle();\n"
         "            } else {\n",
         "            if (shuffleModeEnabled) {\n"
         "                // NewPipe Sync: not again when the queue came shuffled (a playlist's Smart\n"
         "                // shuffle); shuffle() itself is Smart shuffle (PlayQueue.java)\n"
         "                if (!playQueue.isShuffled()) {\n"
         "                    playQueue.shuffle();\n"
         "                }\n"
         "            } else {\n")

    # the two buttons, under Play all (every screen with playlist_control: local and remote
    # playlists, Home Media's, a channel's videos, History)
    rel = "app/src/main/res/layout/playlist_control.xml"
    f = np / rel
    s = f.read_text(encoding="utf-8")
    head = ('<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    xmlns:tools="http://schemas.android.com/tools"\n'
            '    android:layout_width="match_parent"\n'
            '    android:layout_height="wrap_content"\n'
            '    android:visibility="invisible"\n'
            '    tools:visibility="visible">\n')
    end = "</LinearLayout>"
    if s.count(head) != 1 or not s.rstrip().endswith(end) \
            or s.count('android:id="@+id/playlist_ctrl_play_popup_button"') != 1:
        sys.exit(f"apply: {rel}: the Play all / Background / Popup row changed; adjust add_smart_shuffle")
    start = s.index(head) + len(head)
    row = s[start:s.rstrip().rindex(end)]

    def button(name, text):
        return (
            "        <LinearLayout\n"
            f'            android:id="@+id/{name}"\n'
            '            android:layout_width="match_parent"\n'
            '            android:layout_height="@dimen/playlist_ctrl_height"\n'
            '            android:layout_weight="1"\n'
            '            android:background="?attr/selectableItemBackground"\n'
            '            android:clickable="true"\n'
            '            android:focusable="true"\n'
            '            android:gravity="center">\n\n'
            "            <org.schabi.newpipe.views.NewPipeTextView\n"
            '                android:layout_width="wrap_content"\n'
            '                android:layout_height="wrap_content"\n'
            '                android:drawableStart="@drawable/ic_shuffle"\n'
            '                android:drawablePadding="4dp"\n'
            '                android:gravity="center_vertical"\n'
            f'                android:text="@string/{text}"\n'
            '                android:textColor="?attr/colorAccent"\n'
            '                android:textSize="@dimen/channel_rss_title_size" />\n'
            "        </LinearLayout>\n")

    f.write_text(
        s[:s.index(head)]
        + head.replace('    android:visibility="invisible"\n',
                       '    android:orientation="vertical"\n    android:visibility="invisible"\n')
        + '\n    <LinearLayout\n        android:layout_width="match_parent"\n'
        '        android:layout_height="wrap_content">\n'
        + "".join("    " + line if line.strip() else line for line in row.splitlines(True))
        + "    </LinearLayout>\n\n"
        "    <!-- NewPipe Sync: Smart shuffle in the background (sound only), and with video -->\n"
        '    <LinearLayout\n        android:layout_width="match_parent"\n'
        '        android:layout_height="wrap_content">\n\n'
        + button("playlist_ctrl_smart_shuffle_button", "smart_shuffle")
        + "\n        <View\n"
        '            android:layout_width="1dp"\n'
        '            android:layout_height="match_parent"\n'
        '            android:layout_marginTop="@dimen/playlist_ctrl_separator_margin"\n'
        '            android:layout_marginBottom="@dimen/playlist_ctrl_separator_margin"\n'
        '            android:background="?attr/colorAccent"\n'
        '            android:clickable="false" />\n\n'
        + button("playlist_ctrl_smart_shuffle_video_button", "smart_shuffle_video")
        + "    </LinearLayout>\n" + end + "\n", encoding="utf-8")
    edit(java + "util/PlayButtonHelper.kt",
         "        // long click listener\n",
         "        // NewPipe Sync: the two Smart shuffle buttons (org.schabi.newpipe.shuffle)\n"
         "        org.schabi.newpipe.shuffle.SmartShuffle.initButtons(\n"
         "            activity,\n"
         "            playlistControlBinding,\n"
         "            fragment\n"
         "        )\n\n"
         "        // long click listener\n")
    # Smart shuffle reads a playlist (or channel) on from where the screen stopped loading:
    # NewPipe hands the player the first page's "next page" even after more pages are on the
    # screen, so Play all after scrolling also played those pages twice
    edit(java + "fragments/list/playlist/PlaylistFragment.java",
         "                currentInfo.getUrl(),\n"
         "                currentInfo.getNextPage(),\n"
         "                infoItems,\n",
         "                currentInfo.getUrl(),\n"
         "                currentNextPage,    // NewPipe Sync: after the pages on the screen\n"
         "                infoItems,\n")
    edit(java + "fragments/list/channel/ChannelTabFragment.java",
         "                currentInfo.getNextPage(), streamItems, 0);\n",
         "                currentNextPage, streamItems, 0);  // NewPipe Sync: after those on screen\n")

    # Settings → Video and audio → Player behavior → Smart shuffle (after Auto-enqueue)
    edit("app/src/main/res/xml/video_audio_settings.xml",
         '            android:key="@string/auto_queue_key"\n'
         '            android:summary="@string/auto_queue_summary"\n'
         '            android:title="@string/auto_queue_title"\n'
         '            app:singleLineTitle="false"\n'
         '            app:iconSpaceReserved="false" />\n',
         '            android:key="@string/auto_queue_key"\n'
         '            android:summary="@string/auto_queue_summary"\n'
         '            android:title="@string/auto_queue_title"\n'
         '            app:singleLineTitle="false"\n'
         '            app:iconSpaceReserved="false" />\n\n'
         "        <!-- NewPipe Sync: the player's shuffle button is Smart shuffle (SmartShuffle.SETTING) -->\n"
         "        <SwitchPreferenceCompat\n"
         '            android:defaultValue="true"\n'
         '            android:key="npsync_smart_shuffle"\n'
         '            android:summary="@string/smart_shuffle_setting_summary"\n'
         '            android:title="@string/smart_shuffle"\n'
         '            app:singleLineTitle="false"\n'
         '            app:iconSpaceReserved="false" />\n')


def add_music(np, edit):
    """The music player (android/app/.../music): ☰ → Music (mixes for now and the season,
    genres, playlists, artists), its lists and Now Playing; the player tells it what played
    (PlayLog), which its mixes learn from."""
    java = "app/src/main/java/org/schabi/newpipe/"
    main = java + "MainActivity.java"
    edit(main,
         "    private static final int ITEM_ID_HOME_SAVES = -7;  // NewPipe Sync: Saving to Home…\n",
         "    private static final int ITEM_ID_HOME_SAVES = -7;  // NewPipe Sync: Saving to Home…\n"
         "    private static final int ITEM_ID_MUSIC = -8;  // NewPipe Sync: the music player\n")
    edit(main,
         "        drawerLayoutBinding.navigation.getMenu()\n"
         "                .add(R.id.menu_tabs_group, ITEM_ID_TORRENTS, ORDER, \"Find torrents\")\n",
         "        drawerLayoutBinding.navigation.getMenu()\n"
         "                .add(R.id.menu_tabs_group, ITEM_ID_MUSIC, ORDER, R.string.npsync_music)\n"
         "                .setIcon(R.drawable.ic_music_note);\n"
         "        drawerLayoutBinding.navigation.getMenu()\n"
         "                .add(R.id.menu_tabs_group, ITEM_ID_TORRENTS, ORDER, \"Find torrents\")\n")
    edit(main,
         "            case ITEM_ID_TORRENTS:\n",
         "            case ITEM_ID_MUSIC:\n"
         "                startActivity(new android.content.Intent(this,\n"
         "                        org.schabi.newpipe.music.MusicActivity.class));\n"
         "                break;\n"
         "            case ITEM_ID_TORRENTS:\n")
    activities = "".join(
        "        <activity\n"
        f'            android:name=".music.{name}"\n'
        '            android:configChanges="orientation|screenSize|screenLayout|keyboardHidden|smallestScreenSize"\n'
        '            android:exported="false"\n'
        + ('            android:launchMode="singleTop"\n' if name == "NowPlayingActivity" else "")
        + f'            android:label="{label}" />\n'
        for name, label in (("MusicActivity", "Music"), ("MusicListActivity", "Music"),
                            ("NowPlayingActivity", "Now playing")))
    edit("app/src/main/AndroidManifest.xml",
         "    </application>",
         "        <!-- NewPipe Sync: the music player (org.schabi.newpipe.music) -->\n"
         + activities + "    </application>")
    # Settings → Video and audio → Player behavior → New songs on the radio (after Smart shuffle)
    edit("app/src/main/res/xml/video_audio_settings.xml",
         '            android:title="@string/smart_shuffle"\n'
         '            app:singleLineTitle="false"\n'
         '            app:iconSpaceReserved="false" />\n',
         '            android:title="@string/smart_shuffle"\n'
         '            app:singleLineTitle="false"\n'
         '            app:iconSpaceReserved="false" />\n\n'
         "        <!-- NewPipe Sync: songs you don't have on the radio (music/RadioQueue.SETTING) -->\n"
         "        <SwitchPreferenceCompat\n"
         '            android:defaultValue="true"\n'
         '            android:key="npsync_music_new_songs"\n'
         '            android:summary="@string/npsync_new_songs_summary"\n'
         '            android:title="@string/npsync_new_songs"\n'
         '            app:singleLineTitle="false"\n'
         '            app:iconSpaceReserved="false" />\n')
    # what played, and when (the mixes follow your listening; skips count against a genre)
    edit(java + "player/Player.java",
         "        loadCurrentThumbnail(info.getThumbnails());\n"
         "        registerStreamViewed();\n",
         "        loadCurrentThumbnail(info.getThumbnails());\n"
         "        registerStreamViewed();\n"
         "        org.schabi.newpipe.music.PlayLog.started(context, info);   // NewPipe Sync\n")
    with open(np / "app/proguard-rules.pro", "a", encoding="utf-8") as f:
        f.write("-keep class org.schabi.newpipe.music.** { *; }\n"
                "-keep class org.schabi.newpipe.menus.** { *; }\n")


def load_queue_ahead(np, edit):
    """The song playing and the next three of any queue that plays as sound are loaded whole
    (android/app/.../music/QueueAhead). ExoPlayer loads a queue in order by itself; NewPipe lets
    it 50 seconds ahead and looks up one song ahead: here it gets more room, and more songs."""
    java = "app/src/main/java/org/schabi/newpipe/player/"
    load = java + "helper/LoadController.java"
    edit(load,
         "    private boolean preloadingEnabled = true;\n",
         "    private boolean preloadingEnabled = true;\n"
         "    // NewPipe Sync: whether what loads now has a picture (music/QueueAhead)\n"
         "    private boolean pictures = true;\n")
    edit(load,
         "    @Override\n"
         "    public boolean shouldContinueLoading(final long playbackPositionUs,\n",
         "    @Override\n"
         "    public void onTracksSelected(\n"
         "            final com.google.android.exoplayer2.Timeline timeline,\n"
         "            final com.google.android.exoplayer2.source.MediaPeriodId period,\n"
         "            final com.google.android.exoplayer2.Renderer[] renderers,\n"
         "            final com.google.android.exoplayer2.source.TrackGroupArray groups,\n"
         "            final com.google.android.exoplayer2.trackselection.ExoTrackSelection[] chosen) {\n"
         "        pictures = false;\n"
         "        for (int i = 0; i < renderers.length; i++) {\n"
         "            pictures |= chosen[i] != null && renderers[i].getTrackType()\n"
         "                    == com.google.android.exoplayer2.C.TRACK_TYPE_VIDEO;\n"
         "        }\n"
         "        super.onTracksSelected(timeline, period, renderers, groups, chosen);\n"
         "    }\n\n"
         "    @Override\n"
         "    public boolean shouldContinueLoading(final long playbackPositionUs,\n")
    edit(load,
         "        return super.shouldContinueLoading(\n"
         "                playbackPositionUs, bufferedDurationUs, playbackSpeed);\n",
         "        // NewPipe Sync: sound loads further, into the next songs of the queue\n"
         "        return super.shouldContinueLoading(\n"
         "                playbackPositionUs, bufferedDurationUs, playbackSpeed)\n"
         "                || org.schabi.newpipe.music.QueueAhead.mayLoad(pictures,\n"
         "                        getAllocator().getTotalBytesAllocated());\n")
    queue = java + "playback/MediaSourceManager.java"
    edit(queue,
         "    private static final int MAXIMUM_LOADER_SIZE = WINDOW_SIZE * 2 + 1;\n",
         "    // (NewPipe Sync: and the songs loaded ahead)\n"
         "    private static final int MAXIMUM_LOADER_SIZE = WINDOW_SIZE * 2 + 1\n"
         "            + org.schabi.newpipe.music.QueueAhead.SONGS;\n")
    edit(queue,
         "        for (final PlayQueueItem item : itemsToLoad.neighbors) {\n"
         "            maybeLoadItem(item);\n"
         "        }\n",
         "        // NewPipe Sync: the one to play now is looked up first; then the ones next to it, and\n"
         "        // the next songs\n"
         "        if (!isCorrectionNeeded(itemsToLoad.center)) {\n"
         "            for (final PlayQueueItem item : itemsToLoad.neighbors) {\n"
         "                maybeLoadItem(item);\n"
         "            }\n"
         "            for (final PlayQueueItem item : org.schabi.newpipe.music.QueueAhead\n"
         "                    .next(playbackListener, playQueue)) {\n"
         "                maybeLoadItem(item);\n"
         "            }\n"
         "        }\n")
    edit(queue,
         "            playlist.update(itemIndex, mediaSource, removeMediaSourceHandler,\n"
         "                    this::maybeSynchronizePlayer);\n"
         "        }\n",
         "            playlist.update(itemIndex, mediaSource, removeMediaSourceHandler,\n"
         "                    this::maybeSynchronizePlayer);\n"
         "        }\n"
         "        if (item == playQueue.getItem()) {\n"
         "            loadDebounced();    // NewPipe Sync: now the songs after it\n"
         "        }\n")


def play_films_in_auto(np, edit):
    """Home Media's films play in "Auto", on top of their list of qualities: they start at once in
    the best size the connection carries, which changes while they play (android/app/.../homemedia:
    FilmPlay, FilmTrack, FilmLoad). Everything else plays as before."""
    java = "app/src/main/java/org/schabi/newpipe/"
    film = "org.schabi.newpipe.homemedia."
    # the choice, when you haven't picked a size, and to go back to when you have
    edit(java + "player/resolver/VideoPlaybackResolver.java",
         "        } else if (playbackQuality == null) {\n"
         "            videoIndex = qualityResolver.getDefaultResolutionIndex(videoStreamsList);\n"
         "        } else {\n"
         "            videoIndex = qualityResolver.getOverrideResolutionIndex(videoStreamsList,\n"
         "                    getPlaybackQuality());\n"
         "        }\n",
         "        } else if (playbackQuality == null\n"
         f"                || {film}FilmPlay.AUTO.equals(playbackQuality)) {{\n"
         "            // NewPipe Sync: \"Auto\", the size that follows the connection (Home Media)\n"
         f"            videoIndex = {film}FilmPlay.pick(info, videoStreamsList,\n"
         "                    qualityResolver.getDefaultResolutionIndex(videoStreamsList));\n"
         "        } else {\n"
         f"            videoIndex = {film}FilmPlay.picked(info, videoStreamsList,\n"
         "                    qualityResolver.getOverrideResolutionIndex(videoStreamsList,\n"
         "                            getPlaybackQuality()));\n"
         "        }\n")
    # its sound is in it: a language that was picked for another video is no reason to load it twice
    edit(java + "player/resolver/VideoPlaybackResolver.java",
         "        if (audio != null && (video == null || video.isVideoOnly() || audioTrack != null)) {\n",
         "        if (audio != null && (video == null || video.isVideoOnly() || audioTrack != null\n"
         f"                && !{film}SmartPlay.hasSoundAlone(info))) {{ // (NewPipe Sync)\n")
    # nor does it wait for its subtitles
    edit(java + "player/resolver/VideoPlaybackResolver.java",
         "            return new MergingMediaSource(true, mediaSources.toArray(new MediaSource[0]));\n",
         "            // NewPipe Sync: a video from Home Media doesn't wait for its subtitles\n"
         f"            return {film}SmartPlay.together(info, mediaSources);\n")
    edit(java + "player/resolver/VideoPlaybackResolver.java",
         "import com.google.android.exoplayer2.source.MergingMediaSource;\n", "")
    player = java + "player/Player.java"
    # in the background, only the sound of it is loaded, also after a video from elsewhere
    edit(player,
         "        if (isAudioOnly && videoResolver.getStreamSourceType().orElse(\n"
         "                SourceType.VIDEO_WITH_AUDIO_OR_AUDIO_ONLY)\n"
         "                == SourceType.VIDEO_WITH_AUDIO_OR_AUDIO_ONLY) {\n",
         f"        if (isAudioOnly && ({film}SmartPlay.hasSoundAlone(info)\n"
         "                || videoResolver.getStreamSourceType().orElse(   // (NewPipe Sync)\n"
         "                SourceType.VIDEO_WITH_AUDIO_OR_AUDIO_ONLY)\n"
         "                == SourceType.VIDEO_WITH_AUDIO_OR_AUDIO_ONLY)) {\n")
    edit(player,
         "        trackSelector = new DefaultTrackSelector(context, PlayerHelper.getQualitySelector());\n",
         "        // NewPipe Sync: a film's pieces come in the size its connection carries\n"
         "        trackSelector = new DefaultTrackSelector(context,\n"
         f"                {film}FilmTrack.factory(\n"
         "                        PlayerHelper.getQualitySelector()));\n")
    # a film goes on at the start of a piece, where that one is enough to play; and one that wasn't
    # begun on this phone, where you stopped on another device. The player knows that before it
    # loads anything
    edit(player,
         "        simpleExoPlayer.setMediaSource(mediaSource, false);\n",
         "        simpleExoPlayer.setMediaSource(mediaSource, false);\n"
         "        // NewPipe Sync: where a film goes on, before the player asks for its beginning\n"
         f"        {film}FilmPlay.prepares(simpleExoPlayer, playQueue);\n")
    edit(player,
         "                simpleExoPlayer.seekTo(playQueueIndex, item.getRecoveryPosition());\n",
         f"                {film}FilmPlay.goes(     // (NewPipe Sync)\n"
         "                        simpleExoPlayer, playQueueIndex, item);\n")
    edit(player,
         "                simpleExoPlayer.seekToDefaultPosition(playQueueIndex);\n",
         f"                {film}FilmPlay.goes(     // (NewPipe Sync)\n"
         "                        simpleExoPlayer, playQueueIndex, item);\n")
    edit(player,
         "            simpleExoPlayer.seekTo(MathUtils.clamp(positionMillis, 0,\n"
         "                    simpleExoPlayer.getDuration()));\n",
         f"            simpleExoPlayer.seekTo({film}FilmPlay.to(\n"
         "                    simpleExoPlayer, MathUtils.clamp(positionMillis, 0,\n"
         "                    simpleExoPlayer.getDuration())));\n")
    # the button says "Auto 480p", the list "Auto"
    ui = java + "player/ui/VideoPlayerUi.java"
    edit(ui, "import org.schabi.newpipe.extractor.MediaFormat;\n", "")
    edit(ui,
         "            qualityPopupMenu.getMenu().add(POPUP_MENU_ID_QUALITY, i, Menu.NONE, MediaFormat\n"
         "                    .getNameById(videoStream.getFormatId()) + \" \" + videoStream.getResolution());\n",
         "            qualityPopupMenu.getMenu().add(POPUP_MENU_ID_QUALITY, i, Menu.NONE,\n"
         f"                    {film}FilmPlay.name(videoStream));\n")
    edit(ui,
         "        qualityPopupMenu.setOnDismissListener(this);\n\n"
         "        player.getSelectedVideoStream()\n"
         "                .ifPresent(s -> binding.qualityTextView.setText(s.getResolution()));\n",
         "        qualityPopupMenu.setOnDismissListener(this);\n\n"
         "        showQuality();\n")
    edit(ui,
         "        isSomePopupMenuVisible = false; //TODO check if this works\n"
         "        player.getSelectedVideoStream()\n"
         "                .ifPresent(s -> binding.qualityTextView.setText(s.getResolution()));\n",
         "        isSomePopupMenuVisible = false; //TODO check if this works\n"
         "        showQuality();\n")
    edit(ui,
         "                .map(s -> MediaFormat.getNameById(s.getFormatId()) + \" \" + s.getResolution())\n",
         f"                .map({film}FilmPlay::name)\n")
    edit(ui,
         "    private void buildQualityMenu() {\n",
         "    /** NewPipe Sync: what plays; in \"Auto\" also the size of the picture now. */\n"
         "    private void showQuality() {\n"
         "        player.getSelectedVideoStream().ifPresent(s -> binding.qualityTextView.setText(\n"
         f"                {film}FilmPlay.label(s)));\n"
         "    }\n\n"
         "    private void buildQualityMenu() {\n")
    edit(ui,
         "        binding.surfaceView.setAspectRatio(((float) videoSize.width) / videoSize.height);\n"
         "    }\n",
         "        binding.surfaceView.setAspectRatio(((float) videoSize.width) / videoSize.height);\n"
         "        showQuality();\n"
         "    }\n")
    # how far a film is loaded, and how much of it is enough to start
    load = java + "player/helper/LoadController.java"
    edit(load,
         "    private boolean pictures = true;\n",
         "    private boolean pictures = true;\n"
         "    // … and the film in Auto it is, if it is one\n"
         f"    private {film}FilmTrack film;\n")
    edit(load,
         "        super.onTracksSelected(timeline, period, renderers, groups, chosen);\n",
         f"        film = {film}FilmTrack.in(chosen);\n"
         "        if (film == null) {             // (nobody looks: it goes on without its picture)\n"
         f"            film = {film}FilmTrack.at(timeline, period);\n"
         "        }\n"
         "        super.onTracksSelected(timeline, period, renderers, groups, chosen);\n")
    edit(load,
         "        // NewPipe Sync: sound loads further, into the next songs of the queue\n",
         "        if (film != null) {\n"
         "            return film.mayLoad(bufferedDurationUs,\n"
         "                    getAllocator().getTotalBytesAllocated());\n"
         "        }\n"
         "        // NewPipe Sync: sound loads further, into the next songs of the queue\n")
    edit(load,
         "    public void disablePreloadingOfCurrentTrack() {\n",
         "    @Override\n"
         "    public boolean shouldStartPlayback(\n"
         "            final com.google.android.exoplayer2.Timeline timeline,\n"
         "            final com.google.android.exoplayer2.source.MediaPeriodId period,\n"
         "            final long bufferedDurationUs, final float playbackSpeed,\n"
         "            final boolean rebuffering, final long targetLiveOffsetUs) {\n"
         f"        final {film}FilmTrack plays =\n"
         f"                {film}FilmTrack.at(timeline, period);\n"
         "        return plays != null ? plays.mayPlay(bufferedDurationUs)\n"
         "                : super.shouldStartPlayback(timeline, period, bufferedDurationUs,\n"
         "                        playbackSpeed, rebuffering, targetLiveOffsetUs);\n"
         "    }\n\n"
         "    public void disablePreloadingOfCurrentTrack() {\n")
    # the server begins with a film as soon as its page is looked up, if that is to play it now: the
    # page was opened, or it is the film's turn in the queue (which looks up the next one as well)
    detail = java + "fragments/detail/VideoDetailFragment.java"
    edit(detail,
         "        currentWorker = ExtractorHelper.getStreamInfo(serviceId, url, forceLoad)\n",
         "        // NewPipe Sync: the server begins with a film that plays as soon as it is open\n"
         f"        {film}FilmPlay.opens(serviceId,\n"
         "                autoPlayEnabled || forceFullscreen ? url : null);\n"
         "        currentWorker = ExtractorHelper.getStreamInfo(serviceId, url, forceLoad)\n")
    edit(java + "player/playback/MediaSourceManager.java",
         "        maybeLoadItem(itemsToLoad.center);\n",
         f"        {film}FilmPlay.turnOf(itemsToLoad.center);     // NewPipe Sync\n"
         "        maybeLoadItem(itemsToLoad.center);\n")
    # opening Home Media finds out how fast the connection is, before a film is started
    pages = java + "fragments/list/kiosk/"
    edit(pages + "KioskFragment.java",
         "        super.onResume();\n",
         "        super.onResume();\n"
         f"        {film}FilmPlay.opened(serviceId);     // NewPipe Sync\n")
    edit(pages + "DefaultKioskFragment.java",
         "            updateSelectedDefaultKiosk();\n"
         "            reloadContent();\n",
         "            updateSelectedDefaultKiosk();\n"
         "            reloadContent();\n"
         f"            {film}FilmPlay.opened(serviceId); // NewPipe Sync\n")
    edit(detail,
         "        currentInfo = info;\n"
         "        setInitialData(info.getServiceId(), info.getOriginalUrl(), info.getName(), playQueue);\n",
         "        currentInfo = info;\n"
         "        // NewPipe Sync: a film opened from the history, say\n"
         f"        {film}FilmPlay.opened(info.getServiceId());\n"
         "        setInitialData(info.getServiceId(), info.getOriginalUrl(), info.getName(), playQueue);\n")


def keep_films_playing(np, edit):
    """A video from Home Media plays on when you go to full screen or back, leave the app, or open
    it again (android/app/.../homemedia: FilmPlay.reloads, FilmTrack). NewPipe looked it up anew
    each time, to go over from its picture to its sound alone, or back: it stood still for seconds,
    and when that came twice within a few seconds, it began from its beginning."""
    java = "app/src/main/java/org/schabi/newpipe/player/"
    film = "org.schabi.newpipe.homemedia."
    player = java + "Player.java"
    # when that is needed after all
    edit(player,
         "        if (videoRendererIndex == RENDERER_UNAVAILABLE && !isStreamTypeAudio) {\n",
         f"        if ({film}SmartPlay.hasSoundAlone(streamInfo)) {{\n"
         "            // NewPipe Sync: a video from Home Media goes on as it is, if it can\n"
         f"            return {film}FilmPlay.reloads(!isAudioOnly,\n"
         "                    getSelectedVideoStream().orElse(null),\n"
         "                    videoRendererIndex != RENDERER_UNAVAILABLE);\n"
         "        }\n\n"
         "        if (videoRendererIndex == RENDERER_UNAVAILABLE && !isStreamTypeAudio) {\n")
    # when it isn't, the place that was noted for it is none to come back to
    edit(player,
         "            if (playQueueManagerReloadingNeeded(sourceType, info, getVideoRendererIndex())) {\n"
         "                reloadPlayQueueManager();\n"
         "            }\n",
         "            if (playQueueManagerReloadingNeeded(sourceType, info, getVideoRendererIndex())) {\n"
         "                reloadPlayQueueManager();\n"
         f"            }} else if (hasTimeline && {film}SmartPlay.hasSoundAlone(info)) {{\n"
         "                // NewPipe Sync: it goes on. (Noting its place has the queue look at what\n"
         "                // comes next: MediaSourceManager.) \"Previous\" is to begin at its start.\n"
         "                playQueue.unsetRecovery(playQueue.getIndex());\n"
         "                if (videoAndSubtitlesEnabled && currentState == STATE_PLAYING) {\n"
         "                    // (a pause in the notification had brought its controls up)\n"
         "                    UIs.get(VideoPlayerUi.class).filter(ui -> !ui.isSomePopupMenuVisible())\n"
         "                            .ifPresent(ui -> ui.hideControls(\n"
         "                                    VideoPlayerUi.DEFAULT_CONTROLS_DURATION,\n"
         "                                    VideoPlayerUi.DEFAULT_CONTROLS_HIDE_TIME));\n"
         "                }\n"
         "            }\n")
    # the place, also before the player knows how long the video is: any video, not only ours
    edit(player,
         "        // No checks due to https://github.com/TeamNewPipe/NewPipe/pull/7195#issuecomment-962624380\n",
         "        // NewPipe Sync: while the player doesn't know yet how long a video is, what follows\n"
         "        // makes \"at its beginning\" of any place. (Something live has no place to keep.)\n"
         "        if (duration == C.TIME_UNSET && windowPos > 0 && playQueue.getItem() != null\n"
         "                && !StreamTypeUtil.isLiveStream(playQueue.getItem().getStreamType())\n"
         "                && !simpleExoPlayer.getCurrentTimeline().isEmpty()\n"
         "                && simpleExoPlayer.getCurrentMediaItemIndex() == queuePos) {\n"
         "            setRecovery(queuePos, windowPos);\n"
         "            return;\n"
         "        }\n\n"
         "        // No checks due to https://github.com/TeamNewPipe/NewPipe/pull/7195#issuecomment-962624380\n")
    # the "Background" button
    edit(player,
         "        if (oldPlayerType != playerType && playQueue != null) {\n",
         "        if (oldPlayerType != playerType && playQueue != null && audioPlayerSelected()\n"
         "                && currentItem != null && currentItem == playQueue.getItem()\n"
         "                && !exoPlayerIsNull() && !simpleExoPlayer.getCurrentTimeline().isEmpty()\n"
         f"                && getCurrentStreamInfo().filter({film}SmartPlay\n"
         "                        ::hasSoundAlone).isPresent()) {\n"
         "            // NewPipe Sync: a video from Home Media goes on in the background\n"
         "            useVideoAndSubtitles(false);\n"
         "        } else if (oldPlayerType != playerType && playQueue != null) {\n")
    edit(player,
         "            simpleExoPlayer.seekTo(playQueue.getIndex(), newQueue.getItem().getRecoveryPosition());\n",
         f"            if (!{film}FilmPlay.isAt(simpleExoPlayer,\n"
         "                    newQueue.getItem())) {      // (NewPipe Sync: it is there already)\n"
         "                simpleExoPlayer.seekTo(playQueue.getIndex(),\n"
         "                        newQueue.getItem().getRecoveryPosition());\n"
         "            }\n")
    # it was paused when you left, and goes on by the button of your headphones, say
    page = java + "ui/MainPlayerUi.java"
    edit(page,
         "    private boolean fragmentIsVisible = false;\n",
         "    private boolean fragmentIsVisible = false;\n"
         "    private boolean wasLeft = false;        // (NewPipe Sync: the app, since this is there)\n")
    edit(page,
         "            fragmentIsVisible = false;\n"
         "            onFragmentStopped();\n",
         "            fragmentIsVisible = false;\n"
         "            wasLeft = true;\n"
         "            onFragmentStopped();\n")
    edit(page,
         "        super.onPlaying();\n"
         "        checkLandscape();\n",
         "        super.onPlaying();\n"
         "        checkLandscape();\n"
         "        if (wasLeft && !fragmentIsVisible && !player.isAudioOnly()\n"
         "                && getMinimizeOnExitAction(context) == MINIMIZE_ON_EXIT_MODE_BACKGROUND) {\n"
         "            // NewPipe Sync: nobody looks at a video from Home Media\n"
         f"            {film}FilmPlay.goesOnUnseen(player, () -> !fragmentIsVisible);\n"
         "        }\n")
    # its picture comes back at once when what it began with is still there: the player keeps that,
    # from the last whole picture on
    edit(java + "helper/LoadController.java",
         "    public void disablePreloadingOfCurrentTrack() {\n",
         "    @Override\n"
         "    public boolean retainBackBufferFromKeyframe() {\n"
         "        return true;        // NewPipe Sync: a picture that is switched on again needs it\n"
         "    }\n\n"
         "    public void disablePreloadingOfCurrentTrack() {\n")
    # what comes next in the queue was looked up with its picture, or without: as you look or not
    queue = java + "playback/MediaSourceManager.java"
    edit(queue,
         "        return mediaSource != null && mediaSource.shouldBeReplacedWith(item,\n"
         "                index != playQueue.getIndex());\n",
         "        return mediaSource != null && (mediaSource.shouldBeReplacedWith(item,\n"
         "                index != playQueue.getIndex())\n"
         "                // NewPipe Sync: a video from Home Media comes with its picture if you look\n"
         "                || index != playQueue.getIndex()\n"
         f"                && {film}FilmPlay.isOfOtherKind(mediaSource,\n"
         "                        playbackListener));\n")
    # "Next", just as it is put there: NewPipe sends the player to it at once. But the player still
    # has what was there before, loses that while it is at it, and stops, or goes on to the one after
    edit(queue,
         "    private final Handler removeMediaSourceHandler = new Handler();\n",
         "    private final Handler removeMediaSourceHandler = new Handler();\n\n"
         "    // NewPipe Sync: what was put into the list just now, and the player doesn't have yet\n"
         "    private final Set<ManagedMediaSource> onItsWay = new java.util.HashSet<>();\n")
    edit(queue,
         "        return mediaSource.isStreamEqual(playQueueItem);\n",
         "        // NewPipe Sync: the player is sent there once it has it (onMediaSourceReceived)\n"
         "        return mediaSource.isStreamEqual(playQueueItem) && !onItsWay.contains(mediaSource);\n")
    edit(queue,
         "            playlist.update(itemIndex, mediaSource, removeMediaSourceHandler,\n"
         "                    this::maybeSynchronizePlayer);\n",
         "            onItsWay.add(mediaSource);          // (NewPipe Sync)\n"
         "            playlist.update(itemIndex, mediaSource, removeMediaSourceHandler, () -> {\n"
         "                onItsWay.remove(mediaSource);\n"
         "                maybeSynchronizePlayer();\n"
         "            });\n")
    edit(queue,
         "        if (!currentSource.shouldBeReplacedWith(currentItem, true)) {\n",
         "        if (!currentSource.shouldBeReplacedWith(currentItem, true)     // (NewPipe Sync)\n"
         f"                && !{film}FilmPlay.lacksPicture(currentSource,\n"
         "                        playbackListener)) {\n")


def start_songs_at_once(np, edit):
    """A song is heard as soon as its first seconds are here (android/app/.../homemedia/SongPlay):
    what isn't sound waits until they are. That is the pictures, NewPipe's page of the song behind
    the music player, and of a song from Home Media the others of its album, which NewPipe looks up
    with it for "Up next" and its auto-queue."""
    java = "app/src/main/java/org/schabi/newpipe/"
    song = "org.schabi.newpipe.homemedia.SongPlay"
    edit(java + "MainActivity.java",
         "                            && PlayerHolder.getInstance().isPlayerOpen()) {\n"
         "                        openMiniPlayerIfMissing();\n",
         "                            && PlayerHolder.getInstance().isPlayerOpen()) {\n"
         "                        // NewPipe Sync: as long as nobody sees it, the song comes first\n"
         f"                        {song}.onceHeard(getLifecycle(), () -> {{\n"
         "                            if (!isDestroyed()) {\n"
         "                                openMiniPlayerUponPlayerStarted();\n"
         "                            }\n"
         "                        });\n")
    edit(java + "player/playback/MediaSourceManager.java",
         "        maybeLoadItem(itemsToLoad.center);\n",
         f"        {song}.turnOf(playbackListener, itemsToLoad.center);\n"
         "        maybeLoadItem(itemsToLoad.center);\n")
    edit(java + "fragments/list/videos/RelatedItemsFragment.java",
         "        return Single.fromCallable(() -> relatedItemsInfo);\n",
         "        // NewPipe Sync: next to a song the others of its album, once it plays\n"
         "        return Single.fromCallable(() ->\n"
         f"                {song}.upNext(relatedItemsInfo));\n")
    edit(java + "player/Player.java",
         "        // auto queue when starting playback on the last item when not repeating\n",
         "        // NewPipe Sync: after a song comes its album, which is here once the song plays\n"
         f"        {song}.album(info, () -> getCurrentStreamInfo()\n"
         "                .filter(now -> now == info).ifPresent(this::maybeAutoQueueNextStream));\n"
         "        // auto queue when starting playback on the last item when not repeating\n")


def explain_refused_vpn(np, edit):
    """A page that YouTube refused because of the VPN's address says so and what ends it, opens the
    VPN's app, and loads again when the connection has changed (android/app/.../vpn/VpnRefusal)."""
    java = "app/src/main/java/org/schabi/newpipe/error/"
    edit(java + "ErrorInfo.kt",
         "                throwable is SignInConfirmNotBotException ->\n"
         "                    ErrorMessage(\n",
         "                throwable is SignInConfirmNotBotException ->\n"
         "                    // NewPipe Sync: it is the VPN's address\n"
         "                    org.schabi.newpipe.vpn.VpnRefusal.words().takeIf { it != 0 }\n"
         "                        ?.let { ErrorMessage(it) } ?: ErrorMessage(\n")
    edit(java + "ErrorPanelHelper.kt",
         "        if (errorInfo.openInBrowserUrl != null) {\n"
         "            errorOpenInBrowserButton.isVisible = true\n",
         "        // NewPipe Sync: the button for a VPN whose address YouTube refuses\n"
         "        org.schabi.newpipe.vpn.VpnRefusal.shown(\n"
         "            fragment,\n"
         "            errorInfo,\n"
         "            errorActionButton,\n"
         "            errorRetryButton\n"
         "        )\n\n"
         "        if (errorInfo.openInBrowserUrl != null) {\n"
         "            errorOpenInBrowserButton.isVisible = true\n")
    edit(java + "ErrorPanelHelper.kt",
         "    fun hide() {\n",
         "    fun hide() {\n"
         "        // NewPipe Sync: over which connection a page begins to load\n"
         "        org.schabi.newpipe.vpn.VpnRefusal.loading(fragment)\n")
    # (Android says whether an app is there only to those that name it)
    edit("app/src/main/AndroidManifest.xml",
         "    </queries>\n",
         "        <!-- NewPipe Sync: its button when YouTube refuses the VPN's address -->\n"
         "        <package android:name=\"ch.protonvpn.android\" />\n"
         "    </queries>\n")


def fit_menus(np, edit):
    """Long-press menus that fit what is held (android/app/.../menus/MenuFit): no "Show channel
    details" where there are no channels (Home Media, the Internet Archive: it opened a broken
    page), "Go to album" or "Go to show" for Home Media's songs and episodes instead, no Download
    or Save to Home Media on a live stream, "Mark as played" for a song."""
    java = "app/src/main/java/org/schabi/newpipe/"
    # every stream's long-press menu (lists, playlists, history, feed, related)
    edit(java + "info_list/dialog/InfoItemDialog.java",
         "            return new InfoItemDialog(this.activity, this.fragment, this.infoItem, this.entries);\n",
         "            // NewPipe Sync: only what fits this item (MenuFit)\n"
         "            org.schabi.newpipe.menus.MenuFit.fit(context, infoItem, entries);\n"
         "            return new InfoItemDialog(this.activity, this.fragment, this.infoItem, this.entries);\n")
    # the play queue's item menu
    edit(java + "QueueItemMenuUtil.java",
         "        popupMenu.inflate(R.menu.menu_play_queue_item);\n",
         "        popupMenu.inflate(R.menu.menu_play_queue_item);\n"
         "        // NewPipe Sync: only what fits this item (MenuFit)\n"
         "        org.schabi.newpipe.menus.MenuFit.fitQueueItem(popupMenu.getMenu(), item);\n")
    # holding the mini player opened the uploader's channel even where there is none (a Home
    # Media movie): an empty channel page
    edit(java + "fragments/detail/VideoDetailFragment.java",
         "        final View.OnLongClickListener overlayListener = makeOnLongClickListener(info ->\n"
         "                openChannel(info.getUploaderUrl(), info.getUploaderName()));\n",
         "        final View.OnLongClickListener overlayListener = makeOnLongClickListener(info -> {\n"
         "            // NewPipe Sync: only where there is a channel (not Home Media's movies)\n"
         "            if (!isEmpty(info.getUploaderUrl())) {\n"
         "                openChannel(info.getUploaderUrl(), info.getUploaderName());\n"
         "            }\n"
         "        });\n")


def add_backup(np, edit):
    """One file moves a whole phone (android/app/.../backup). NewPipe's Export database also
    takes NewPipe Sync's own data (Home Media's settings, Find torrents, the music player; never
    the Home Media sign-in or the pairing), in one more entry of the zip that official NewPipe
    never looks at; Import database brings it back if you say so; and a row of its own brings it
    without touching the library. Also mends NewPipe's settings import, which loses every decimal
    setting (playback speed, pitch) and keeps the update check's time as the wrong kind of
    number."""
    java = "app/src/main/java/org/schabi/newpipe/"
    manager = java + "settings/export/ImportExportManager.kt"
    # the export: our entry after NewPipe's three
    edit(manager,
         "                    .`object`(preferences.all)\n"
         "                    .done()\n"
         "            }\n",
         "                    .`object`(preferences.all)\n"
         "                    .done()\n"
         "            }\n"
         "\n"
         "            // NewPipe Sync: its own data, as chosen (backup/Backup), in an entry of its own\n"
         "            // that official NewPipe never looks at; and what kind of number each setting is\n"
         "            org.schabi.newpipe.backup.Backup.addTo(outZip, preferences)\n")
    # the settings import: NewPipe takes a setting's kind from what the JSON reader hands back.
    # A decimal comes back as a Double, for which it has no case (it tests for Float): playback
    # speed, pitch, the speed step, brightness and the popup's width were dropped. And a whole
    # number that fits comes back as an Int, also where the setting is a Long: the time of the
    # next update check, so checking for updates failed after an import. (In NewPipe 0.29.3 and
    # its dev branch on 2026-12-22. Not reported to TeamNewPipe: the user decides that.)
    edit(manager,
         "            for ((key, value) in jsonObject) {\n"
         "                when (value) {\n",
         "            // NewPipe Sync: each number as the kind of setting it was (backup/PrefTypes).\n"
         "            // NewPipe itself drops the decimals here (the reader gives a Double, never a\n"
         "            // Float: playback speed, pitch) and keeps a Long that fits as an Int.\n"
         "            val kinds = org.schabi.newpipe.backup.Backup.settingKinds(zipFile, preferences)\n"
         "            for ((key, parsed) in jsonObject) {\n"
         "                val value = kinds.typed(key, parsed)\n"
         "                when (value) {\n")
    # … which leans on knowing NewPipe's settings that are Longs, for files that don't say
    # (backup/PrefTypes.KNOWN_LONGS): stop when NewPipe renames one or keeps a new one
    keys = (np / "app/src/main/res/values/settings_keys.xml").read_text(encoding="utf-8")
    for name, value in (("update_expiry_key", "update_expiry_key"),
                        ("kao_last_checked_key", "kao_last_checked"),
                        ("screen_brightness_timestamp_key", "screen_brightness_timestamp_key")):
        if f'<string name="{name}">{value}</string>' not in keys:
            sys.exit(f"apply: NewPipe's setting {name} is no longer called \"{value}\": "
                     "update KNOWN_LONGS in android/app/.../backup/PrefTypes.java (and here)")
    longs = {"MainActivity.java": 1, "NewVersionWorker.kt": 1,
             "player/helper/PlayerHelper.java": 1, "settings/migration/SettingMigrations.java": 1,
             # not settings: the import itself, the media session, the file writers
             "settings/export/ImportExportManager.kt": 2,
             "player/mediasession/MediaSessionPlayerUi.java": 1,
             "player/mediasession/PlayQueueNavigator.java": 3,
             "streams/Mp4FromDashWriter.java": 8, "streams/OggFromWebMWriter.java": 1,
             "streams/WebMWriter.java": 1}
    ours = ("sync/", "homemedia/", "torrents/", "shuffle/", "music/", "menus/", "backup/")
    found = {}
    root = np / java
    for path in sorted(root.rglob("*")):
        rel = path.relative_to(root).as_posix()
        if path.suffix in (".java", ".kt") and not rel.startswith(ours):
            n = path.read_text(encoding="utf-8").count("putLong(")
            if n:
                found[rel] = n
    if found != longs:
        changed = sorted(k for k in set(found) | set(longs) if found.get(k) != longs.get(k))
        sys.exit("apply: NewPipe keeps Longs in other places than it did: " + ", ".join(changed)
                 + ". If one is a new setting, add its name to KNOWN_LONGS in android/app/.../"
                 "backup/PrefTypes.java; then bring the list in add_backup up to date.")

    backup = java + "settings/BackupRestoreSettingsFragment.java"
    # Settings → Backup and restore: Export database first asks what of NewPipe Sync's own goes
    # into the file, and "Import NewPipe Sync's data only" gets a row
    edit(backup,
         "            importExportHelper.onImportPreviousSelected();\n"
         "            return true;\n"
         "        });\n",
         "            importExportHelper.onImportPreviousSelected();\n"
         "            return true;\n"
         "        });\n"
         "\n"
         "        // NewPipe Sync: Export database asks what of its own goes into the file too, and\n"
         "        // \"Import NewPipe Sync's data only\" gets a row (backup/BackupUi)\n"
         "        org.schabi.newpipe.backup.BackupUi.addTo(this);\n")
    # Nothing else may have opened the database yet: Android started the app anew right in its
    # settings, and without Wi-Fi no sync has run. NewPipe's export then failed ("database is not
    # initialized") and left an empty file
    edit(backup,
         "            //checkpoint before export\n",
         "            // NewPipe Sync: nothing else may have opened the database yet\n"
         "            NewPipeDatabase.getInstance(requireContext());\n"
         "            //checkpoint before export\n")
    # Import database: before anything is replaced, ask which of NewPipe Sync's own data in the
    # file to bring (it is brought on the way out, in finishImport: see main(), step 3)
    edit(backup,
         "                    .setPositiveButton(R.string.ok, (d, id) ->\n"
         "                            importDatabase(file, lastImportDataUri))\n",
         "                    .setPositiveButton(R.string.ok, (d, id) ->\n"
         "                            // NewPipe Sync: first, which of its own data to bring\n"
         "                            org.schabi.newpipe.backup.BackupUi.beforeImport(this, file,\n"
         "                                    () -> importDatabase(file, lastImportDataUri)))\n")
    # the settings came from another phone: what was that phone's alone goes
    edit(backup,
         "                            cleanImport(context, prefs);\n",
         "                            cleanImport(context, prefs);\n"
         "                            org.schabi.newpipe.backup.Backup.settingsImported(context);\n")
    # what the two rows say
    strings = "app/src/main/res/values/strings.xml"
    edit(strings,
         '<string name="import_data_summary">Overrides your current history, subscriptions, '
         'playlists and (optionally) settings</string>',
         '<string name="import_data_summary">Overrides your current history, subscriptions, '
         'playlists and (optionally) settings. Asks before it brings NewPipe Sync\\\'s own '
         'data</string>')
    edit(strings,
         '<string name="export_data_summary">Export history, subscriptions, playlists and '
         'settings</string>',
         '<string name="export_data_summary">One file for a new phone: history, subscriptions, '
         'playlists and settings, and NewPipe Sync\\\'s own data if you say so</string>')
    with open(np / "app/proguard-rules.pro", "a", encoding="utf-8") as f:
        f.write("-keep class org.schabi.newpipe.backup.** { *; }\n")


def xml(s):
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


if __name__ == "__main__":
    main()
