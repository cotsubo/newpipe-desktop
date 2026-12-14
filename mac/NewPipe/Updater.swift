// In-app updates for the Mac app. NewPipe asks GitHub for the newest release, downloads the Mac
// disk image in the background, checks it against the SHA-256 digest GitHub publishes for every
// release file, and unpacks the new app next to the old one. The swap happens only after NewPipe
// has quit (when you quit it, or from "Restart now"), done by a small shell script, so the
// running app is never changed under its own feet. If anything goes wrong, the old app stays.

import Cocoa
import CryptoKit

final class Updater {
    enum State: Equatable {
        case idle
        case checking
        case downloading(String)
        case ready(String)
        case failed(String)
    }

    struct Event {
        let text: String
        let restart: Bool   // offer "Restart now"
    }

    static let automaticKey = "updateAutomatically"
    static let lastCheckKey = "updateLastCheck"

    var onEvent: ((Event) -> Void)?
    var onStateChange: (() -> Void)?
    /** Open the new version once it is in place (set by "Restart now"). */
    var relaunchAfterInstall = false

    private(set) var state: State = .idle {
        didSet { onStateChange?() }
    }

    private let currentVersion: String
    private let bundleURL = Bundle.main.bundleURL
    private let bundleID = Bundle.main.bundleIdentifier ?? "io.github.npdesktop.NewPipe"
    private let feedURL: URL?
    /** NPD_UPDATE_FEED points at a test feed: then plain http on this computer is allowed too. */
    private let testing: Bool
    private let logURL: URL
    private let workDir: URL
    private var timer: Timer?
    private var checkedOnce = false
    private var readyApp: URL?
    private let fm = FileManager.default

    init(version: String, logURL: URL) {
        currentVersion = version
        self.logURL = logURL
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        workDir = caches.appendingPathComponent(bundleID, isDirectory: true).appendingPathComponent("Update", isDirectory: true)
        if let test = ProcessInfo.processInfo.environment["NPD_UPDATE_FEED"], !test.isEmpty {
            feedURL = URL(string: test)
            testing = true
        } else {
            feedURL = (Bundle.main.object(forInfoDictionaryKey: "NPDUpdateFeed") as? String).flatMap(URL.init(string:))
            testing = false
        }
    }

    var automatic: Bool {
        get { UserDefaults.standard.object(forKey: Self.automaticKey) as? Bool ?? true }
        set {
            UserDefaults.standard.set(newValue, forKey: Self.automaticKey)
            schedule()
        }
    }

    var isReady: Bool {
        if case .ready = state { return true }
        return false
    }

    /** One line for the Settings page. */
    var statusText: String {
        switch state {
        case .checking: return "Checking for a new version…"
        case .downloading(let v): return "Downloading NewPipe \(v)…"
        case .ready(let v): return "NewPipe \(v) is ready. It installs when you quit NewPipe."
        case .failed(let why): return why
        case .idle:
            guard let last = UserDefaults.standard.object(forKey: Self.lastCheckKey) as? Date else { return "" }
            let f = DateFormatter()
            f.dateStyle = .medium
            f.timeStyle = .short
            f.doesRelativeDateFormatting = true
            let when = f.string(from: last)
            return "Up to date. Last checked \(when.hasPrefix("Today") || when.hasPrefix("Yesterday") ? when.lowercasedFirst : when)."
        }
    }

    func start() {
        cleanUp()
        schedule()
    }

    // First look 20 seconds after opening (not while NewPipe is starting), then every 6 hours.
    private func schedule() {
        timer?.invalidate()
        timer = nil
        guard automatic else { return }
        timer = Timer.scheduledTimer(withTimeInterval: checkedOnce ? 6 * 3600 : 20, repeats: false) { [weak self] _ in
            guard let self = self else { return }
            self.checkedOnce = true
            self.check(manual: false)
            self.schedule()
        }
    }

    // MARK: checking

    func check(manual: Bool) {
        switch state {
        case .checking:
            if manual { say("NewPipe is already looking for a new version.") }
            return
        case .downloading(let v):
            if manual { say("NewPipe \(v) is downloading. It installs when you quit NewPipe.") }
            return
        case .ready(let v):
            if manual { say("NewPipe \(v) is ready. It installs when you quit NewPipe.", restart: true) }
            return
        default:
            break
        }
        guard let feed = feedURL, allowed(feed) else {
            fail("This copy of NewPipe has no place to look for updates.", manual: manual)
            return
        }
        guard canInstallInPlace else {
            fail("NewPipe can only update itself from the Applications folder. Move NewPipe there (drag it from the disk image) and open it again.", manual: manual)
            return
        }
        state = .checking
        var req = URLRequest(url: feed, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 30)
        req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        req.setValue("NewPipe-Desktop/\(currentVersion) (macOS)", forHTTPHeaderField: "User-Agent")
        URLSession.shared.dataTask(with: req) { data, response, error in
            DispatchQueue.main.async { self.gotRelease(data, response, error, manual: manual) }
        }.resume()
    }

    private func gotRelease(_ data: Data?, _ response: URLResponse?, _ error: Error?, manual: Bool) {
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard error == nil, status == 200, let data = data,
              let release = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            let why = error?.localizedDescription
                ?? (status == 404 ? "GitHub shows no published version"
                    : status == 403 || status == 429 ? "GitHub is limiting how often this network can ask. NewPipe tries again later"
                    : "GitHub answered with error \(status)")
            fail("Could not check for a new version: \(why).", manual: manual)
            return
        }
        UserDefaults.standard.set(Date(), forKey: Self.lastCheckKey)
        let tag = release["tag_name"] as? String ?? ""
        let version = tag.hasPrefix("v") ? String(tag.dropFirst()) : tag
        let unfinished = (release["draft"] as? Bool ?? false) || (release["prerelease"] as? Bool ?? false)
        guard !unfinished, Self.isNewer(version, than: currentVersion) else {
            state = .idle
            if manual { say("NewPipe \(currentVersion) is the newest version.") }
            return
        }
        let assets = release["assets"] as? [[String: Any]] ?? []
        guard let asset = assets.first(where: { ($0["name"] as? String ?? "").hasSuffix("-mac.dmg") }),
              let link = (asset["browser_download_url"] as? String).flatMap(URL.init(string:)), allowed(link),
              let digest = asset["digest"] as? String, digest.lowercased().hasPrefix("sha256:") else {
            fail("NewPipe \(version) is out, but without a Mac download NewPipe can check. Download it from GitHub instead.", manual: manual)
            return
        }
        if let staged = stagedApp(version) {
            readyApp = staged
            becomeReady(version)
            return
        }
        state = .downloading(version)
        log("downloading \(version) from \(link.absoluteString)")
        if manual { say("Downloading NewPipe \(version)… It installs when you quit NewPipe.") }
        let sha = String(digest.dropFirst("sha256:".count)).lowercased()
        download(link, sha256: sha, version: version, manual: manual)
    }

    // MARK: downloading and unpacking

    private func download(_ link: URL, sha256: String, version: String, manual: Bool) {
        URLSession.shared.downloadTask(with: URLRequest(url: link, timeoutInterval: 120)) { tmp, response, error in
            // the downloaded file is deleted when this returns: move it first
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            let dmg = self.workDir.appendingPathComponent("NewPipe-\(version).dmg")
            do {
                guard let tmp = tmp, error == nil, status == 200 else {
                    throw UpdateError(error?.localizedDescription ?? "GitHub answered with error \(status)")
                }
                try self.fm.createDirectory(at: self.workDir, withIntermediateDirectories: true)
                try? self.fm.removeItem(at: dmg)
                try self.fm.moveItem(at: tmp, to: dmg)
            } catch {
                DispatchQueue.main.async { self.fail("Could not download NewPipe \(version): \(error.localizedDescription)", manual: manual) }
                return
            }
            DispatchQueue.global(qos: .utility).async {
                do {
                    let app = try self.unpack(dmg, sha256: sha256, version: version)
                    try? self.fm.removeItem(at: dmg)
                    DispatchQueue.main.async {
                        self.readyApp = app
                        self.becomeReady(version)
                    }
                } catch {
                    try? self.fm.removeItem(at: dmg)
                    DispatchQueue.main.async { self.fail("Could not prepare NewPipe \(version): \(error.localizedDescription)", manual: manual) }
                }
            }
        }.resume()
    }

    /** Check the disk image, copy the app out of it and check that too. Runs off the main thread. */
    private func unpack(_ dmg: URL, sha256 expected: String, version: String) throws -> URL {
        let actual = try Self.sha256(of: dmg)
        guard actual == expected else {
            log("SHA-256 of the download: \(actual); GitHub published: \(expected)")
            throw UpdateError("the download was damaged or changed on the way (it does not match what GitHub published), so it was thrown away")
        }
        let mount = workDir.appendingPathComponent("mount", isDirectory: true)
        _ = try? Self.run("/usr/bin/hdiutil", ["detach", mount.path, "-force"])
        try? fm.removeItem(at: mount)
        try fm.createDirectory(at: mount, withIntermediateDirectories: true)
        try Self.run("/usr/bin/hdiutil", ["attach", dmg.path, "-nobrowse", "-noautoopen", "-readonly", "-noverify", "-mountpoint", mount.path])
        defer {
            _ = try? Self.run("/usr/bin/hdiutil", ["detach", mount.path, "-force"])
            try? fm.removeItem(at: mount)
        }
        let apps = (try? fm.contentsOfDirectory(at: mount, includingPropertiesForKeys: nil)) ?? []
        guard let source = apps.first(where: { $0.pathExtension == "app" && Bundle(url: $0)?.bundleIdentifier == bundleID }) else {
            throw UpdateError("the disk image holds no NewPipe app")
        }
        let staged = workDir.appendingPathComponent("NewPipe-\(version).app", isDirectory: true)
        try? fm.removeItem(at: staged)
        try Self.run("/usr/bin/ditto", [source.path, staged.path])
        guard let info = Bundle(url: staged)?.infoDictionary,
              info["CFBundleIdentifier"] as? String == bundleID,
              info["CFBundleShortVersionString"] as? String == version else {
            try? fm.removeItem(at: staged)
            throw UpdateError("the app in the download is not NewPipe \(version)")
        }
        do {
            try Self.run("/usr/bin/codesign", ["--verify", "--deep", "--strict", staged.path])
        } catch {
            try? fm.removeItem(at: staged)
            throw UpdateError("the app in the download is damaged (its code signature does not check out)")
        }
        log("NewPipe \(version) checked and unpacked to \(staged.path)")
        return staged
    }

    private func becomeReady(_ version: String) {
        state = .ready(version)
        say("NewPipe \(version) is ready. It installs when you quit NewPipe.", restart: true)
    }

    /** An app unpacked earlier (NewPipe quit before installing it) can be used as it is. */
    private func stagedApp(_ version: String) -> URL? {
        let staged = workDir.appendingPathComponent("NewPipe-\(version).app", isDirectory: true)
        guard let info = Bundle(url: staged)?.infoDictionary,
              info["CFBundleIdentifier"] as? String == bundleID,
              info["CFBundleShortVersionString"] as? String == version else { return nil }
        return staged
    }

    /** Remove downloads that are no newer than this app, and a disk image left mounted. */
    private func cleanUp() {
        let mount = workDir.appendingPathComponent("mount", isDirectory: true)
        if fm.fileExists(atPath: mount.path) {
            _ = try? Self.run("/usr/bin/hdiutil", ["detach", mount.path, "-force"])
            try? fm.removeItem(at: mount)
        }
        for item in (try? fm.contentsOfDirectory(at: workDir, includingPropertiesForKeys: nil)) ?? [] {
            let name = item.deletingPathExtension().lastPathComponent
            let version = name.hasPrefix("NewPipe-") ? String(name.dropFirst("NewPipe-".count)) : ""
            if item.pathExtension == "dmg" || !Self.isNewer(version, than: currentVersion) {
                try? fm.removeItem(at: item)
            }
        }
    }

    // MARK: installing

    /** Whether this app sits where it can be replaced (not run from the disk image or a read-only place). */
    var canInstallInPlace: Bool {
        let path = bundleURL.path
        if path.contains("/AppTranslocation/") || path.hasPrefix("/Volumes/") { return false }
        return fm.isWritableFile(atPath: bundleURL.deletingLastPathComponent().path) && fm.isWritableFile(atPath: path)
    }

    /**
     * Called as NewPipe quits: hand the swap to a script that waits for this process to end, moves
     * the old app aside, moves the new one in (or puts the old one back) and, after "Restart now",
     * opens it.
     */
    func installIfReady() {
        guard case .ready(let version) = state, let staged = readyApp, canInstallInPlace else { return }
        let script = """
        pid=$1; app=$2; new=$3; relaunch=$4; log=$5; shift 5
        exec >>"$log" 2>&1
        i=0
        while kill -0 "$pid" 2>/dev/null && [ $i -lt 300 ]; do sleep 0.2; i=$((i+1)); done
        if kill -0 "$pid" 2>/dev/null; then echo "$(date): NewPipe did not quit; the update waits for next time"; exit 1; fi
        old="$(dirname "$app")/.NewPipe-replaced-$$.app"
        if ! mv "$app" "$old"; then echo "$(date): could not move the old app aside"; exit 1; fi
        if ! mv "$new" "$app"; then echo "$(date): could not move the new app in; the old one is back"; mv "$old" "$app"; exit 1; fi
        rm -rf "$old"
        echo "$(date): installed $app"
        if [ "$relaunch" = 1 ]; then open "$@" "$app"; fi
        """
        // a test copy (NPD_DATA_DIR, NPD_UPDATE_FEED, …) opens again with the same settings
        var openArgs: [String] = []
        for (key, value) in ProcessInfo.processInfo.environment where key.hasPrefix("NPD_") {
            openArgs += ["--env", "\(key)=\(value)"]
        }
        // written before the script starts: it appends to the same log
        log("installing \(version) once NewPipe has quit\(relaunchAfterInstall ? ", then opening it" : "")")
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/bin/sh")
        p.arguments = ["-c", script, "npd-update", String(getpid()), bundleURL.path, staged.path,
                       relaunchAfterInstall ? "1" : "0", logURL.path] + openArgs
        p.standardInput = FileHandle.nullDevice
        p.standardOutput = FileHandle.nullDevice
        p.standardError = FileHandle.nullDevice
        do {
            try p.run()
        } catch {
            log("could not start the installer: \(error.localizedDescription)")
        }
    }

    // MARK: helpers

    private func allowed(_ url: URL) -> Bool {
        if url.scheme == "https" { return true }
        return testing && url.scheme == "http" && (url.host == "127.0.0.1" || url.host == "localhost")
    }

    private func say(_ text: String, restart: Bool = false) {
        onEvent?(Event(text: text, restart: restart))
    }

    private func fail(_ why: String, manual: Bool) {
        state = .failed(why)
        log(why)
        if manual { say(why) }
    }

    private func logHandle() -> FileHandle? {
        if let size = (try? fm.attributesOfItem(atPath: logURL.path))?[.size] as? NSNumber, size.intValue > 256_000 {
            try? fm.removeItem(at: logURL)
        }
        if !fm.fileExists(atPath: logURL.path) { fm.createFile(atPath: logURL.path, contents: nil) }
        let h = try? FileHandle(forWritingTo: logURL)
        h?.seekToEndOfFile()
        return h
    }

    private func log(_ line: String) {
        guard let h = logHandle() else { return }
        h.write("\(Date()): \(line)\n".data(using: .utf8)!)
        try? h.close()
    }

    /** "1.0.10" is newer than "1.0.9"; anything that is not a version number is never newer. */
    static func isNewer(_ a: String, than b: String) -> Bool {
        func parts(_ s: String) -> [Int]? {
            let p = s.split(separator: ".").map { Int($0) }
            return p.isEmpty || p.contains(where: { $0 == nil }) ? nil : p.map { $0! }
        }
        guard let x = parts(a), let y = parts(b) else { return false }
        for i in 0..<max(x.count, y.count) {
            let l = i < x.count ? x[i] : 0, r = i < y.count ? y[i] : 0
            if l != r { return l > r }
        }
        return false
    }

    static func sha256(of url: URL) throws -> String {
        let h = try FileHandle(forReadingFrom: url)
        defer { try? h.close() }
        var hasher = SHA256()
        while true {
            let more: Bool = autoreleasepool {
                let chunk = h.readData(ofLength: 1 << 20)
                if chunk.isEmpty { return false }
                hasher.update(data: chunk)
                return true
            }
            if !more { break }
        }
        return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }

    @discardableResult
    static func run(_ tool: String, _ args: [String]) throws -> String {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: tool)
        p.arguments = args
        let pipe = Pipe()
        p.standardOutput = pipe
        p.standardError = pipe
        p.standardInput = FileHandle.nullDevice
        try p.run()
        let out = String(data: pipe.fileHandleForReading.readDataToEndOfFile(), encoding: .utf8) ?? ""
        p.waitUntilExit()
        guard p.terminationStatus == 0 else {
            throw UpdateError("\(URL(fileURLWithPath: tool).lastPathComponent) failed: \(out.trimmingCharacters(in: .whitespacesAndNewlines))")
        }
        return out
    }
}

struct UpdateError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

private extension String {
    var lowercasedFirst: String { prefix(1).lowercased() + dropFirst() }
}
