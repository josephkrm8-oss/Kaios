package com.example.kairuntime.compat

import java.io.File

/** Detects the intended fixed CSS viewport of older KaiOS/Firefox OS applications. */
object LegacyViewportDetector {
    data class Spec(
        val width: Int,
        val height: Int,
        val source: String,
    ) {
        val isLandscape: Boolean get() = width > height
    }

    fun detect(root: File, manifestOrientation: String?): Spec {
        val orientation = manifestOrientation.orEmpty().lowercase()
        if ("landscape" in orientation) return LANDSCAPE.copy(source = "manifest-orientation")
        if ("portrait" in orientation) return PORTRAIT.copy(source = "manifest-orientation")

        var inspectedFiles = 0
        var bestLandscapeScore = 0
        var bestPortraitScore = 0
        root.walkTopDown().forEach { file ->
            if (!file.isFile || inspectedFiles >= MAX_SCAN_FILES) return@forEach
            if (file.extension.lowercase() !in SCAN_EXTENSIONS || file.length() > MAX_SCAN_FILE_BYTES) return@forEach
            inspectedFiles++
            val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return@forEach

            CANVAS_TAG_REGEX.findAll(text).forEach { match ->
                val attributes = match.groupValues[1]
                val width = WIDTH_ATTRIBUTE_REGEX.find(attributes)?.groupValues?.getOrNull(1)?.toIntOrNull()
                val height = HEIGHT_ATTRIBUTE_REGEX.find(attributes)?.groupValues?.getOrNull(1)?.toIntOrNull()
                scoreDimensions(width, height, strong = true)?.let { (landscape, score) ->
                    if (landscape) bestLandscapeScore = maxOf(bestLandscapeScore, score)
                    else bestPortraitScore = maxOf(bestPortraitScore, score)
                }
            }

            DIMENSION_PAIR_REGEXES.forEach { regex ->
                regex.findAll(text).forEach { match ->
                    val width = match.groupValues.getOrNull(1)?.toIntOrNull()
                    val height = match.groupValues.getOrNull(2)?.toIntOrNull()
                    scoreDimensions(width, height, strong = false)?.let { (landscape, score) ->
                        if (landscape) bestLandscapeScore = maxOf(bestLandscapeScore, score)
                        else bestPortraitScore = maxOf(bestPortraitScore, score)
                    }
                }
            }

            if (LANDSCAPE_HINT_REGEX.containsMatchIn(text)) bestLandscapeScore = maxOf(bestLandscapeScore, 4)
            if (PORTRAIT_HINT_REGEX.containsMatchIn(text)) bestPortraitScore = maxOf(bestPortraitScore, 4)
        }

        return if (bestLandscapeScore > bestPortraitScore && bestLandscapeScore >= 3) {
            LANDSCAPE.copy(source = "canvas-content")
        } else {
            PORTRAIT.copy(source = if (bestPortraitScore >= 3) "canvas-content" else "default")
        }
    }

    private fun scoreDimensions(width: Int?, height: Int?, strong: Boolean): Pair<Boolean, Int>? {
        if (width == null || height == null || width < 120 || height < 120) return null
        if (width > 2048 || height > 2048) return null
        val ratio = width.toFloat() / height.toFloat()
        val score = if (strong) 5 else 3
        return when {
            ratio >= 1.15f -> true to score
            ratio <= 0.87f -> false to score
            else -> null
        }
    }

    private val PORTRAIT = Spec(240, 320, "default")
    private val LANDSCAPE = Spec(320, 240, "default")
    private const val MAX_SCAN_FILES = 160
    private const val MAX_SCAN_FILE_BYTES = 3L * 1024 * 1024
    private val SCAN_EXTENSIONS = setOf("html", "htm", "js", "mjs", "css")
    private val CANVAS_TAG_REGEX = Regex("<canvas\\b([^>]*)>", RegexOption.IGNORE_CASE)
    private val WIDTH_ATTRIBUTE_REGEX = Regex("\\bwidth\\s*=\\s*[\\\"']?(\\d{2,4})", RegexOption.IGNORE_CASE)
    private val HEIGHT_ATTRIBUTE_REGEX = Regex("\\bheight\\s*=\\s*[\\\"']?(\\d{2,4})", RegexOption.IGNORE_CASE)
    private val DIMENSION_PAIR_REGEXES = listOf(
        Regex("""(?:canvas|renderer|surface|game)[\w$]*\.width\s*=\s*(\d{2,4})[\s\S]{0,180}?(?:canvas|renderer|surface|game)?[\w$]*\.height\s*=\s*(\d{2,4})""", RegexOption.IGNORE_CASE),
        Regex("""(?:canvas|renderer|surface|game)[\w$]*\.setAttribute\s*\(\s*["']width["']\s*,\s*(\d{2,4})[\s\S]{0,220}?setAttribute\s*\(\s*["']height["']\s*,\s*(\d{2,4})""", RegexOption.IGNORE_CASE),
        Regex("""(?:canvas|#game|\.game|#screen|\.screen|renderer)[^{]{0,80}\{[^}]{0,180}?\bwidth\s*:\s*(\d{2,4})(?:px)?[^}]{0,120}?\bheight\s*:\s*(\d{2,4})(?:px)?""", RegexOption.IGNORE_CASE),
    )
    private val LANDSCAPE_HINT_REGEX = Regex("(?:landscape-primary|landscape-secondary|orientation\\s*[:=]\\s*[\\\"']?landscape|320\\s*[x×]\\s*240)", RegexOption.IGNORE_CASE)
    private val PORTRAIT_HINT_REGEX = Regex("(?:portrait-primary|portrait-secondary|orientation\\s*[:=]\\s*[\\\"']?portrait|240\\s*[x×]\\s*320)", RegexOption.IGNORE_CASE)
}
