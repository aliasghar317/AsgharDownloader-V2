package com.asghar.downloader.utils

/** The existing single-line Downloads strip; real diagnostics must be visible first. */
object DownloadStatusText {
    fun forRow(raw: String?): String {
        val lines = raw.orEmpty().lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
        val youtube = lines.any { it.contains("youtube", true) }
        val detailLines = mutableListOf<String>()
        val actionLines = mutableListOf<String>()
        val titleLines = mutableListOf<String>()
        var section = ""
        for (line in lines) {
            when {
                line.startsWith("Details:", true) -> { section = "details"; detailLines += line.substringAfter(':').trim() }
                line.startsWith("Action:", true) -> { section = "action"; actionLines += line.substringAfter(':').trim() }
                section == "details" -> detailLines += line
                section == "action" -> actionLines += line
                else -> titleLines += line
            }
        }
        val detail = cleanYoutubeAdvice(detailLines.filter { it.isNotBlank() }.joinToString(" "), youtube)
        val rawAction = actionLines.filter { it.isNotBlank() }.joinToString(" ")
        // Older tasks can retain yt-dlp's cookie command or a cropped expiry clause.
        // Keep the useful action but never show that advice on existing or new failed rows.
        val action = cleanYoutubeAdvice(rawAction.replace(Regex("""(?i)(?:[;.]\s*)?(?:this\s+)?does not(?: by itself)? mean your cookies expired\.?"""), ""), youtube)
            .trim().takeUnless { it.equals("No additional error details were provided.", true) }.orEmpty()
        val title = cleanYoutubeAdvice(titleLines.joinToString(" "), youtube)
        if (detail.isBlank()) {
            return listOf(title, action.takeIf { it.isNotBlank() }?.let { "Action: $it" }.orEmpty())
                .filter { it.isNotBlank() }.joinToString(" • ")
        }
        if (detail.equals("No additional error details were provided.", true)) {
            return listOf(title, action.takeIf { it.isNotBlank() }?.let { "Action: $it" }.orEmpty())
                .filter { it.isNotBlank() }.ifEmpty { listOf(detail) }.joinToString(" • ")
        }
        return listOf(detail, action.takeIf { it.isNotBlank() }?.let { "Action: $it" }.orEmpty())
            .filter { it.isNotBlank() }.joinToString(" • ")
    }
}
