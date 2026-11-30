package com.anotevoce.app.domain.search

import com.anotevoce.app.domain.model.Folder
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.repository.NotesRepository

/**
 * Entrada em cache para busca de notas, associada à identidade (`Note.id`),
 * data de modificação (`updatedAt`) e conteúdo/título originais para invalidação segura.
 */
data class CachedSearchNote(
    val note: Note,
    val normalizedTitle: String,
    val normalizedContent: String
)

data class NoteSearchIndex(
    val entries: List<CachedSearchNote>,
    val cacheById: Map<String, CachedSearchNote>
)

/**
 * Lógica pura e isolada de pesquisa para notas e pastas ativas.
 * Não altera os dados persistidos nem depende de componentes de UI ou banco.
 */
object AppSearch {

    const val DEFAULT_ORIGIN_FOLDER_LABEL = "Todas no meu phone"
    const val UNAVAILABLE_ORIGIN_FOLDER_LABEL = "Pasta indisponível"

    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val ITALIC_REGEX = Regex("""(?<!\*)\*([^*\n]+)\*(?!\*)""")
    private val CHECKLIST_PREFIX_REGEX = Regex("""(?m)^\s*(?:-\s*)?\[[ xX]\](?:\s+|$)""")

    /**
     * Extrai apenas o texto visível para pesquisa, removendo marcadores internos de formatação
     * usados pelo editor (negrito `**`, itálico `*`, sublinhado `<u>`, riscado `~~` e prefixos
     * de checklist `[ ] `/`[x] `), sem modificar o conteúdo armazenado da nota.
     */
    fun extractSearchableText(raw: String): String {
        if (raw.isEmpty()) return ""
        return raw
            .replace(CHECKLIST_PREFIX_REGEX, "")
            .replace("**", "")
            .replace("~~", "")
            .replace("<u>", "")
            .replace("</u>", "")
            .replace(ITALIC_REGEX, "$1")
    }

    fun tokenizeQuery(query: String): List<String> {
        val normalized = NotesRepository.normalizeText(query)
        if (normalized.isEmpty()) return emptyList()
        return normalized.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
    }

    /**
     * Constrói o índice normalizado apenas para notas ativas (`deletedAt == null`),
     * reaproveitando entradas de `previousCache` quando `updatedAt`, `title` e `content`
     * permanecem iguais e invalidando automaticamente notas alteradas ou removidas.
     */
    fun buildNoteSearchIndex(
        notes: List<Note>,
        previousCache: Map<String, CachedSearchNote> = emptyMap()
    ): NoteSearchIndex {
        val activeNotes = notes.filter { it.deletedAt == null }
        val newCache = HashMap<String, CachedSearchNote>(activeNotes.size)
        val entries = ArrayList<CachedSearchNote>(activeNotes.size)

        for (note in activeNotes) {
            val cached = previousCache[note.id]
            val entry = if (
                cached != null &&
                cached.note.updatedAt == note.updatedAt &&
                cached.note.title == note.title &&
                cached.note.content == note.content
            ) {
                if (cached.note == note) cached else cached.copy(note = note)
            } else {
                CachedSearchNote(
                    note = note,
                    normalizedTitle = NotesRepository.normalizeText(extractSearchableText(note.title)),
                    normalizedContent = NotesRepository.normalizeText(extractSearchableText(note.content))
                )
            }
            newCache[note.id] = entry
            entries.add(entry)
        }

        return NoteSearchIndex(entries = entries, cacheById = newCache)
    }

    /**
     * Pesquisa sobre um `NoteSearchIndex` já normalizado, evitando re-normalizar
     * títulos e conteúdos a cada tecla digitada.
     */
    fun searchIndexedNotes(index: NoteSearchIndex, query: String): List<Note> {
        val terms = tokenizeQuery(query)
        val matched = if (terms.isEmpty()) {
            index.entries.asSequence()
                .filter { it.note.deletedAt == null }
                .map { it.note }
        } else {
            index.entries.asSequence()
                .filter { entry ->
                    entry.note.deletedAt == null &&
                        terms.all { term ->
                            entry.normalizedTitle.contains(term) || entry.normalizedContent.contains(term)
                        }
                }
                .map { it.note }
        }
        return matched.sortedByDescending { it.updatedAt }.toList()
    }

    /**
     * Pesquisa globalmente todas as notas ativas (`deletedAt == null`), ignorando caixa,
     * acentuação e delimitadores de formatação, exigindo todos os termos informados
     * (inclusive fora de ordem, dentro de palavras ou distribuídos entre título e conteúdo),
     * ordenando exclusivamente por `updatedAt` decrescente (sem priorizar `isPinned`).
     */
    fun searchActiveNotes(notes: List<Note>, query: String): List<Note> {
        return searchIndexedNotes(buildNoteSearchIndex(notes), query)
    }

    /**
     * Pesquisa pastas ativas (`deletedAt == null`), ignorando caixa e acentuação,
     * aceitando correspondência parcial e múltiplos termos não contíguos, aproveitando
     * `Folder.normalizedName` quando disponível e preservando a ordenação alfabética
     * já estabelecida pelo aplicativo.
     */
    fun searchActiveFolders(folders: List<Folder>, query: String): List<Folder> {
        val terms = tokenizeQuery(query)
        val activeFolders = folders.asSequence().filter { it.deletedAt == null }
        if (terms.isEmpty()) {
            return activeFolders.toList()
        }
        return activeFolders.filter { folder ->
            val searchableName = if (folder.normalizedName.isNotBlank()) {
                folder.normalizedName
            } else {
                NotesRepository.normalizeText(folder.name)
            }
            terms.all { term -> searchableName.contains(term) }
        }.toList()
    }

    /**
     * Resolve o rótulo seguro da pasta de origem da nota:
     * - Sem pasta (`folderId == null`) -> "Todas no meu phone"
     * - Pasta personalizada ativa -> nome da pasta
     * - Pasta indisponível/ausente -> "Pasta indisponível"
     */
    fun resolveOriginFolderName(
        folderId: String?,
        activeFoldersById: Map<String, Folder>
    ): String {
        if (folderId == null) return DEFAULT_ORIGIN_FOLDER_LABEL
        return activeFoldersById[folderId]?.name ?: UNAVAILABLE_ORIGIN_FOLDER_LABEL
    }

    /**
     * Garante que apenas IDs atualmente visíveis na lista filtrada permaneçam acionáveis
     * em operações de seleção múltipla.
     */
    fun filterVisibleSelection(selectedIds: Collection<String>, visibleNotes: List<Note>): List<String> {
        if (selectedIds.isEmpty()) return emptyList()
        val visibleIds = visibleNotes.mapTo(HashSet(visibleNotes.size)) { it.id }
        return selectedIds.filter { it in visibleIds }
    }
}
