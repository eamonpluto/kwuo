package dev.kwuo.app

import android.content.Context
import android.system.Os
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

/**
 * Manages the custom-prefix (/data/data/dev.kwuo.app/files/usr) aarch64 bootstrap.
 */
class BootstrapManager(private val context: Context) {

    val prefixDir: File = File(context.filesDir, "usr")
    val homeDir: File = File(context.filesDir, "home")
    val binDir: File = File(prefixDir, "bin")
    val libDir: File = File(prefixDir, "lib")
    val tmpDir: File = File(prefixDir, "tmp")
    val bashBinary: File = File(binDir, "bash")

    fun isInstalled(): Boolean = bashBinary.exists() && bashBinary.canExecute()

    fun preferredShell(): String = if (isInstalled()) bashBinary.absolutePath else "/system/bin/sh"

    fun ensureKwuoBashScript(): File {
        val dir = File(context.filesDir, ".kwuo").apply { mkdirs() }
        val script = File(dir, "kwuo.bash")
        runCatching {
            context.assets.open("kwuo.bash").use { input ->
                script.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return script
    }

    fun applyEnvironment(env: MutableMap<String, String>) {
        if (!isInstalled()) return
        ensureRuntimeDirs()
        env["PREFIX"] = prefixDir.absolutePath
        env["HOME"] = context.filesDir.absolutePath
        env["TMPDIR"] = tmpDir.absolutePath
        val existingPath = env["PATH"].orEmpty()
        env["PATH"] = if (existingPath.isNotBlank()) {
            "${binDir.absolutePath}:$existingPath"
        } else {
            "${binDir.absolutePath}:/system/bin:/system/xbin"
        }
        val existingLd = env["LD_LIBRARY_PATH"].orEmpty()
        env["LD_LIBRARY_PATH"] = if (existingLd.isNotBlank()) {
            "${libDir.absolutePath}:$existingLd"
        } else {
            libDir.absolutePath
        }
        env["TERM"] = "xterm-256color"
        env["LANG"] = "en_US.UTF-8"
    }

    /**
     * Extracts a Termux-format bootstrap-aarch64.zip into filesDir/usr and replays SYMLINKS.txt.
     */
    fun installFromZip(zipFile: File, onProgress: (String) -> Unit = {}): Result<Unit> = runCatching {
        onProgress("Preparing ${prefixDir.absolutePath}...")
        if (prefixDir.exists()) {
            prefixDir.deleteRecursively()
        }
        prefixDir.mkdirs()

        val symlinks = mutableListOf<Pair<String, String>>()
        val buffer = ByteArray(16 * 1024)
        var count = 0

        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name.trimStart('/')
                if (name == "SYMLINKS.txt") {
                    val text = zis.readBytes().toString(Charsets.UTF_8)
                    text.lineSequence()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && it.contains('←') }
                        .forEach { line ->
                            val idx = line.indexOf('←')
                            val target = line.substring(0, idx)
                            val linkPath = line.substring(idx + 1)
                            symlinks.add(target to linkPath)
                        }
                } else if (name.isNotEmpty()) {
                    val outFile = File(prefixDir, name)
                    if (!outFile.canonicalPath.startsWith(prefixDir.canonicalPath)) {
                        throw SecurityException("Zip path traversal detected: $name")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val read = zis.read(buffer)
                                if (read <= 0) break
                                fos.write(buffer, 0, read)
                            }
                        }
                        if (name.startsWith("bin/") ||
                            name.startsWith("libexec/") ||
                            name.startsWith("lib/apt/methods/") ||
                            name.endsWith(".so")
                        ) {
                            outFile.setExecutable(true, false)
                        }
                    }
                }
                count++
                if (count % 250 == 0) {
                    onProgress("Extracted $count files...")
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        onProgress("Linking ${symlinks.size} symlinks...")
        for ((target, relLink) in symlinks) {
            val linkFile = File(prefixDir, relLink)
            linkFile.parentFile?.mkdirs()
            if (linkFile.exists()) linkFile.delete()
            Os.symlink(target, linkFile.absolutePath)
        }
        ensureRuntimeDirs()
        onProgress("Bootstrap ready.")
    }

    /**
     * Ensures runtime directories expected by apt and dpkg exist under $PREFIX.
     */
    private fun ensureRuntimeDirs() {
        homeDir.mkdirs()
        tmpDir.mkdirs()
        File(prefixDir, "etc/apt/apt.conf.d").mkdirs()
        File(prefixDir, "etc/apt/preferences.d").mkdirs()
        File(prefixDir, "var/log/apt").mkdirs()
        File(prefixDir, "var/cache/apt/archives/partial").mkdirs()
        File(prefixDir, "var/lib/apt/lists/partial").mkdirs()
        File(prefixDir, "var/lib/dpkg/updates").mkdirs()
        File(prefixDir, "var/lib/dpkg/info").mkdirs()
        ensurePkgShim()
    }

    /**
     * Installs a POSIX sh `pkg` shim that delegates directly to `apt` against Kwuo's
     * configured apt repo, bypassing Termux's mirror-group scan ($PREFIX/etc/termux/mirrors/).
     * Re-applied if a termux-tools upgrade overwrites bin/pkg.
     */
    private fun ensurePkgShim() {
        val pkgFile = File(binDir, "pkg")
        if (!binDir.exists()) return
        val hasMarker = pkgFile.exists() && runCatching {
            pkgFile.bufferedReader().use { it.readLine()?.contains("kwuo-pkg-shim") == true || it.readLine()?.contains("kwuo-pkg-shim") == true }
        }.getOrDefault(false)
        if (hasMarker) return

        val backup = File(binDir, "pkg.termux")
        if (pkgFile.exists() && !backup.exists()) {
            pkgFile.renameTo(backup)
        }
        pkgFile.writeText(PKG_SHIM, Charsets.UTF_8)
        pkgFile.setExecutable(true, false)
    }

    /**
     * Downloads bootstrap-aarch64.zip from a URL (default: GitHub Release) and installs it.
     */
    fun downloadAndInstallFromUrl(
        url: String = DEFAULT_BOOTSTRAP_URL,
        onProgress: (String) -> Unit = {},
    ): Result<Unit> = runCatching {
        val tempZip = File(context.cacheDir, "bootstrap-download.zip")
        try {
            onProgress("Connecting to release...")
            var currentUrl = url
            var conn: java.net.HttpURLConnection? = null
            var redirects = 0
            while (true) {
                if (redirects >= 5) error("Too many redirects downloading bootstrap")
                val parsedUrl = java.net.URL(currentUrl)
                if (!parsedUrl.protocol.equals("https", ignoreCase = true)) {
                    error("Refusing non-HTTPS bootstrap URL")
                }
                conn = (parsedUrl.openConnection() as java.net.HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                }
                val code = conn.responseCode
                if (code in 301..308) {
                    val location = conn.getHeaderField("Location") ?: error("Redirect missing Location")
                    currentUrl = java.net.URL(parsedUrl, location).toString()
                    conn.disconnect()
                    redirects++
                } else {
                    if (code !in 200..299) {
                        error("HTTP $code downloading bootstrap")
                    }
                    break
                }
            }
            val activeConn = conn ?: error("Failed to open connection")
            val total = activeConn.contentLengthLong
            if (total > MAX_BOOTSTRAP_BYTES) {
                activeConn.disconnect()
                error("Bootstrap archive exceeds maximum allowed size")
            }
            activeConn.inputStream.buffered().use { input ->
                FileOutputStream(tempZip).use { output ->
                    val buf = ByteArray(16 * 1024)
                    var downloaded = 0L
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        downloaded += n
                        if (downloaded > MAX_BOOTSTRAP_BYTES) {
                            error("Bootstrap archive exceeds maximum allowed size")
                        }
                        output.write(buf, 0, n)
                        if (downloaded - lastReport >= 512 * 1024) {
                            lastReport = downloaded
                            val mb = downloaded / (1024 * 1024)
                            if (total > 0) {
                                val pct = (downloaded * 100 / total).toInt()
                                onProgress("Downloading... ${mb}MB ($pct%)")
                            } else {
                                onProgress("Downloading... ${mb}MB")
                            }
                        }
                    }
                }
            }
            activeConn.disconnect()
            installFromZip(tempZip, onProgress).getOrThrow()
        } finally {
            if (tempZip.exists()) tempZip.delete()
        }
    }

    companion object {
        const val DEFAULT_BOOTSTRAP_URL =
            "https://github.com/eamonpluto/kwuo/releases/latest/download/bootstrap-aarch64.zip"
        private const val MAX_BOOTSTRAP_BYTES = 200L * 1024 * 1024

        private val PKG_SHIM = """
            #!/data/data/dev.kwuo.app/files/usr/bin/sh
            # kwuo-pkg-shim: delegate pkg commands to apt using Kwuo's configured repo.
            set -e
            cmd="${'$'}1"
            if [ -z "${'$'}cmd" ]; then
                echo "Usage: pkg <command> [args...]"
                echo "Commands: update, upgrade, install, uninstall, reinstall, search, show, files, list-installed, list-all, clean, autoclean, autoremove"
                exit 1
            fi
            shift
            case "${'$'}cmd" in
                up|upd|update)
                    exec apt update "${'$'}@"
                    ;;
                upg|upgrade)
                    exec apt full-upgrade "${'$'}@"
                    ;;
                i|in|ins|install)
                    exec apt install "${'$'}@"
                    ;;
                un|uni|uninstall|rm|remove)
                    exec apt remove "${'$'}@"
                    ;;
                re|rei|reinstall)
                    exec apt install --reinstall "${'$'}@"
                    ;;
                se|sea|search)
                    exec apt search "${'$'}@"
                    ;;
                sh|sho|show)
                    exec apt show "${'$'}@"
                    ;;
                fi|fil|files)
                    exec dpkg -L "${'$'}@"
                    ;;
                list-i|list-installed)
                    exec apt list --installed "${'$'}@"
                    ;;
                list-a|list-all)
                    exec apt list "${'$'}@"
                    ;;
                cl|cle|clean)
                    exec apt clean "${'$'}@"
                    ;;
                autoc|autoclean)
                    exec apt autoclean "${'$'}@"
                    ;;
                autor|autoremove)
                    exec apt autoremove "${'$'}@"
                    ;;
                *)
                    exec apt "${'$'}cmd" "${'$'}@"
                    ;;
            esac
        """.trimIndent() + "\n"
    }
}
