package com.anotevoce.app.domain.model

data class Folder(
    val id: String,
    val name: String,
    val normalizedName: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?
)

data class Note(
    val id: String,
    val folderId: String?,
    val title: String,
    val content: String,
    val paperTone: PaperTone,
    val paperPattern: PaperPattern,
    val fontSize: FontSize,
    val isPinned: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
    val deletedWithFolder: Boolean
) {
    val displayTitle: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val raw = title.trim().ifEmpty {
            content.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(120) ?: "Nota sem título"
        }
        cleanMarkdown(raw)
    }

    val displaySnippet: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val raw = if (title.isNotBlank()) {
            content.trimStart().take(320)
        } else {
            content.lineSequence().drop(1).firstOrNull { it.isNotBlank() }?.trim()?.take(320)
                ?: "Sem conteúdo adicional"
        }
        cleanMarkdown(raw)
    }

    companion object {
        private val ITALIC_REGEX = Regex("""(?<!\*)\*([^*]+)\*(?!\*)""")

        private fun cleanMarkdown(text: String): String {
            if (text.isEmpty()) return ""
            return text
                .replace("**", "")
                .replace("~~", "")
                .replace("<u>", "")
                .replace("</u>", "")
                .replace(ITALIC_REGEX, "$1")
                .replace("[ ] ", "☐ ")
                .replace("[x] ", "☑ ")
                .replace("- [ ] ", "☐ ")
                .replace("- [x] ", "☑ ")
                .trim()
        }
    }
}
