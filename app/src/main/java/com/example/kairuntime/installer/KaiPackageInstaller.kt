package com.example.kairuntime.installer

import android.content.Context
import android.net.Uri
import com.example.kairuntime.database.AppDatabase
import com.example.kairuntime.database.InstalledKaiApp
import com.example.kairuntime.compat.LegacyViewportDetector
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.ServerSocket
import java.util.UUID

class KaiPackageInstaller(private val context: Context) {
    fun install(uri: Uri): InstalledKaiApp {
        val id = UUID.randomUUID().toString()
        val appsRoot = File(context.filesDir, "apps").apply { mkdirs() }
        val staging = File(appsRoot, ".staging-$id")
        check(staging.mkdir()) { "Could not create installation directory" }

        try {
            val extractionBudget = PackageArchive.ExtractionBudget()
            context.contentResolver.openInputStream(uri)?.use { input ->
                PackageArchive.extract(input, staging, extractionBudget)
            } ?: error("The selected package could not be opened")

            PackageArchive.flattenSingleTopLevelDirectory(staging)
            val wrappedApplication = PackageArchive.normalizeWrappedApplication(staging, extractionBudget)
            PackageArchive.flattenSingleTopLevelDirectory(staging)
            val sourceManifest = PackageArchive.findManifest(staging)
                ?: error("Package must contain manifest.webapp, manifest.webmanifest, or manifest.json")
            val manifest = JSONObject(sourceManifest.readText(Charsets.UTF_8))
            val isPwaManifest = sourceManifest.name != MANIFEST_NAME
            val name = manifest.optString("name").ifBlank { manifest.optString("short_name") }.trim()
            require(name.isNotEmpty()) { "Manifest name is required" }

            val rawLaunchPath = if (isPwaManifest) {
                manifest.optString("start_url", "/index.html").substringBefore('?').substringBefore('#')
            } else {
                manifest.optString("launch_path", "/index.html")
            }
            val launchPath = PackageSafety.normalizeManifestPath(rawLaunchPath)
            require(File(staging, launchPath).isFile) { "launch/start path does not point to a file: $launchPath" }
            val iconPath = selectIcon(manifest)?.let(PackageSafety::normalizeManifestPath)?.takeIf {
                File(staging, it).isFile
            }
            val permissions = manifest.optJSONObject("permissions") ?: JSONObject()

            // The compatibility runtime and legacy applications always expect this canonical path.
            // Normalize every manifest, including an existing manifest.webapp, so runtime-specific
            // compatibility flags are deterministic and survive installation.
            val runtimeOptions = manifest.optJSONObject("kai_runtime")?.let { JSONObject(it.toString()) } ?: JSONObject()
            if (wrappedApplication && !runtimeOptions.has("package_format")) {
                runtimeOptions.put("package_format", "wrapped_application_zip")
            }
            if (!runtimeOptions.has("legacy_hls_load_level") && detectLegacyHlsLoadLevelUsage(staging)) {
                runtimeOptions.put("legacy_hls_load_level", true)
            }
            if (!runtimeOptions.has("viewport_profile")) {
                val adaptive = isPwaManifest || permissions.has("browser")
                runtimeOptions.put("viewport_profile", if (adaptive) "adaptive" else "legacy")
            }
            val legacyProfile = runtimeOptions.optString("viewport_profile").equals("legacy", ignoreCase = true)
            if (legacyProfile && (!runtimeOptions.has("viewport_width") || !runtimeOptions.has("viewport_height"))) {
                val viewport = LegacyViewportDetector.detect(staging, manifest.optString("orientation"))
                runtimeOptions.put("viewport_width", viewport.width)
                runtimeOptions.put("viewport_height", viewport.height)
                runtimeOptions.put("viewport_orientation", if (viewport.isLandscape) "landscape" else "portrait")
                runtimeOptions.put("viewport_detection", viewport.source)
            }
            if (!runtimeOptions.has("input_profile")) {
                runtimeOptions.put("input_profile", if (legacyProfile && detectKeypadUsage(staging)) "keypad" else "auto")
            }
            val canonicalManifest = File(staging, MANIFEST_NAME)
            val normalized = JSONObject(manifest.toString())
                .put("name", name)
                .put("launch_path", "/$launchPath")
                .put("kai_runtime", runtimeOptions)
            canonicalManifest.writeText(normalized.toString(), Charsets.UTF_8)

            val installation = File(appsRoot, id)
            check(staging.renameTo(installation)) { "Could not finalize installation" }
            val app = InstalledKaiApp(
                id = id,
                name = name,
                version = manifest.optString("version").takeIf { it.isNotBlank() },
                launchPath = launchPath,
                manifestPath = File(installation, MANIFEST_NAME).absolutePath,
                iconPath = iconPath?.let { File(installation, it).absolutePath },
                installationPath = installation.absolutePath,
                appType = if (isPwaManifest) "pwa" else manifest.optString("type", "packaged").ifBlank { "packaged" },
                permissionsJson = permissions.toString(),
                port = allocatePort(),
            )
            try {
                AppDatabase(context).use { it.insert(app) }
            } catch (error: Throwable) {
                installation.deleteRecursively()
                throw error
            }
            return app
        } catch (error: Throwable) {
            staging.deleteRecursively()
            throw error
        }
    }

    private fun selectIcon(manifest: JSONObject): String? {
        val icons = manifest.opt("icons") ?: return null
        return when (icons) {
            is JSONObject -> icons.keys().asSequence()
                .mapNotNull { size -> size.toIntOrNull()?.let { it to icons.optString(size) } }
                .filter { it.second.isNotBlank() }
                .maxByOrNull { it.first }
                ?.second
            is JSONArray -> (0 until icons.length()).asSequence()
                .mapNotNull { icons.optJSONObject(it) }
                .mapNotNull { icon ->
                    val src = icon.optString("src").takeIf(String::isNotBlank) ?: return@mapNotNull null
                    val largest = Regex("(\\d+)x(\\d+)").findAll(icon.optString("sizes"))
                        .mapNotNull { match -> match.groupValues.getOrNull(1)?.toIntOrNull() }
                        .maxOrNull() ?: 0
                    largest to src
                }
                .maxByOrNull { it.first }
                ?.second
            else -> null
        }
    }


    private fun detectLegacyHlsLoadLevelUsage(root: File): Boolean {
        var inspectedFiles = 0
        return root.walkTopDown().any { file ->
            if (!file.isFile || inspectedFiles >= MAX_COMPAT_SCAN_FILES) return@any false
            val extension = file.extension.lowercase()
            if (extension !in COMPAT_SCAN_EXTENSIONS || file.length() > MAX_COMPAT_SCAN_FILE_BYTES) return@any false
            inspectedFiles++
            runCatching {
                LEGACY_HLS_CALL_REGEX.containsMatchIn(file.readText(Charsets.UTF_8))
            }.getOrDefault(false)
        }
    }

    private fun detectKeypadUsage(root: File): Boolean {
        var inspectedFiles = 0
        return root.walkTopDown().any { file ->
            if (!file.isFile || inspectedFiles >= MAX_COMPAT_SCAN_FILES) return@any false
            val extension = file.extension.lowercase()
            if (extension !in COMPAT_SCAN_EXTENSIONS || file.length() > MAX_COMPAT_SCAN_FILE_BYTES) return@any false
            inspectedFiles++
            runCatching { KEYPAD_USAGE_REGEX.containsMatchIn(file.readText(Charsets.UTF_8)) }.getOrDefault(false)
        }
    }

    private fun allocatePort(): Int {
        val usedPorts = AppDatabase(context).use { database -> database.getAll().mapTo(mutableSetOf()) { it.port } }
        repeat(64) {
            val candidate = ServerSocket(0).use { it.localPort }
            if (candidate !in usedPorts) return candidate
        }
        error("Could not allocate a unique localhost port")
    }

    companion object {
        const val MANIFEST_NAME = PackageArchive.MANIFEST_NAME
        private const val MAX_COMPAT_SCAN_FILES = 128
        private const val MAX_COMPAT_SCAN_FILE_BYTES = 2L * 1024 * 1024
        private val COMPAT_SCAN_EXTENSIONS = setOf("js", "mjs", "html", "htm")
        private val LEGACY_HLS_CALL_REGEX = Regex("\\.loadLevel\\s*\\(")
        private val KEYPAD_USAGE_REGEX = Regex(
            "(?:addEventListener\\s*\\(\\s*[\"']key(?:down|up|press)|onkey(?:down|up|press)|keyCode|SoftLeft|SoftRight|Arrow(?:Up|Down|Left|Right)|Backspace|EndCall)",
            RegexOption.IGNORE_CASE,
        )
    }
}
