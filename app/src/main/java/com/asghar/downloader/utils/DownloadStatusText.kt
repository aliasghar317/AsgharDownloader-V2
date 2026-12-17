package com.asghar.downloader.utils

/** The existing single-line Downloads strip; real diagnostics must be visible first. */
object DownloadStatusText {
    fun forRow(raw: String?): String {
        val lines = raw.orEmpty().lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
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
        val detail = detailLines.filter { it.isNotBlank() }.joinToString(" ")
        val rawAction = actionLines.filter { it.isNotBlank() }.joinToString(" ")
        // Older tasks can retain a cropped, misleading negative cookie phrase. Keep the
        // useful action but never show that clause on existing or new failed rows.
        val action = rawAction.replace(Regex("""(?i)(?:[;.]\s*)?(?:this\s+)?does not(?: by itself)? mean your cookies expired\.?"""), "")
            .trim().takeUnless { it.equals("No additional error details were provided.", true) }.orEmpty()
        val title = titleLines.joinToString(" ")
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
