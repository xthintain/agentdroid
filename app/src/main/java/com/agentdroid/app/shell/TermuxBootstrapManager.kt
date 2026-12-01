package com.agentdroid.app.shell

import com.agentdroid.app.BuildConfig
import com.agentdroid.app.diag.DiagnosticLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

data class TermuxBootstrapStatus(
    val installed: Boolean = false,
    val installing: Boolean = false,
    val progress: Float = 0f,
    val stage: String = "未安装（仅系统 /system/bin/sh）",
    val arch: String = "aarch64",
    val prootReady: Boolean = false,
    val error: String? = null
)

/**
 * Downloads, unpacks, and configures official Termux Bootstrap (bootstrap-<arch>.zip)
 * inside AgentDroid's private storage ($AGENT_SPACE/termux-rootfs/usr), then mounts it
 * at /data/data/com.termux/files/usr via embedded static-talloc `libproot.so` + `libproot_loader.so`.
 * Enables full native `pkg install` / `apt` / `dpkg` without root or external Termux app.
 */
class TermuxBootstrapManager(
    private val agentSpaceRootProvider: () -> String,
    private val prootBinaryProvider: () -> File?,
    private val prootLoaderProvider: () -> File?,
    private val abiProvider: () -> String = { "arm64-v8a" },
    private val scope: CoroutineScope,
    private val onStateChanged: () -> Unit = {}
) {
    private val _status = MutableStateFlow(computeCurrentStatus())
    val status: StateFlow<TermuxBootstrapStatus> = _status.asStateFlow()

    private var installJob: Job? = null

    @Volatile
    private var seccompSupportedCache: Boolean? = null

    @Volatile
    private var runtimeConfigPrepared: Boolean = false

    /**
     * Probes whether the Android kernel supports PRoot seccomp-BPF acceleration.
     * With seccomp enabled, non-path syscalls (read/write/mmap/futex/clock_gettime) execute
     * natively in-kernel with zero ptrace traps, yielding 4x-8x speedup inside PRoot.
     */
    fun isSeccompSupported(): Boolean {
        seccompSupportedCache?.let { return it }
        val markerOk = File(agentSpaceRootProvider(), "termux-rootfs/.seccomp_ok")
        val markerNo = File(agentSpaceRootProvider(), "termux-rootfs/.seccomp_no")
        if (markerOk.exists()) {
            seccompSupportedCache = true
            return true
        }
        if (markerNo.exists()) {
            seccompSupportedCache = false
            return false
        }
        if (!isReady()) return false
        val prootBin = prootBinaryProvider() ?: return false
        val loaderBin = prootLoaderProvider() ?: return false
        val root = File(agentSpaceRootProvider()).absoluteFile
        val tmpDir = File(root, "tmp").apply { mkdirs() }
        val usr = usrDir().absoluteFile
        val ok = runCatching {
            val pb = ProcessBuilder(
                prootBin.absolutePath,
                "-b", "${usr.absolutePath}:/data/data/com.termux/files/usr",
                "/data/data/com.termux/files/usr/bin/bash",
                "--norc", "--noprofile", "-c", "echo SECCOMP_OK"
            ).redirectErrorStream(true)
            val env = pb.environment()
            env.remove("LD_PRELOAD")
            env.remove("PROOT_NO_SECCOMP")
            env["PROOT_TMP_DIR"] = tmpDir.absolutePath
            env["PROOT_LOADER"] = loaderBin.absolutePath
            env["PREFIX"] = "/data/data/com.termux/files/usr"
            env["LD_LIBRARY_PATH"] = "/data/data/com.termux/files/usr/lib"
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText()
            val finished = proc.waitFor(3, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                false
            } else {
                proc.exitValue() == 0 && out.contains("SECCOMP_OK")
            }
        }.getOrDefault(false)
        seccompSupportedCache = ok
        runCatching {
            if (ok) {
                markerNo.delete()
                markerOk.writeText("1")
            } else {
                markerOk.delete()
                markerNo.writeText("1")
            }
        }
        DiagnosticLogger.info("BOOTSTRAP", "PRoot seccomp-BPF probe", mapOf("enabled" to ok.toString()))
        return ok
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun usrDir(): File = File(agentSpaceRootProvider(), "termux-rootfs/usr")
    fun cacheDir(): File = File(agentSpaceRootProvider(), "termux-rootfs/cache").apply {
        File(this, "apt/archives/partial").mkdirs()
    }
    fun readyMarker(): File = File(agentSpaceRootProvider(), "termux-rootfs/.bootstrap_ready")

    fun termuxArch(): String = when (abiProvider()) {
        "arm64-v8a", "aarch64" -> "aarch64"
        "armeabi-v7a", "arm" -> "arm"
        "x86_64" -> "x86_64"
        "x86", "i686" -> "i686"
        else -> "aarch64"
    }

    fun isProotReady(): Boolean {
        val proot = prootBinaryProvider()
        val loader = prootLoaderProvider()
        return proot != null && proot.exists() && loader != null && loader.exists()
    }

    fun isReady(): Boolean {
        val usr = usrDir()
        return readyMarker().exists() && File(usr, "bin/bash").exists() && isProotReady()
    }

    fun defaultDownloadUrls(): List<String> {
        val arch = termuxArch()
        val official = "https://github.com/termux/termux-packages/releases/latest/download/bootstrap-$arch.zip"
        return listOf(
            official,
            "https://ghfast.top/$official",
            "https://gh-proxy.com/$official"
        )
    }

    fun refreshStatus() {
        _status.value = computeCurrentStatus()
    }

    private fun computeCurrentStatus(): TermuxBootstrapStatus {
        val arch = termuxArch()
        val prootOk = isProotReady()
        val inst = readyMarker().exists() && File(usrDir(), "bin/bash").exists()
        val stage = when {
            inst && prootOk -> "已就绪 · 支持 pkg / apt / bash ($arch)"
            inst && !prootOk -> "Bootstrap 已解压，但缺少 libproot.so"
            !prootOk -> "缺少内置 libproot.so"
            else -> "未安装（一键拉取官方 Termux Bootstrap ~31MB）"
        }
        return TermuxBootstrapStatus(
            installed = inst && prootOk,
            installing = false,
            progress = if (inst) 1f else 0f,
            stage = stage,
            arch = arch,
            prootReady = prootOk,
            error = null
        )
    }

    fun startInstall(customUrl: String? = null) {
        if (installJob?.isActive == true) return
        installJob = scope.launch(Dispatchers.IO) {
            val arch = termuxArch()
            val prootOk = isProotReady()
            if (!prootOk) {
                _status.value = TermuxBootstrapStatus(
                    installed = false,
                    installing = false,
                    progress = 0f,
                    stage = "内置 libproot.so 缺失，无法启动 proot",
                    arch = arch,
                    prootReady = false,
                    error = "Missing libproot.so or libproot_loader.so"
                )
                return@launch
            }

            val urls = buildList {
                if (!customUrl.isNullOrBlank()) add(customUrl.trim())
                addAll(defaultDownloadUrls())
            }.distinct()

            val tmpDir = File(agentSpaceRootProvider(), "tmp").apply { mkdirs() }
            val zipFile = File(tmpDir, "bootstrap-$arch.zip.tmp")

            var downloaded = false
            var lastErr: String? = null
            for ((idx, url) in urls.withIndex()) {
                val label = if (idx == 0) "官方源" else "镜像源 #$idx"
                _status.value = TermuxBootstrapStatus(
                    installed = false,
                    installing = true,
                    progress = 0.02f,
                    stage = "正在连接 $label 下载 bootstrap-$arch.zip...",
                    arch = arch,
                    prootReady = true
                )
                DiagnosticLogger.info("BOOTSTRAP", "Downloading Termux bootstrap", mapOf("url" to url))
                try {
                    downloadToFile(url, zipFile) { doneBytes, totalBytes ->
                        val ratio = if (totalBytes > 0L) (doneBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0.3f
                        val doneMb = String.format(java.util.Locale.US, "%.1f", doneBytes / (1024.0 * 1024.0))
                        val totalMb = if (totalBytes > 0L) String.format(java.util.Locale.US, "%.1f", totalBytes / (1024.0 * 1024.0)) else "?"
                        _status.value = _status.value.copy(
                            progress = 0.05f + ratio * 0.65f,
                            stage = "下载中 ($label) $doneMb / $totalMb MB"
                        )
                    }
                    downloaded = true
                    break
                } catch (e: Exception) {
                    lastErr = "${e.javaClass.simpleName}: ${e.message}"
                    DiagnosticLogger.warn("BOOTSTRAP", "Download failed from $label: $lastErr")
                    zipFile.delete()
                }
            }

            if (!downloaded) {
                _status.value = TermuxBootstrapStatus(
                    installed = false,
                    installing = false,
                    progress = 0f,
                    stage = "下载失败，可检查网络或在弹窗中填写镜像 URL",
                    arch = arch,
                    prootReady = true,
                    error = lastErr ?: "All download mirrors failed"
                )
                return@launch
            }

            try {
                _status.value = _status.value.copy(progress = 0.72f, stage = "正在解压 Termux Bootstrap 并建立符号链接...")
                installFromZip(zipFile) { frac, msg ->
                    _status.value = _status.value.copy(progress = 0.72f + frac * 0.18f, stage = msg)
                }
                zipFile.delete()
                _status.value = _status.value.copy(progress = 0.92f, stage = "正在执行 Bootstrap 二阶段初始化 (postinst)...")
                runSecondStageIfNeeded()
                _status.value = computeCurrentStatus()
                DiagnosticLogger.info("BOOTSTRAP", "Termux bootstrap installed successfully", mapOf("arch" to arch))
                onStateChanged()
            } catch (e: Exception) {
                zipFile.delete()
                val err = "${e.javaClass.simpleName}: ${e.message}"
                DiagnosticLogger.error("BOOTSTRAP", "Bootstrap unpack failed: $err")
                _status.value = TermuxBootstrapStatus(
                    installed = false,
                    installing = false,
                    progress = 0f,
                    stage = "解压初始化失败",
                    arch = arch,
                    prootReady = true,
                    error = err
                )
            }
        }
    }

    fun uninstall() {
        installJob?.cancel()
        scope.launch(Dispatchers.IO) {
            runCatching {
                File(agentSpaceRootProvider(), "termux-rootfs").deleteRecursively()
            }
            _status.value = computeCurrentStatus()
            DiagnosticLogger.info("BOOTSTRAP", "Termux bootstrap removed")
            onStateChanged()
        }
    }

    /**
     * Unpacks a Termux bootstrap-<arch>.zip into `$AGENT_SPACE/termux-rootfs/usr`,
     * sets executable bits for binaries/methods, and creates all symlinks from SYMLINKS.txt.
     */
    fun installFromZip(zipFile: File, onProgress: (Float, String) -> Unit = { _, _ -> }) {
        val rootfsDir = File(agentSpaceRootProvider(), "termux-rootfs")
        val targetUsr = File(rootfsDir, "usr")
        val stagingUsr = File(rootfsDir, "usr.staging")
        if (stagingUsr.exists()) stagingUsr.deleteRecursively()
        stagingUsr.mkdirs()

        val symlinks = mutableListOf<Pair<String, String>>()
        val canonicalStaging = stagingUsr.canonicalPath + File.separator
        val buffer = ByteArray(16384)
        var fileCount = 0

        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name
                if (name == "SYMLINKS.txt") {
                    val text = zis.readBytes().toString(Charsets.UTF_8)
                    for (line in text.lineSequence()) {
                        val parts = line.split('\u2190') // '←'
                        if (parts.size == 2) {
                            symlinks.add(parts[0].trim() to parts[1].trim())
                        }
                    }
                } else {
                    val outFile = File(stagingUsr, name)
                    val canonicalOut = outFile.canonicalPath
                    if (!canonicalOut.startsWith(canonicalStaging) && canonicalOut != stagingUsr.canonicalPath) {
                        throw SecurityException("Blocked zip-slip entry: $name")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        BufferedOutputStream(FileOutputStream(outFile)).use { bos ->
                            while (true) {
                                val n = zis.read(buffer)
                                if (n <= 0) break
                                bos.write(buffer, 0, n)
                            }
                        }
                        if (shouldBeExecutable(name)) {
                            outFile.setExecutable(true, false)
                            outFile.setReadable(true, false)
                        }
                        fileCount++
                        if (fileCount % 150 == 0) {
                            onProgress(0.5f, "已解压 $fileCount 个文件...")
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        onProgress(0.75f, "正在建立 ${symlinks.size} 个符号链接...")
        for ((target, linkRel) in symlinks) {
            val linkFile = File(stagingUsr, linkRel)
            linkFile.parentFile?.mkdirs()
            if (linkFile.exists()) linkFile.delete()
            createSymlink(target, linkFile.absolutePath)
        }

        // Ensure tmp dir, non-interactive apt defaults, DNS resolv.conf, and fast default mirror
        File(stagingUsr, "tmp").mkdirs()
        writeNonInteractiveAptConfig(stagingUsr)
        writeResolvConf()

        // Atomically swap staging -> usr
        readyMarker().delete()
        if (targetUsr.exists()) targetUsr.deleteRecursively()
        if (!stagingUsr.renameTo(targetUsr)) {
            throw IllegalStateException("Failed to move staging usr to ${targetUsr.absolutePath}")
        }
        readyMarker().writeText("arch=${termuxArch()}\nfiles=$fileCount\nsymlinks=${symlinks.size}\n")
        writeLoginShellWrapper()
        onProgress(1f, "Termux Bootstrap 初始化完成")
    }

    /**
     * Builds the ProcessBuilder command + environment to spawn a warm bash shell inside proot
     * with `/data/data/com.termux/files/usr` bound to `$AGENT_SPACE/termux-rootfs/usr`.
     */
    fun buildProotShellProcessBuilder(defaultWs: File): ProcessBuilder? {
        if (!isReady()) return null
        val prootBin = prootBinaryProvider() ?: return null
        val loaderBin = prootLoaderProvider() ?: return null
        val root = File(agentSpaceRootProvider()).absoluteFile
        val tmpDir = File(root, "tmp").apply { mkdirs() }
        val usr = usrDir().absoluteFile
        File(usr, "tmp").mkdirs()

        val resolvFile = if (runtimeConfigPrepared) resolvConfFile() else writeResolvConf()
        val cache = cacheDir().absoluteFile
        if (!runtimeConfigPrepared) {
            writeNonInteractiveAptConfig(usr)
            repairPermissionsIfNeeded(usr)
            runtimeConfigPrepared = true
        }
        val cmd = listOf(
            prootBin.absolutePath,
            "--link2symlink",
            "-w", defaultWs.absolutePath,
            "-b", "${usr.absolutePath}:/data/data/com.termux/files/usr",
            "-b", "${root.absolutePath}:/data/data/com.termux/files/home",
            "-b", "${cache.absolutePath}:/data/data/com.termux/cache",
            "-b", "${resolvFile.absolutePath}:/etc/resolv.conf",
            "/data/data/com.termux/files/usr/bin/bash",
            "--norc",
            "--noprofile"
        )
        val pb = ProcessBuilder(cmd)
        pb.directory(defaultWs)
        val env = pb.environment()
        env.remove("LD_PRELOAD")
        env["PROOT_TMP_DIR"] = tmpDir.absolutePath
        env["PROOT_LOADER"] = loaderBin.absolutePath
        if (!isSeccompSupported()) {
            env["PROOT_NO_SECCOMP"] = "1"
        } else {
            env.remove("PROOT_NO_SECCOMP")
        }
        env["PREFIX"] = "/data/data/com.termux/files/usr"
        env["HOME"] = "/data/data/com.termux/files/home"
        env["AGENT_SPACE"] = root.absolutePath
        env["TMPDIR"] = "/data/data/com.termux/files/usr/tmp"
        env["LD_LIBRARY_PATH"] = "/data/data/com.termux/files/usr/lib"
        env["SSL_CERT_FILE"] = "/data/data/com.termux/files/usr/etc/tls/cert.pem"
        env["CURL_CA_BUNDLE"] = "/data/data/com.termux/files/usr/etc/tls/cert.pem"
        env["TERMUX_APP_PACKAGE_MANAGER"] = "apt"
        env["TERMUX_MAIN_PACKAGE_FORMAT"] = "debian"
        env["DEBIAN_FRONTEND"] = "noninteractive"
        env["TERMUX_PKG_NO_MIRROR_SELECT"] = "1"
        env["TERM"] = "xterm-256color"
        env["LANG"] = "en_US.UTF-8"
        env["PWD"] = defaultWs.absolutePath
        val binDir = File(root, "bin")
        val usrBin = File(root, "usr/bin")
        env["PATH"] = "/data/data/com.termux/files/usr/bin:${binDir.absolutePath}:${usrBin.absolutePath}:/system/bin:/system/xbin"
        pb.redirectErrorStream(false)
        return pb
    }

    private fun shouldBeExecutable(entryName: String): Boolean {
        return entryName.startsWith("bin/") ||
            entryName.startsWith("libexec/") ||
            entryName.startsWith("lib/apt/") ||
            entryName.startsWith("var/lib/dpkg/info/") ||
            entryName.startsWith("etc/termux/termux-bootstrap/") ||
            entryName.startsWith("etc/profile") ||
            entryName.endsWith(".sh")
    }

    private fun createSymlink(target: String, linkPath: String) {
        // minSdk=26 natively supports java.nio.file.Files.createSymbolicLink on both Android and JVM
        val p = Paths.get(linkPath)
        Files.deleteIfExists(p)
        Files.createSymbolicLink(p, Paths.get(target))
    }

    private fun downloadToFile(url: String, dest: File, onBytes: (Long, Long) -> Unit) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "AgentDroid/${BuildConfig.VERSION_NAME}")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code} from $url")
            }
            val body = resp.body ?: throw IllegalStateException("Empty response body")
            val total = body.contentLength()
            var written = 0L
            var lastReport = 0L
            val buf = ByteArray(16384)
            body.byteStream().use { input ->
                BufferedOutputStream(FileOutputStream(dest)).use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        written += n
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 250L) {
                            lastReport = now
                            onBytes(written, total)
                        }
                    }
                    out.flush()
                }
            }
            onBytes(written, total)
        }
    }

    fun resolvConfFile(): File = File(agentSpaceRootProvider(), "termux-rootfs/etc/resolv.conf")

    fun writeResolvConf(): File {
        val f = resolvConfFile()
        f.parentFile?.mkdirs()
        if (!f.exists() || f.length() == 0L) {
            f.writeText("nameserver 223.5.5.5\nnameserver 119.29.29.29\nnameserver 8.8.8.8\nnameserver 1.1.1.1\n")
        }
        return f
    }

    fun writeNonInteractiveAptConfig(usrRoot: File = usrDir()) {
        runCatching {
            val confDir = File(usrRoot, "etc/apt/apt.conf.d").apply { mkdirs() }
            File(confDir, "99agentdroid.conf").writeText(
                """
                APT::Get::Assume-Yes "true";
                Acquire::Retries "3";
                Acquire::http::Timeout "20";
                Acquire::https::Timeout "20";
                DPkg::Options { "--force-confdef"; "--force-confold"; };
                """.trimIndent() + "\n"
            )
        }
    }

    /**
     * Switches Termux APT repository mirror immediately (tuna | ustc | official).
     */
    fun switchAptMirror(mirrorId: String): String {
        val repoUrl = when (mirrorId.lowercase()) {
            "tuna" -> "https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main"
            "ustc" -> "https://mirrors.ustc.edu.cn/termux/apt/termux-main"
            else -> "https://packages-cf.termux.dev/apt/termux-main"
        }
        val label = when (mirrorId.lowercase()) {
            "tuna" -> "清华 TUNA 镜像"
            "ustc" -> "中科大 USTC 镜像"
            else -> "Termux 官方源"
        }
        val sourcesFile = File(usrDir(), "etc/apt/sources.list")
        sourcesFile.parentFile?.mkdirs()
        sourcesFile.writeText("deb $repoUrl stable main\n")
        val mirrorRelTarget = when (mirrorId.lowercase()) {
            "tuna" -> "mirrors/chinese_mainland/mirrors.tuna.tsinghua.edu.cn"
            "ustc" -> "mirrors/chinese_mainland/mirrors.ustc.edu.cn"
            else -> "mirrors/default"
        }
        val chosen = File(usrDir(), "etc/termux/chosen_mirrors")
        chosen.parentFile?.mkdirs()
        val mirrorFile = File(usrDir(), "etc/termux/$mirrorRelTarget")
        if (mirrorFile.exists()) {
            runCatching { createSymlink(mirrorRelTarget, chosen.absolutePath) }
        }
        DiagnosticLogger.info("BOOTSTRAP", "Switched APT mirror", mapOf("mirror" to mirrorId, "url" to repoUrl))
        return "已切换为 $label ($repoUrl)"
    }

    /**
     * Generates an executable login shell wrapper (`$AGENT_SPACE/bin/agentdroid-login-shell`)
     * used by embedded Dropbear SSHD so remote SSH sessions automatically enter proot + Termux bash
     * with full `pkg`/`apt` support when Bootstrap is installed, falling back to /system/bin/sh otherwise.
     */
    fun writeLoginShellWrapper(): File {
        val root = File(agentSpaceRootProvider()).absoluteFile
        val binDir = File(root, "bin").apply { mkdirs() }
        val wrapper = File(binDir, "agentdroid-login-shell")
        val prootPath = prootBinaryProvider()?.absolutePath ?: ""
        val loaderPath = prootLoaderProvider()?.absolutePath ?: ""
        val usrPath = usrDir().absolutePath
        val resolvPath = writeResolvConf().absolutePath
        val tmpPath = File(root, "tmp").apply { mkdirs() }.absolutePath
        val readyPath = readyMarker().absolutePath

        val script = """#!/system/bin/sh
if [ -f "$readyPath" ] && [ -x "$prootPath" ] && [ -f "$loaderPath" ] && [ -x "$usrPath/bin/bash" ]; then
  unset LD_PRELOAD
  export PROOT_TMP_DIR="$tmpPath"
  export PROOT_LOADER="$loaderPath"
  if [ ! -f "${root.absolutePath}/termux-rootfs/.seccomp_ok" ]; then export PROOT_NO_SECCOMP=1; else unset PROOT_NO_SECCOMP; fi
  export PREFIX="/data/data/com.termux/files/usr"
  export HOME="/data/data/com.termux/files/home"
  export AGENT_SPACE="${root.absolutePath}"
  export TMPDIR="/data/data/com.termux/files/usr/tmp"
  export LD_LIBRARY_PATH="/data/data/com.termux/files/usr/lib"
  export SSL_CERT_FILE="/data/data/com.termux/files/usr/etc/tls/cert.pem"
  export CURL_CA_BUNDLE="/data/data/com.termux/files/usr/etc/tls/cert.pem"
  export DEBIAN_FRONTEND="noninteractive"
  export TERMUX_PKG_NO_MIRROR_SELECT=1
  export TERM="xterm-256color"
  export PATH="/data/data/com.termux/files/usr/bin:${binDir.absolutePath}:/system/bin:/system/xbin"
  export TERMUX_APP_PACKAGE_MANAGER="apt"
  export TERMUX_MAIN_PACKAGE_FORMAT="debian"
  mkdir -p "${cacheDir().absolutePath}/apt/archives/partial" 2>/dev/null
  exec "$prootPath" --link2symlink \
    -b "$usrPath:/data/data/com.termux/files/usr" \
    -b "${root.absolutePath}:/data/data/com.termux/files/home" \
    -b "${cacheDir().absolutePath}:/data/data/com.termux/cache" \
    -b "$resolvPath:/etc/resolv.conf" \
    /data/data/com.termux/files/usr/bin/bash "$@"
fi
exec /system/bin/sh "$@"
"""
        wrapper.writeText(script)
        wrapper.setExecutable(true, false)
        wrapper.setReadable(true, false)
        return wrapper
    }

    fun repairPermissionsIfNeeded(usrRoot: File = usrDir()) {
        runCatching {
            File(usrRoot, "lib/apt/apt-helper").takeIf { it.exists() }?.setExecutable(true, false)
            File(usrRoot, "lib/apt/methods").listFiles()?.forEach { it.setExecutable(true, false) }
            File(usrRoot, "etc/termux/termux-bootstrap/second-stage/termux-bootstrap-second-stage.sh")
                .takeIf { it.exists() }?.setExecutable(true, false)
        }
    }

    /**
     * Executes Termux's official second-stage bootstrap script inside proot once per rootfs
     * to finish dpkg postinst configuration (ca-certificates, dpkg db, etc.).
     */
    fun runSecondStageIfNeeded(): Boolean {
        if (!isReady()) return false
        val usr = usrDir()
        val stage2 = File(usr, "etc/termux/termux-bootstrap/second-stage/termux-bootstrap-second-stage.sh")
        val lock = File(usr, "etc/termux/termux-bootstrap/second-stage/termux-bootstrap-second-stage.sh.lock")
        if (!stage2.exists() || lock.exists()) return true
        repairPermissionsIfNeeded(usr)
        val prootBin = prootBinaryProvider() ?: return false
        val loaderBin = prootLoaderProvider() ?: return false
        val root = File(agentSpaceRootProvider()).absoluteFile
        val tmpDir = File(root, "tmp").apply { mkdirs() }
        val resolvFile = writeResolvConf()
        val cache = cacheDir().absoluteFile
        val cmd = listOf(
            prootBin.absolutePath,
            "--link2symlink",
            "-b", "${usr.absolutePath}:/data/data/com.termux/files/usr",
            "-b", "${root.absolutePath}:/data/data/com.termux/files/home",
            "-b", "${cache.absolutePath}:/data/data/com.termux/cache",
            "-b", "${resolvFile.absolutePath}:/etc/resolv.conf",
            "/data/data/com.termux/files/usr/bin/bash",
            "/data/data/com.termux/files/usr/etc/termux/termux-bootstrap/second-stage/termux-bootstrap-second-stage.sh"
        )
        return runCatching {
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            val env = pb.environment()
            env.remove("LD_PRELOAD")
            env["PROOT_TMP_DIR"] = tmpDir.absolutePath
            env["PROOT_LOADER"] = loaderBin.absolutePath
            env["PROOT_NO_SECCOMP"] = "1"
            env["PREFIX"] = "/data/data/com.termux/files/usr"
            env["HOME"] = "/data/data/com.termux/files/home"
            env["TMPDIR"] = "/data/data/com.termux/files/usr/tmp"
            env["LD_LIBRARY_PATH"] = "/data/data/com.termux/files/usr/lib"
            env["PATH"] = "/data/data/com.termux/files/usr/bin:/system/bin"
            env["TERMUX_APP_PACKAGE_MANAGER"] = "apt"
            env["DEBIAN_FRONTEND"] = "noninteractive"
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText().take(800)
            val rc = proc.waitFor()
            DiagnosticLogger.info("BOOTSTRAP", "Second-stage finished", mapOf("exit" to rc.toString(), "out" to out.take(240)))
            rc == 0
        }.getOrDefault(false)
    }
}
