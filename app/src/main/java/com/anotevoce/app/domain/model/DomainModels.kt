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

data class DraftCheckpoint(
    val draftId: String,
    val sessionId: String,
    val targetNoteId: String?,
    val isNewNote: Boolean,
    val title: String,
    val content: String,
    val folderId: String?,
    val paperTone: PaperTone,
    val paperPattern: PaperPattern,
    val fontSize: FontSize,
    val isPinned: Boolean,
    val initialFolderId: String?,
    val fallbackSourceFolderId: String?,
    val initialPaperTone: PaperTone,
    val initialPaperPattern: PaperPattern,
    val initialFontSize: FontSize,
    val baseNoteUpdatedAt: Long?,
    val noteCreatedAt: Long,
    val checkpointRevision: Long,
    val createdAt: Long,
    val updatedAt: Long
) {
    val displayTitle: String
        get() = title.trim().ifEmpty {
            content.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(120) ?: "Rascunho sem título"
        }

    val displaySnippet: String
        get() = if (title.isNotBlank()) {
            content.trimStart().take(240).ifEmpty { "Sem conteúdo adicional" }
        } else {
            content.lineSequence().drop(1).firstOrNull { it.isNotBlank() }?.trim()?.take(240)
                ?: "Sem conteúdo adicional"
        }

    val isEffectivelyEmpty: Boolean
        get() = title.isBlank() && content.isBlank()
}

enum class DraftRecoveryConflict {
    NONE,
    ORIGINAL_MODIFIED_EXTERNALLY,
    TARGET_NOTE_IDENTITY_MISMATCH,
    ORIGINAL_TRASHED,
    ORIGINAL_DELETED
}

enum class DraftFolderConflict {
    NONE,
    FOLDER_MISSING,
    FOLDER_REPLACED
}

data class RecoverableDraftItem(
    val checkpoint: DraftCheckpoint,
    val conflict: DraftRecoveryConflict,
    val resolvedFolderId: String?,
    val folderMissingFallback: Boolean,
    val folderDisplayName: String?,
    val originalNoteUpdatedAt: Long?,
    val folderConflict: DraftFolderConflict = if (folderMissingFallback) DraftFolderConflict.FOLDER_MISSING else DraftFolderConflict.NONE,
    val isPreRestoreDraft: Boolean = false,
    val siblingDraftsCountForTarget: Int = 1
) {
    val requiresCopyRecovery: Boolean
        get() = conflict == DraftRecoveryConflict.ORIGINAL_DELETED ||
            conflict == DraftRecoveryConflict.ORIGINAL_TRASHED ||
            conflict == DraftRecoveryConflict.TARGET_NOTE_IDENTITY_MISMATCH ||
            (checkpoint.isNewNote && conflict == DraftRecoveryConflict.ORIGINAL_MODIFIED_EXTERNALLY)
}

