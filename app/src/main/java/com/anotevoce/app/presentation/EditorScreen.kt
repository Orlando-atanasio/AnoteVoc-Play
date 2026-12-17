package com.anotevoce.app.presentation

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.anotevoce.app.AnoteVoceApp
import com.anotevoce.app.R
import com.anotevoce.app.domain.model.*
import com.anotevoce.app.presentation.editor.CloseFlushResult
import com.anotevoce.app.presentation.editor.EditorPersistenceStatus
import com.anotevoce.app.presentation.editor.EditorSessionState
import com.anotevoce.app.presentation.editor.NoteEditorViewModel
import com.anotevoce.app.presentation.theme.*
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID

// Transformação visual em tempo real para Markdown com OffsetMapping real (oculta delimitadores sem quebrar cursor)
@Immutable
class MarkdownVisualTransformation : VisualTransformation {
    private data class StyledSpan(
        val fullStart: Int,
        val fullEnd: Int,
        val contentStart: Int,
        val contentEnd: Int,
        val style: SpanStyle
    )

    companion object {
        val SHARED: MarkdownVisualTransformation = MarkdownVisualTransformation()

        private val BOLD_REGEX = Regex("""\*\*([^*\n]+)\*\*""")
        private val ITALIC_REGEX = Regex("""(?<!\*)\*([^*\n]+)\*(?!\*)""")
        private val UNDERLINE_REGEX = Regex("""<u>([^<\n]+)</u>""")
        private val STRIKETHROUGH_REGEX = Regex("""~~([^~\n]+)~~""")

        private val BOLD_STYLE = SpanStyle(fontWeight = FontWeight.Bold)
        private val ITALIC_STYLE = SpanStyle(fontStyle = FontStyle.Italic)
        private val UNDERLINE_STYLE = SpanStyle(textDecoration = TextDecoration.Underline)
        private val STRIKETHROUGH_STYLE = SpanStyle(textDecoration = TextDecoration.LineThrough)
    }

    override fun equals(other: Any?): Boolean = other is MarkdownVisualTransformation

    override fun hashCode(): Int = javaClass.hashCode()

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.isEmpty()) return TransformedText(text, OffsetMapping.Identity)

        val hasAsterisk = raw.indexOf('*') >= 0
        val hasUnderlineCandidate = raw.contains("<u>")
        val hasStrikeCandidate = raw.contains("~~")
        if (!hasAsterisk && !hasUnderlineCandidate && !hasStrikeCandidate) {
            return TransformedText(text, OffsetMapping.Identity)
        }

        val candidates = mutableListOf<StyledSpan>()

        if (hasAsterisk) {
            if (raw.contains("**")) {
                BOLD_REGEX.findAll(raw).forEach { m ->
                    candidates.add(StyledSpan(m.range.first, m.range.last + 1, m.range.first + 2, m.range.last - 1, BOLD_STYLE))
                }
            }
            ITALIC_REGEX.findAll(raw).forEach { m ->
                candidates.add(StyledSpan(m.range.first, m.range.last + 1, m.range.first + 1, m.range.last, ITALIC_STYLE))
            }
        }
        if (hasUnderlineCandidate) {
            UNDERLINE_REGEX.findAll(raw).forEach { m ->
                candidates.add(StyledSpan(m.range.first, m.range.last + 1, m.range.first + 3, m.range.last - 3, UNDERLINE_STYLE))
            }
        }
        if (hasStrikeCandidate) {
            STRIKETHROUGH_REGEX.findAll(raw).forEach { m ->
                candidates.add(StyledSpan(m.range.first, m.range.last + 1, m.range.first + 2, m.range.last - 1, STRIKETHROUGH_STYLE))
            }
        }

        // Seleciona spans sem sobreposição
        val sorted = candidates.sortedBy { it.fullStart }
        val activeSpans = mutableListOf<StyledSpan>()
        var lastEnd = 0
        for (span in sorted) {
            if (span.fullStart >= lastEnd) {
                activeSpans.add(span)
                lastEnd = span.fullEnd
            }
        }

        if (activeSpans.isEmpty()) {
            return TransformedText(text, OffsetMapping.Identity)
        }

        val isDelimiter = BooleanArray(raw.length)
        for (span in activeSpans) {
            for (i in span.fullStart until span.contentStart) isDelimiter[i] = true
            for (i in span.contentEnd until span.fullEnd) isDelimiter[i] = true
        }

        val origToTrans = IntArray(raw.length + 1)
        val outBuilder = StringBuilder(raw.length)
        var outIndex = 0
        for (i in raw.indices) {
            origToTrans[i] = outIndex
            if (!isDelimiter[i]) {
                outBuilder.append(raw[i])
                outIndex++
            }
        }
        origToTrans[raw.length] = outIndex

        val transformedStr = outBuilder.toString()
        val transToOrig = IntArray(transformedStr.length + 1)
        var origCursor = 0
        for (j in transformedStr.indices) {
            while (origCursor < raw.length && isDelimiter[origCursor]) {
                origCursor++
            }
            transToOrig[j] = origCursor
            origCursor++
        }
        transToOrig[transformedStr.length] = raw.length

        val annotated = AnnotatedString.Builder(transformedStr).apply {
            for (span in activeSpans) {
                val tStart = origToTrans[span.contentStart]
                val tEnd = origToTrans[span.contentEnd]
                if (tStart < tEnd) {
                    addStyle(span.style, tStart, tEnd)
                }
            }
        }.toAnnotatedString()

        val mapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int =
                origToTrans[offset.coerceIn(0, raw.length)]

            override fun transformedToOriginal(offset: Int): Int =
                transToOrig[offset.coerceIn(0, transformedStr.length)]
        }

        return TransformedText(annotated, mapping)
    }
}

@Immutable
data class TaskItem(
    val id: String = UUID.randomUUID().toString(),
    val text: String = "",
    val isDone: Boolean = false
)

internal fun serializeChecklistContent(textAboveRaw: String, items: List<TaskItem>): String {
    val checkStr = items.joinToString("\n") { item ->
        if (item.isDone) "[x] ${item.text}" else "[ ] ${item.text}"
    }
    val textAbove = textAboveRaw.trimEnd()
    return if (textAbove.isNotBlank()) {
        "$textAbove\n\n$checkStr"
    } else {
        checkStr
    }
}

internal data class EditorEditableSnapshot(
    val title: String,
    val plainText: String,
    val isChecklistMode: Boolean,
    val checklistItems: List<TaskItem>,
    val paperTone: PaperTone,
    val paperPattern: PaperPattern,
    val fontSize: FontSize,
    val isPinned: Boolean,
    val folderId: String?
) {
    fun isEffectivelyEmpty(): Boolean =
        title.isBlank() &&
            plainText.isBlank() &&
            (!isChecklistMode || checklistItems.all { it.text.isBlank() })

    fun toPersistedContent(): String =
        if (isChecklistMode) serializeChecklistContent(plainText, checklistItems) else plainText
}

internal class PersistedContentCache {
    private var cachedIsChecklistMode: Boolean? = null
    private var cachedPlainText: String? = null
    private var cachedChecklistItems: List<TaskItem>? = null
    private var cachedContent: String = ""

    fun resolve(
        snapshot: EditorEditableSnapshot,
        serializer: (EditorEditableSnapshot) -> String = { it.toPersistedContent() }
    ): String {
        if (cachedIsChecklistMode == snapshot.isChecklistMode &&
            cachedPlainText == snapshot.plainText &&
            cachedChecklistItems == snapshot.checklistItems
        ) {
            return cachedContent
        }
        val computed = serializer(snapshot)
        cachedIsChecklistMode = snapshot.isChecklistMode
        cachedPlainText = snapshot.plainText
        cachedChecklistItems = snapshot.checklistItems
        cachedContent = computed
        return computed
    }
}

@Composable
internal fun EditorPersistenceStatusText(
    sessionStateFlow: StateFlow<EditorSessionState>,
    mutedTextColor: Color
) {
    val status by remember(sessionStateFlow) {
        sessionStateFlow
            .map { it.status }
            .distinctUntilChanged()
    }.collectAsState(initial = sessionStateFlow.value.status)
    val statusLabel: String
    val statusColor: Color
    when (status) {
        is EditorPersistenceStatus.Pending,
        is EditorPersistenceStatus.Saving,
        is EditorPersistenceStatus.Closing -> {
            statusLabel = "Salvando..."
            statusColor = mutedTextColor
        }
        is EditorPersistenceStatus.Error -> {
            statusLabel = "Erro ao salvar"
            statusColor = MaterialTheme.colorScheme.error
        }
        is EditorPersistenceStatus.Trashed -> {
            statusLabel = "Movida para apagados"
            statusColor = mutedTextColor
        }
        is EditorPersistenceStatus.Idle,
        is EditorPersistenceStatus.Saved -> {
            statusLabel = "Salvo"
            statusColor = mutedTextColor
        }
    }
    Text(
        text = statusLabel,
        fontSize = 11.sp,
        color = statusColor
    )
}

internal const val DOTTED_PAPER_STEP_DP = 28f
internal const val DOTTED_PAPER_START_X_DP = 20f
internal const val DOTTED_PAPER_START_Y_DP = 130f
internal const val DOTTED_PAPER_MIN_Y_DP = 60f
internal const val DOTTED_PAPER_DOT_RADIUS_PX = 2.2f

internal class DottedPaperGridCache private constructor(
    val widthPx: Float,
    val heightPx: Float,
    val density: Float,
    val stepPx: Float,
    val minYPx: Float,
    val baseStartYPx: Float,
    val columns: Int,
    val maxRows: Int,
    val lastStaticRowYPx: Float,
    val points: FloatArray
) {
    fun countVisibleFloats(scrollOffsetPx: Float): Int {
        if (columns == 0 || maxRows == 0) return 0
        val clampedOffset = if (scrollOffsetPx < 0f) 0f else scrollOffsetPx
        val visibleRows = if (lastStaticRowYPx - clampedOffset >= heightPx) {
            maxRows - 1
        } else {
            maxRows
        }
        return visibleRows.coerceAtLeast(0) * columns * 2
    }

    companion object {
        fun build(widthPx: Float, heightPx: Float, density: Float): DottedPaperGridCache {
            val stepPx = DOTTED_PAPER_STEP_DP * density
            val startXPx = DOTTED_PAPER_START_X_DP * density
            val baseStartYPx = DOTTED_PAPER_START_Y_DP * density
            val minYPx = DOTTED_PAPER_MIN_Y_DP * density

            if (widthPx <= 0f || heightPx <= 0f || stepPx <= 0f) {
                return DottedPaperGridCache(
                    widthPx = widthPx,
                    heightPx = heightPx,
                    density = density,
                    stepPx = stepPx,
                    minYPx = minYPx,
                    baseStartYPx = baseStartYPx,
                    columns = 0,
                    maxRows = 0,
                    lastStaticRowYPx = 0f,
                    points = FloatArray(0)
                )
            }

            var cols = 0
            var xProbe = startXPx
            while (xProbe < widthPx) {
                cols++
                xProbe += stepPx
            }

            var rows = 0
            var yProbe = baseStartYPx
            var lastY = 0f
            while (yProbe - stepPx < heightPx) {
                if (yProbe >= minYPx) {
                    rows++
                    lastY = yProbe
                }
                yProbe += stepPx
            }

            if (cols == 0 || rows == 0) {
                return DottedPaperGridCache(
                    widthPx = widthPx,
                    heightPx = heightPx,
                    density = density,
                    stepPx = stepPx,
                    minYPx = minYPx,
                    baseStartYPx = baseStartYPx,
                    columns = cols,
                    maxRows = rows,
                    lastStaticRowYPx = lastY,
                    points = FloatArray(0)
                )
            }

            val points = FloatArray(rows * cols * 2)
            var idx = 0
            var y = baseStartYPx
            for (r in 0 until rows) {
                while (y < minYPx) {
                    y += stepPx
                }
                var x = startXPx
                for (c in 0 until cols) {
                    points[idx++] = x
                    points[idx++] = y
                    x += stepPx
                }
                y += stepPx
            }

            return DottedPaperGridCache(
                widthPx = widthPx,
                heightPx = heightPx,
                density = density,
                stepPx = stepPx,
                minYPx = minYPx,
                baseStartYPx = baseStartYPx,
                columns = cols,
                maxRows = rows,
                lastStaticRowYPx = lastY,
                points = points
            )
        }
    }
}

@Composable
internal fun DottedPaperBackground(
    linePatternColor: Color,
    scrollState: ScrollState,
    modifier: Modifier = Modifier,
    onCacheBuilt: (() -> Unit)? = null,
    onDrawBatch: ((floatCount: Int, offsetPx: Float) -> Unit)? = null
) {
    val paint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = DOTTED_PAPER_DOT_RADIUS_PX * 2f
            strokeCap = android.graphics.Paint.Cap.ROUND
        }
    }
    val currentColor by rememberUpdatedState(linePatternColor)
    val currentOnCacheBuilt by rememberUpdatedState(onCacheBuilt)
    val currentOnDrawBatch by rememberUpdatedState(onDrawBatch)

    Spacer(
        modifier = modifier.drawWithCache {
            val grid = DottedPaperGridCache.build(
                widthPx = size.width,
                heightPx = size.height,
                density = density
            )
            currentOnCacheBuilt?.invoke()
            onDrawBehind {
                val stepPx = grid.stepPx
                if (stepPx <= 0f || grid.points.isEmpty()) return@onDrawBehind
                val offset = scrollState.value.toFloat() % stepPx
                val floatCount = grid.countVisibleFloats(offset)
                if (floatCount <= 0) return@onDrawBehind

                val targetArgb = currentColor.toArgb()
                if (paint.color != targetArgb) {
                    paint.color = targetArgb
                }
                currentOnDrawBatch?.invoke(floatCount, offset)
                translate(left = 0f, top = -offset) {
                    drawContext.canvas.nativeCanvas.drawPoints(
                        grid.points,
                        0,
                        floatCount,
                        paint
                    )
                }
            }
        }
    )
}

@Immutable
internal data class ChecklistPartition(
    val pending: List<TaskItem>,
    val done: List<TaskItem>,
    val indexById: Map<String, Int>
)

internal fun partitionChecklistItems(items: List<TaskItem>): ChecklistPartition {
    if (items.isEmpty()) {
        return ChecklistPartition(emptyList(), emptyList(), emptyMap())
    }
    val pending = ArrayList<TaskItem>(items.size)
    val done = ArrayList<TaskItem>()
    val indexById = HashMap<String, Int>(items.size * 2)
    for (i in items.indices) {
        val item = items[i]
        indexById[item.id] = i
        if (item.isDone) {
            done.add(item)
        } else {
            pending.add(item)
        }
    }
    return ChecklistPartition(pending = pending, done = done, indexById = indexById)
}

internal fun resolveChecklistItemIndex(
    items: List<TaskItem>,
    id: String,
    hintIndex: Int = -1
): Int {
    if (hintIndex in items.indices && items[hintIndex].id == id) {
        return hintIndex
    }
    return items.indexOfFirst { it.id == id }
}

@Stable
internal class ChecklistActions(
    private val checklistItems: MutableList<TaskItem>,
    private val indexByIdProvider: () -> Map<String, Int>,
    private val onRequestFocus: (String) -> Unit,
    private val onConsumeFocus: (String) -> Unit,
    private val onChecklistEmptied: () -> Unit
) {
    private fun resolveIndex(id: String): Int =
        resolveChecklistItemIndex(checklistItems, id, indexByIdProvider()[id] ?: -1)

    fun toggleDone(id: String, markDone: Boolean) {
        val index = resolveIndex(id)
        if (index == -1) return
        val current = checklistItems[index]
        if (markDone && current.text.isBlank()) return
        if (current.isDone != markDone) {
            checklistItems[index] = current.copy(isDone = markDone)
        }
    }

    fun updateText(id: String, newText: String) {
        val index = resolveIndex(id)
        if (index == -1) return
        val current = checklistItems[index]
        if (newText.contains('\n')) {
            val parts = newText.split('\n')
            if (parts.size > 2 || (parts.size == 2 && parts[1].isNotEmpty())) {
                // Colagem de múltiplas linhas
                val nonEmpty = parts.filter { it.isNotBlank() }
                if (nonEmpty.isNotEmpty()) {
                    checklistItems[index] = current.copy(text = nonEmpty.first())
                    val extra = nonEmpty.drop(1)
                    if (extra.isNotEmpty()) {
                        val addedItems = extra.map { TaskItem(text = it) }
                        checklistItems.addAll(index + 1, addedItems)
                        onRequestFocus(addedItems.last().id)
                    }
                }
            } else {
                val clean = parts.firstOrNull() ?: ""
                checklistItems[index] = current.copy(text = clean)
                // Só cria nova linha se tiver texto — sem texto, não passa para baixo
                if (clean.isNotBlank()) {
                    val nextItem = TaskItem()
                    checklistItems.add(index + 1, nextItem)
                    onRequestFocus(nextItem.id)
                }
            }
        } else if (current.text != newText) {
            checklistItems[index] = current.copy(text = newText)
        }
    }

    fun removeItem(id: String) {
        val index = resolveIndex(id)
        if (index == -1) return
        checklistItems.removeAt(index)
        if (checklistItems.isEmpty()) {
            onChecklistEmptied()
        }
    }

    fun consumePendingFocus(id: String) {
        onConsumeFocus(id)
    }
}

@Composable
internal fun PendingChecklistItemRow(
    item: TaskItem,
    shouldRequestFocus: Boolean,
    actions: ChecklistActions,
    textStyle: TextStyle,
    cursorBrush: SolidColor,
    textColor: Color,
    mutedTextColor: Color,
    visualTransformation: VisualTransformation,
    onComposed: ((String) -> Unit)? = null
) {
    if (onComposed != null) {
        SideEffect { onComposed(item.id) }
    }
    val focusRequester = remember(item.id) { FocusRequester() }
    if (shouldRequestFocus) {
        LaunchedEffect(item.id) {
            focusRequester.requestFocus()
            actions.consumePendingFocus(item.id)
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Quadradinho clicável para marcar como concluído (ignora item vazio)
        IconButton(
            onClick = { actions.toggleDone(item.id, markDone = true) },
            modifier = Modifier.size(28.dp)
        ) {
            Icon(
                Icons.Filled.CheckBoxOutlineBlank,
                contentDescription = "Concluir",
                tint = textColor,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        BasicTextField(
            value = item.text,
            onValueChange = { newText -> actions.updateText(item.id, newText) },
            textStyle = textStyle,
            visualTransformation = visualTransformation,
            cursorBrush = cursorBrush,
            modifier = Modifier
                .weight(1f)
                .focusRequester(focusRequester)
            // Sem decorationBox: sem placeholder, só cursor piscando
        )
        IconButton(
            onClick = { actions.removeItem(item.id) },
            modifier = Modifier.size(24.dp)
        ) {
            Text("×", fontSize = 18.sp, color = mutedTextColor)
        }
    }
}

@Composable
internal fun DoneChecklistItemRow(
    item: TaskItem,
    actions: ChecklistActions,
    doneTextStyle: TextStyle,
    mutedTextColor: Color,
    onComposed: ((String) -> Unit)? = null
) {
    if (onComposed != null) {
        SideEffect { onComposed(item.id) }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = { actions.toggleDone(item.id, markDone = false) },
            modifier = Modifier.size(28.dp)
        ) {
            Icon(
                Icons.Default.CheckBox,
                contentDescription = "Reabrir",
                tint = GreenBrand,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = item.text,
            style = doneTextStyle,
            modifier = Modifier.weight(1f)
        )
        IconButton(
            onClick = { actions.removeItem(item.id) },
            modifier = Modifier.size(24.dp)
        ) {
            Text("×", fontSize = 18.sp, color = mutedTextColor)
        }
    }
}

internal fun shouldCollectFoldersInEditor(
    availableFolders: List<Folder>?,
    hasCreatedFolderInEditor: Boolean,
    noteFolderId: String?
): Boolean = availableFolders == null ||
    hasCreatedFolderInEditor ||
    (noteFolderId != null && availableFolders.none { it.id == noteFolderId })

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    app: AnoteVoceApp,
    noteId: String?,
    initialFolderId: String?,
    initialTitle: String = "",
    initialContent: String = "",
    initialPaperTone: PaperTone = PaperTone.MINIMALIST_PRO,
    recoveryDraftId: String? = null,
    recoveryAsCopy: Boolean = false,
    availableFolders: List<Folder>? = null,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()

    val sessionNonce = rememberSaveable { UUID.randomUUID().toString() }
    val editorViewModel: NoteEditorViewModel = viewModel(
        factory = remember(app) {
            NoteEditorViewModel.factory(app.notesRepository, app.persistenceScope)
        }
    )

    var noteLoaded by remember { mutableStateOf(false) }

    var title by remember { mutableStateOf(initialTitle) }
    var contentValue by remember {
        mutableStateOf(TextFieldValue(initialContent, TextRange(initialContent.length)))
    }
    var noteFolderId by remember { mutableStateOf(initialFolderId) }
    var paperTone by remember(sessionNonce) { mutableStateOf(initialPaperTone) }
    var paperPattern by remember { mutableStateOf(PaperPattern.LINHAS) }
    var fontSize by remember { mutableStateOf(FontSize.NORMAL) }
    var isPinned by remember { mutableStateOf(false) }
    var createdAt by remember { mutableLongStateOf(System.currentTimeMillis()) }

    var showMenu by remember { mutableStateOf(false) }
    var showPaperSheet by remember { mutableStateOf(false) }
    var isExiting by remember { mutableStateOf(false) }
    var closeErrorRetried by remember { mutableStateOf(false) }

    var showMoveFolderDialog by remember { mutableStateOf(false) }
    var showCreateFolderDialogInEditor by remember { mutableStateOf(false) }
    var newFolderNameInEditor by remember { mutableStateOf("") }

    var hasCreatedFolderInEditor by remember { mutableStateOf(false) }
    val shouldCollectFoldersInEditor = shouldCollectFoldersInEditor(
        availableFolders = availableFolders,
        hasCreatedFolderInEditor = hasCreatedFolderInEditor,
        noteFolderId = noteFolderId
    )
    val activeFoldersFlowInEditor = remember(app) { app.notesRepository.getActiveFolders() }
    val collectedFoldersInEditor by produceState(
        initialValue = availableFolders ?: emptyList(),
        key1 = shouldCollectFoldersInEditor,
        key2 = activeFoldersFlowInEditor
    ) {
        if (shouldCollectFoldersInEditor) {
            activeFoldersFlowInEditor.collect { value = it }
        }
    }
    val folders = if (shouldCollectFoldersInEditor) {
        collectedFoldersInEditor
    } else {
        availableFolders ?: emptyList()
    }

    // Checklist interativo
    val checklistItems = remember { mutableStateListOf<TaskItem>() }
    var isChecklistMode by remember { mutableStateOf(false) }
    var pendingFocusItemId by remember { mutableStateOf<String?>(null) }
    val scrollState = rememberScrollState()
    val markdownVisualTransformation = remember { MarkdownVisualTransformation.SHARED }

    // Formatação pendente quando o usuário clica B/I/U/S sem texto selecionado
    var pendingBold by remember { mutableStateOf(false) }
    var pendingItalic by remember { mutableStateOf(false) }
    var pendingUnderline by remember { mutableStateOf(false) }
    var pendingStrike by remember { mutableStateOf(false) }

    fun parseChecklist(content: String): Boolean {
        val lines = content.lines()
        val isList = lines.any { it.startsWith("[ ] ") || it.startsWith("[x] ") || it.startsWith("- [ ] ") || it.startsWith("- [x] ") }
        if (isList) {
            checklistItems.clear()
            val textLines = mutableListOf<String>()
            var foundFirstChecklist = false
            lines.forEach { line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("[x] ") || trimmed.startsWith("- [x] ")) {
                    foundFirstChecklist = true
                    val t = trimmed.removePrefix("- [x] ").removePrefix("[x] ")
                    checklistItems.add(TaskItem(text = t, isDone = true))
                } else if (trimmed.startsWith("[ ] ") || trimmed.startsWith("- [ ] ")) {
                    foundFirstChecklist = true
                    val t = trimmed.removePrefix("- [ ] ").removePrefix("[ ] ")
                    checklistItems.add(TaskItem(text = t, isDone = false))
                } else {
                    if (!foundFirstChecklist) {
                        textLines.add(line)
                    } else if (line.isNotBlank()) {
                        checklistItems.add(TaskItem(text = trimmed, isDone = false))
                    }
                }
            }
            val textAbove = textLines.joinToString("\n").trimEnd()
            contentValue = TextFieldValue(textAbove, TextRange(textAbove.length))
            if (checklistItems.isEmpty()) {
                checklistItems.add(TaskItem())
            }
            return true
        }
        return false
    }

    fun serializeChecklist(): String = serializeChecklistContent(contentValue.text, checklistItems)

    // Pilhas para Undo / Redo
    val undoStack = remember { mutableStateListOf<TextFieldValue>() }
    val redoStack = remember { mutableStateListOf<TextFieldValue>() }

    // Apenas o texto bruto (ignora mudanças exclusivas de cursor/seleção no snapshotFlow)
    val plainContentText by remember { derivedStateOf { contentValue.text } }

    fun captureEditableSnapshot(plainText: String = contentValue.text): EditorEditableSnapshot =
        EditorEditableSnapshot(
            title = title,
            plainText = plainText,
            isChecklistMode = isChecklistMode,
            checklistItems = if (isChecklistMode) checklistItems.toList() else emptyList(),
            paperTone = paperTone,
            paperPattern = paperPattern,
            fontSize = fontSize,
            isPinned = isPinned,
            folderId = noteFolderId
        )

    fun isNoteEffectivelyEmpty(): Boolean =
        title.isBlank() &&
            contentValue.text.isBlank() &&
            (!isChecklistMode || checklistItems.all { it.text.isBlank() })

    val persistedContentCache = remember { PersistedContentCache() }

    fun currentSerializedContent(): String =
        persistedContentCache.resolve(captureEditableSnapshot())

    var baselineSnapshot by remember { mutableStateOf<EditorEditableSnapshot?>(null) }

    fun notifySessionChanged(
        immediate: Boolean = false,
        snapshot: EditorEditableSnapshot = captureEditableSnapshot()
    ) {
        if (!noteLoaded) return
        baselineSnapshot = snapshot
        closeErrorRetried = false
        editorViewModel.onDraftChanged(
            sessionNonce = sessionNonce,
            title = snapshot.title,
            content = persistedContentCache.resolve(snapshot),
            folderId = snapshot.folderId,
            paperTone = snapshot.paperTone,
            paperPattern = snapshot.paperPattern,
            fontSize = snapshot.fontSize,
            isPinned = snapshot.isPinned,
            createdAt = createdAt,
            isEffectivelyEmpty = snapshot.isEffectivelyEmpty(),
            immediate = immediate
        )
    }

    // Inicia ou reconecta sessão isolada e carrega nota existente ou rascunho recuperado se houver
    LaunchedEffect(sessionNonce) {
        val hasInitialSharedContent = initialTitle.isNotBlank() || initialContent.isNotBlank()
        editorViewModel.ensureSession(
            sessionNonce = sessionNonce,
            requestedNoteId = noteId,
            initialFolderId = initialFolderId,
            initialHasUnsavedContent = recoveryDraftId != null || (noteId == null && hasInitialSharedContent),
            recoveryDraftId = recoveryDraftId,
            recoveryAsCopy = recoveryAsCopy
        ) { existing ->
            if (existing != null) {
                title = existing.title
                contentValue = TextFieldValue(existing.content, TextRange(existing.content.length))
                noteFolderId = existing.folderId
                paperTone = existing.paperTone
                paperPattern = existing.paperPattern
                fontSize = existing.fontSize
                isPinned = existing.isPinned
                createdAt = existing.createdAt
                isChecklistMode = parseChecklist(existing.content)
                baselineSnapshot = captureEditableSnapshot()
            } else {
                if (initialContent.isNotBlank()) {
                    isChecklistMode = parseChecklist(initialContent)
                }
                baselineSnapshot = if (hasInitialSharedContent) null else captureEditableSnapshot()
            }
            noteLoaded = true
        }
    }

    DisposableEffect(sessionNonce) {
        onDispose {
            val isChangingConfigs = (context as? android.app.Activity)?.isChangingConfigurations == true
            if (!isChangingConfigs) {
                editorViewModel.onEditorDisposed(sessionNonce)
            }
        }
    }

    // Coordenação de autosave fora da composição, observando somente estados editáveis persistíveis
    LaunchedEffect(sessionNonce, noteLoaded) {
        if (!noteLoaded) return@LaunchedEffect
        snapshotFlow {
            captureEditableSnapshot(plainText = plainContentText)
        }.collect { currentSnapshot ->
            if (currentSnapshot != baselineSnapshot) {
                notifySessionChanged(immediate = false, snapshot = currentSnapshot)
            }
        }
    }

    fun handleClose() {
        if (isExiting) return
        isExiting = true
        val currentContent = currentSerializedContent()
        editorViewModel.closeSession(
            sessionNonce = sessionNonce,
            title = title,
            content = currentContent,
            folderId = noteFolderId,
            paperTone = paperTone,
            paperPattern = paperPattern,
            fontSize = fontSize,
            isPinned = isPinned,
            createdAt = createdAt,
            isEffectivelyEmpty = isNoteEffectivelyEmpty()
        ) { result ->
            when (result) {
                is CloseFlushResult.Success -> onClose()
                is CloseFlushResult.Failed -> {
                    isExiting = false
                    if (closeErrorRetried) {
                        onClose()
                    } else {
                        closeErrorRetried = true
                        Toast.makeText(
                            context,
                            "Erro ao salvar nota: ${result.message}. Toque em voltar novamente para sair.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    BackHandler {
        handleClose()
    }

    fun shareNote() {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            val textToShare = buildString {
                if (title.isNotBlank()) append(title).append("\n\n")
                if (isChecklistMode) append(serializeChecklist()) else append(contentValue.text)
            }
            putExtra(Intent.EXTRA_SUBJECT, title.ifBlank { "Nota AnoteVocê" })
            putExtra(Intent.EXTRA_TEXT, textToShare)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Compartilhar nota"))
    }

    fun pushUndo(current: TextFieldValue) {
        if (undoStack.size > 30) undoStack.removeAt(0)
        undoStack.add(current)
        redoStack.clear()
    }

    fun applyWrapFormatting(prefix: String, suffix: String) {
        val sel = contentValue.selection
        val text = contentValue.text
        pushUndo(contentValue)

        if (sel.collapsed) {
            // Sem seleção: alterna estado pendente para aplicar ao próximo caractere digitado (sem mostrar asteriscos/tags vazios)
            when (prefix) {
                "**" -> pendingBold = !pendingBold
                "*" -> pendingItalic = !pendingItalic
                "<u>" -> pendingUnderline = !pendingUnderline
                "~~" -> pendingStrike = !pendingStrike
            }
        } else {
            val selected = text.substring(sel.min, sel.max)
            val hasOuter = sel.min >= prefix.length &&
                sel.max + suffix.length <= text.length &&
                text.substring(sel.min - prefix.length, sel.min) == prefix &&
                text.substring(sel.max, sel.max + suffix.length) == suffix

            if (hasOuter) {
                val newText = text.substring(0, sel.min - prefix.length) + selected + text.substring(sel.max + suffix.length)
                val newStart = sel.min - prefix.length
                contentValue = TextFieldValue(newText, TextRange(newStart, newStart + selected.length))
            } else if (selected.startsWith(prefix) && selected.endsWith(suffix) && selected.length >= prefix.length + suffix.length) {
                val unwrapped = selected.removePrefix(prefix).removeSuffix(suffix)
                val newText = text.substring(0, sel.min) + unwrapped + text.substring(sel.max)
                contentValue = TextFieldValue(newText, TextRange(sel.min, sel.min + unwrapped.length))
            } else {
                val newText = text.substring(0, sel.min) + prefix + selected + suffix + text.substring(sel.max)
                val newCursor = sel.min + prefix.length + selected.length + suffix.length
                contentValue = TextFieldValue(newText, TextRange(newCursor, newCursor))
            }
        }
    }

    fun insertPrefixOnLine(prefix: String) {
        pushUndo(contentValue)
        val sel = contentValue.selection
        val text = contentValue.text
        val lineStart = text.lastIndexOf('\n', sel.start - 1).let { if (it == -1) 0 else it + 1 }
        val lineEnd = text.indexOf('\n', lineStart).let { if (it == -1) text.length else it }
        val lineText = text.substring(lineStart, lineEnd)

        val existingNum = Regex("""^\d+\.\s+""").find(lineText)
        val existingBullet = lineText.startsWith("• ")

        if (prefix == "• " && existingBullet) {
            val newText = text.substring(0, lineStart) + text.substring(lineStart + 2)
            val newCursor = (sel.start - 2).coerceAtLeast(lineStart)
            contentValue = TextFieldValue(newText, TextRange(newCursor))
        } else if (prefix == "1. " && existingNum != null) {
            val len = existingNum.value.length
            val newText = text.substring(0, lineStart) + text.substring(lineStart + len)
            val newCursor = (sel.start - len).coerceAtLeast(lineStart)
            contentValue = TextFieldValue(newText, TextRange(newCursor))
        } else {
            val newText = text.substring(0, lineStart) + prefix + text.substring(lineStart)
            val newCursor = sel.start + prefix.length
            contentValue = TextFieldValue(newText, TextRange(newCursor))
        }
    }

    val isDarkPaper = paperTone == PaperTone.ELEGANCE_NOIR || paperTone == PaperTone.TECH_DARK
    val parentIsDarkTheme = LocalIsDarkTheme.current
    val currentParentIsDarkTheme by rememberUpdatedState(parentIsDarkTheme)
    val editorView = LocalView.current
    if (!editorView.isInEditMode) {
        val activity = editorView.context.findComponentActivity()
        DisposableEffect(activity, isDarkPaper, parentIsDarkTheme) {
            activity?.applyEdgeToEdgeSystemBars(isDarkPaper)
            onDispose {}
        }
        DisposableEffect(activity) {
            onDispose {
                activity?.applyEdgeToEdgeSystemBars(currentParentIsDarkTheme)
            }
        }
    }
    val textColor = if (isDarkPaper) Color(0xFFF1EEE7) else Color(0xFF292B27)
    val mutedTextColor = if (isDarkPaper) Color(0xFF9E9C96) else Color(0xFF7D7B72)
    // Linhas e pontilhados visíveis com contraste equilibrado
    val linePatternColor = if (isDarkPaper) Color(0x45FFFFFF) else Color(0x35000000)

    val solidColor: Color? = when (paperTone) {
        PaperTone.ELEGANCE_NOIR -> Color(0xFF1B1E1C)
        PaperTone.MINIMALIST_PRO -> Color(0xFFFAF8F2)
        PaperTone.TROPICAL_VIBES -> Color(0xFFE8F4EC)
        PaperTone.TECH_DARK -> Color(0xFF121417)
        PaperTone.ARCTIC_FRESH -> Color(0xFFEBF3FA)
        else -> null
    }

    val imageDrawableRes: Int? = when (paperTone) {
        PaperTone.BOTANICO_FLORAL -> R.drawable.papel_floral
        PaperTone.LUA_NUVENS -> R.drawable.papel_lua
        PaperTone.SALVIA_BOTANICA -> R.drawable.papel_salvia
        PaperTone.AREIA_TERRACOTA -> R.drawable.papel_terracota
        else -> null
    }

    val currentFolderName = remember(noteFolderId, folders) {
        if (noteFolderId == null) "Todas no meu phone"
        else folders.find { it.id == noteFolderId }?.name ?: "Pasta"
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Fundo do papel
        if (solidColor != null) {
            Box(modifier = Modifier.fillMaxSize().background(solidColor))
        } else if (imageDrawableRes != null) {
            Image(
                painter = painterResource(id = imageDrawableRes),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Pauta / Linhas ou Pontilhado nítidos que acompanham a rolagem do texto
        if (paperPattern == PaperPattern.LINHAS) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stepPx = fontSize.lineStepDp.dp.toPx()
                val offset = scrollState.value.toFloat() % stepPx
                var y = 140.dp.toPx() - offset
                while (y < size.height) {
                    if (y >= 60.dp.toPx()) {
                        drawLine(
                            color = linePatternColor,
                            start = Offset(0f, y),
                            end = Offset(size.width, y),
                            strokeWidth = 1.2f
                        )
                    }
                    y += stepPx
                }
            }
        } else if (paperPattern == PaperPattern.PONTILHADO) {
            DottedPaperBackground(
                linePatternColor = linePatternColor,
                scrollState = scrollState,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Conteúdo do Editor e Barras
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = {
                        Column(modifier = Modifier.clickable { showMoveFolderDialog = true }) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = currentFolderName,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = textColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Spacer(modifier = Modifier.width(2.dp))
                                Icon(Icons.Default.ArrowDropDown, contentDescription = null, tint = textColor, modifier = Modifier.size(16.dp))
                            }
                            EditorPersistenceStatusText(
                                sessionStateFlow = editorViewModel.sessionState,
                                mutedTextColor = mutedTextColor
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { handleClose() }) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Voltar",
                                tint = textColor
                            )
                        }
                    },
                    actions = {
                        // Desfazer (Undo) no topo
                        IconButton(
                            onClick = {
                                if (undoStack.isNotEmpty()) {
                                    val prev = undoStack.removeAt(undoStack.lastIndex)
                                    redoStack.add(contentValue)
                                    contentValue = prev
                                }
                            },
                            enabled = undoStack.isNotEmpty(),
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Undo,
                                contentDescription = "Desfazer",
                                tint = if (undoStack.isNotEmpty()) textColor else mutedTextColor.copy(alpha = 0.5f),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        // Refazer (Redo) no topo
                        IconButton(
                            onClick = {
                                if (redoStack.isNotEmpty()) {
                                    val next = redoStack.removeAt(redoStack.lastIndex)
                                    undoStack.add(contentValue)
                                    contentValue = next
                                }
                            },
                            enabled = redoStack.isNotEmpty(),
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Redo,
                                contentDescription = "Refazer",
                                tint = if (redoStack.isNotEmpty()) textColor else mutedTextColor.copy(alpha = 0.5f),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(onClick = { shareNote() }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Share, contentDescription = "Compartilhar", tint = textColor, modifier = Modifier.size(20.dp))
                        }
                        IconButton(
                            onClick = {
                                isPinned = !isPinned
                                notifySessionChanged(immediate = true)
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                if (isPinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                                contentDescription = "Fixar",
                                tint = if (isPinned) MaterialTheme.colorScheme.primary else textColor,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Box {
                            IconButton(onClick = { showMenu = true }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Default.MoreVert, contentDescription = "Mais opções", tint = textColor, modifier = Modifier.size(20.dp))
                            }
                            DropdownMenu(
                                expanded = showMenu,
                                onDismissRequest = { showMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Mover para pasta") },
                                    leadingIcon = { Icon(Icons.Outlined.Folder, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        showMoveFolderDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Compartilhar") },
                                    leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        shareNote()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (isPinned) "Desafixar nota" else "Fixar nota") },
                                    leadingIcon = { Icon(Icons.Default.PushPin, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        isPinned = !isPinned
                                        notifySessionChanged(immediate = true)
                                    }
                                )
                                if (recoveryDraftId != null) {
                                    val isNewRecoveredNote by remember(editorViewModel) {
                                        editorViewModel.sessionState
                                            .map { it.isNewNote }
                                            .distinctUntilChanged()
                                    }.collectAsState(initial = true)
                                    if (isNewRecoveredNote) {
                                        DropdownMenuItem(
                                            text = { Text("Descartar rascunho", color = MaterialTheme.colorScheme.error) },
                                            leadingIcon = { Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                            onClick = {
                                                showMenu = false
                                                if (!isExiting) {
                                                    isExiting = true
                                                    editorViewModel.discardCurrentDraft(sessionNonce) {
                                                        onClose()
                                                    }
                                                }
                                            }
                                        )
                                    }
                                }
                                DropdownMenuItem(
                                    text = { Text("Mover para apagados", color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                    onClick = {
                                        showMenu = false
                                        if (!isExiting) {
                                            isExiting = true
                                            editorViewModel.moveToTrash(sessionNonce) { result ->
                                                if (result.isSuccess) {
                                                    onClose()
                                                } else {
                                                    isExiting = false
                                                    Toast.makeText(context, "Erro ao mover para apagados", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                )
            },
            bottomBar = {
                // Barra de Formatação Sticky acima da barra de navegação e do teclado (sem dupla compensação)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            WindowInsets.navigationBars
                                .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                                .union(WindowInsets.ime)
                        ),
                    color = if (isDarkPaper) Color(0xFF242825) else Color(0xFFFFFFFF),
                    shadowElevation = 8.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        // Negrito
                        IconButton(onClick = { applyWrapFormatting("**", "**") }, modifier = Modifier.size(34.dp)) {
                            Text("B", fontWeight = FontWeight.Bold, fontSize = 19.sp, color = if (pendingBold) MaterialTheme.colorScheme.primary else textColor)
                        }

                        // Itálico
                        IconButton(onClick = { applyWrapFormatting("*", "*") }, modifier = Modifier.size(34.dp)) {
                            Text("I", fontStyle = FontStyle.Italic, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, color = if (pendingItalic) MaterialTheme.colorScheme.primary else textColor)
                        }

                        // Sublinhado
                        IconButton(onClick = { applyWrapFormatting("<u>", "</u>") }, modifier = Modifier.size(34.dp)) {
                            Text("U", textDecoration = TextDecoration.Underline, fontWeight = FontWeight.Bold, fontSize = 19.sp, color = if (pendingUnderline) MaterialTheme.colorScheme.primary else textColor)
                        }

                        // Tracejado / Riscado
                        IconButton(onClick = { applyWrapFormatting("~~", "~~") }, modifier = Modifier.size(34.dp)) {
                            Text("S", textDecoration = TextDecoration.LineThrough, fontWeight = FontWeight.Bold, fontSize = 19.sp, color = if (pendingStrike) MaterialTheme.colorScheme.primary else textColor)
                        }

                        // Bullet list
                        IconButton(onClick = { insertPrefixOnLine("• ") }, modifier = Modifier.size(34.dp)) {
                            Text("•", fontWeight = FontWeight.Bold, fontSize = 22.sp, color = textColor)
                        }

                        // Numbered list
                        IconButton(onClick = { insertPrefixOnLine("1. ") }, modifier = Modifier.size(34.dp)) {
                            Text("1.", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = textColor)
                        }

                        // Checklist interativo
                        IconButton(
                            onClick = {
                                if (!isChecklistMode) {
                                    // Ativa o modo checklist: NÃO copia texto existente como itens.
                                    // Texto fica como texto acima, cria 1 item vazio com foco imediato.
                                    isChecklistMode = true
                                    checklistItems.clear()
                                    val firstItem = TaskItem()
                                    checklistItems.add(firstItem)
                                    pendingFocusItemId = firstItem.id
                                } else if (checklistItems.all { it.text.isBlank() }) {
                                    // Se todos os itens estiverem vazios, tocar novamente sai do modo checklist
                                    isChecklistMode = false
                                    checklistItems.clear()
                                }
                                // Se já tem itens com texto, novos itens só são criados com Enter.
                            },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.Filled.CheckBox,
                                contentDescription = "Checklist",
                                tint = if (isChecklistMode) MaterialTheme.colorScheme.primary else textColor,
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        // Seletor de Tamanho de Fonte (3 estágios: A / A+ / A++)
                        FilledTonalButton(
                            onClick = {
                                fontSize = FontSize.next(fontSize)
                                notifySessionChanged(immediate = true)
                            },
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = if (isDarkPaper) Color(0xFF333834) else Color(0xFFF0ECE4)
                            ),
                            modifier = Modifier.height(34.dp).defaultMinSize(minWidth = 36.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = fontSize.label,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textColor
                                )
                                if (fontSize.badge.isNotEmpty()) {
                                    Text(
                                        text = fontSize.badge,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }

                        // Seletor de Papel (Pill com thumbnail/cor)
                        Surface(
                            onClick = {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                showPaperSheet = true
                            },
                            shape = RoundedCornerShape(16.dp),
                            color = if (isDarkPaper) Color(0xFF333834) else Color(0xFFF0ECE4)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (imageDrawableRes != null) {
                                    Image(
                                        painter = painterResource(id = imageDrawableRes),
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clip(CircleShape)
                                            .border(1.dp, textColor.copy(alpha = 0.3f), CircleShape)
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clip(CircleShape)
                                            .background(solidColor ?: Color(0xFF78D6A3))
                                            .border(1.dp, textColor.copy(alpha = 0.3f), CircleShape)
                                    )
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(Icons.Outlined.Palette, contentDescription = "Papel", tint = textColor, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(horizontal = 20.dp)
                    .verticalScroll(scrollState)
            ) {
                Spacer(modifier = Modifier.height(12.dp))

                // Campo Título
                BasicTextField(
                    value = title,
                    onValueChange = { title = it },
                    textStyle = TextStyle(
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = textColor
                    ),
                    cursorBrush = SolidColor(textColor),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { innerTextField ->
                        if (title.isEmpty()) {
                            Text(
                                text = "Título...",
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                color = mutedTextColor.copy(alpha = 0.6f)
                            )
                        }
                        innerTextField()
                    }
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Checklist: texto normal fica ACIMA, itens de checklist ficam ABAIXO como seção separada
                if (isChecklistMode) {
                    // Texto normal acima (se houver)
                    if (contentValue.text.isNotBlank()) {
                        BasicTextField(
                            value = contentValue,
                            onValueChange = { contentValue = it },
                            textStyle = TextStyle(
                                fontSize = fontSize.spSize.sp,
                                lineHeight = (fontSize.spSize * 1.5f).sp,
                                color = textColor
                            ),
                            visualTransformation = markdownVisualTransformation,
                            cursorBrush = SolidColor(textColor),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        HorizontalDivider(color = textColor.copy(alpha = 0.12f))
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    // Modo Checklist Inteligente com particionamento único, chaves estáveis e linhas puláveis
                    val checklistPartition by remember {
                        derivedStateOf { partitionChecklistItems(checklistItems) }
                    }
                    val checklistActions = remember(checklistItems) {
                        ChecklistActions(
                            checklistItems = checklistItems,
                            indexByIdProvider = { checklistPartition.indexById },
                            onRequestFocus = { itemId -> pendingFocusItemId = itemId },
                            onConsumeFocus = { itemId ->
                                if (pendingFocusItemId == itemId) {
                                    pendingFocusItemId = null
                                }
                            },
                            onChecklistEmptied = { isChecklistMode = false }
                        )
                    }
                    val checklistItemTextStyle = remember(fontSize, textColor) {
                        TextStyle(fontSize = fontSize.spSize.sp, color = textColor)
                    }
                    val checklistDoneTextStyle = remember(fontSize, mutedTextColor) {
                        TextStyle(
                            fontSize = fontSize.spSize.sp,
                            color = mutedTextColor,
                            textDecoration = TextDecoration.LineThrough
                        )
                    }
                    val checklistCursorBrush = remember(textColor) { SolidColor(textColor) }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        // Itens Pendentes — caixa quadrada (☐), cursor piscando com foco automático, sem texto placeholder, Enter cria próximo item
                        checklistPartition.pending.forEach { item ->
                            key(item.id) {
                                PendingChecklistItemRow(
                                    item = item,
                                    shouldRequestFocus = pendingFocusItemId == item.id,
                                    actions = checklistActions,
                                    textStyle = checklistItemTextStyle,
                                    cursorBrush = checklistCursorBrush,
                                    textColor = textColor,
                                    mutedTextColor = mutedTextColor,
                                    visualTransformation = markdownVisualTransformation
                                )
                            }
                        }

                        // SEM botão "Adicionar item" — itens novos criados com Enter no último item

                        // Itens Concluídos (reordenados lá embaixo)
                        if (checklistPartition.done.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Concluídas · ${checklistPartition.done.size}",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = mutedTextColor
                            )
                            Spacer(modifier = Modifier.height(4.dp))

                            checklistPartition.done.forEach { item ->
                                key(item.id) {
                                    DoneChecklistItemRow(
                                        item = item,
                                        actions = checklistActions,
                                        doneTextStyle = checklistDoneTextStyle,
                                        mutedTextColor = mutedTextColor
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // Modo Texto Normal com Listas Inteligentes (Enter com número passa para o próximo número)
                    BasicTextField(
                        value = contentValue,
                        onValueChange = { newValue ->
                            // Detecção inteligente do Enter para listas numeradas e marcadores
                            if (newValue.text.length == contentValue.text.length + 1 &&
                                newValue.selection.start > 0 &&
                                newValue.text.getOrNull(newValue.selection.start - 1) == '\n'
                            ) {
                                val pos = newValue.selection.start
                                val textBeforeNewline = newValue.text.substring(0, pos - 1)
                                val lastLineStart = textBeforeNewline.lastIndexOf('\n').let { if (it == -1) 0 else it + 1 }
                                val prevLine = textBeforeNewline.substring(lastLineStart)

                                val numMatch = Regex("""^(\d+)\.\s*(.*)$""").find(prevLine)
                                if (numMatch != null) {
                                    val num = numMatch.groupValues[1].toIntOrNull() ?: 1
                                    val content = numMatch.groupValues[2]
                                    if (content.isNotBlank()) {
                                        val prefix = "${num + 1}. "
                                        val newText = newValue.text.substring(0, pos) + prefix + newValue.text.substring(pos)
                                        contentValue = TextFieldValue(newText, TextRange(pos + prefix.length))
                                        pushUndo(contentValue)
                                        return@BasicTextField
                                    } else {
                                        val newText = newValue.text.substring(0, lastLineStart) + newValue.text.substring(pos)
                                        contentValue = TextFieldValue(newText, TextRange(lastLineStart))
                                        pushUndo(contentValue)
                                        return@BasicTextField
                                    }
                                }

                                val bulletMatch = Regex("""^[•\-\*]\s*(.*)$""").find(prevLine)
                                if (bulletMatch != null) {
                                    val content = bulletMatch.groupValues[1]
                                    if (content.isNotBlank()) {
                                        val prefix = "• "
                                        val newText = newValue.text.substring(0, pos) + prefix + newValue.text.substring(pos)
                                        contentValue = TextFieldValue(newText, TextRange(pos + prefix.length))
                                        pushUndo(contentValue)
                                        return@BasicTextField
                                    } else {
                                        val newText = newValue.text.substring(0, lastLineStart) + newValue.text.substring(pos)
                                        contentValue = TextFieldValue(newText, TextRange(lastLineStart))
                                        pushUndo(contentValue)
                                        return@BasicTextField
                                    }
                                }
                            }

                            if (newValue.text.length > contentValue.text.length &&
                                (pendingBold || pendingItalic || pendingUnderline || pendingStrike)
                            ) {
                                val oldLen = contentValue.text.length
                                val diff = newValue.text.length - oldLen
                                val insertEnd = newValue.selection.start
                                val insertStart = (insertEnd - diff).coerceAtLeast(0)
                                if (insertStart < insertEnd && insertEnd <= newValue.text.length) {
                                    val inserted = newValue.text.substring(insertStart, insertEnd)
                                    if (inserted.isNotEmpty() && !inserted.contains('\n')) {
                                        val prefix = buildString {
                                            if (pendingBold) append("**")
                                            if (pendingItalic) append("*")
                                            if (pendingUnderline) append("<u>")
                                            if (pendingStrike) append("~~")
                                        }
                                        val suffix = buildString {
                                            if (pendingStrike) append("~~")
                                            if (pendingUnderline) append("</u>")
                                            if (pendingItalic) append("*")
                                            if (pendingBold) append("**")
                                        }
                                        pendingBold = false
                                        pendingItalic = false
                                        pendingUnderline = false
                                        pendingStrike = false
                                        val wrappedText = newValue.text.substring(0, insertStart) + prefix + inserted + suffix + newValue.text.substring(insertEnd)
                                        val newCursor = insertStart + prefix.length + inserted.length
                                        pushUndo(contentValue)
                                        contentValue = TextFieldValue(wrappedText, TextRange(newCursor))
                                        return@BasicTextField
                                    }
                                }
                            }

                            if (newValue.text != contentValue.text) {
                                pushUndo(contentValue)
                            }
                            contentValue = newValue
                        },
                        visualTransformation = markdownVisualTransformation,
                        textStyle = TextStyle(
                            fontSize = fontSize.spSize.sp,
                            lineHeight = (fontSize.spSize * 1.5f).sp,
                            color = textColor
                        ),
                        cursorBrush = SolidColor(textColor),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 350.dp),
                        decorationBox = { innerTextField ->
                            if (contentValue.text.isEmpty()) {
                                Text(
                                    text = "Comece a escrever...",
                                    fontSize = fontSize.spSize.sp,
                                    color = mutedTextColor.copy(alpha = 0.6f)
                                )
                            }
                            innerTextField()
                        }
                    )
                }

                Spacer(modifier = Modifier.height(80.dp))
            }
        }

        // Modal de Seleção de Papel
        if (showPaperSheet) {
            val paperSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { showPaperSheet = false },
                sheetState = paperSheetState,
                containerColor = if (isDarkPaper) Color(0xFF242825) else Color(0xFFFAF8F2)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "Estilo do Papel",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = textColor
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Text("9 Papéis Exclusivos", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = mutedTextColor)
                    Spacer(modifier = Modifier.height(8.dp))

                    val papers = PaperTone.entries
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        papers.chunked(3).forEach { rowPapers ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                rowPapers.forEach { p ->
                                    val isSelected = paperTone == p
                                    Card(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable {
                                                paperTone = p
                                                notifySessionChanged(immediate = true)
                                            },
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(
                                            containerColor = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else Color.Transparent
                                        ),
                                        border = if (isSelected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else androidx.compose.foundation.BorderStroke(1.dp, mutedTextColor.copy(alpha = 0.2f))
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(8.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            val previewImageRes: Int? = when (p) {
                                                PaperTone.BOTANICO_FLORAL -> R.drawable.papel_floral
                                                PaperTone.LUA_NUVENS -> R.drawable.papel_lua
                                                PaperTone.SALVIA_BOTANICA -> R.drawable.papel_salvia
                                                PaperTone.AREIA_TERRACOTA -> R.drawable.papel_terracota
                                                else -> null
                                            }
                                            val previewSolidColor: Color = when (p) {
                                                PaperTone.ELEGANCE_NOIR -> Color(0xFF1B1E1C)
                                                PaperTone.MINIMALIST_PRO -> Color(0xFFFAF8F2)
                                                PaperTone.TROPICAL_VIBES -> Color(0xFFE8F4EC)
                                                PaperTone.TECH_DARK -> Color(0xFF121417)
                                                PaperTone.ARCTIC_FRESH -> Color(0xFFEBF3FA)
                                                else -> p.accentColor
                                            }
                                            if (previewImageRes != null) {
                                                Image(
                                                    painter = painterResource(id = previewImageRes),
                                                    contentDescription = p.displayName,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier
                                                        .size(36.dp)
                                                        .clip(CircleShape)
                                                        .border(1.dp, Color.Gray.copy(alpha = 0.35f), CircleShape)
                                                )
                                            } else {
                                                Box(
                                                    modifier = Modifier
                                                        .size(36.dp)
                                                        .clip(CircleShape)
                                                        .background(previewSolidColor)
                                                        .border(1.dp, Color.Gray.copy(alpha = 0.35f), CircleShape)
                                                )
                                            }
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                text = p.displayName,
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                color = textColor
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Text("Pauta / Linhas", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = mutedTextColor)
                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PaperPattern.entries.forEach { pattern ->
                            val isSelected = paperPattern == pattern
                            OutlinedButton(
                                onClick = {
                                    paperPattern = pattern
                                    notifySessionChanged(immediate = true)
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else Color.Transparent
                                ),
                                border = if (isSelected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Text(
                                    text = pattern.displayName,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = textColor
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }

        // Diálogo Mover para Pasta
        if (showMoveFolderDialog) {
            AlertDialog(
                onDismissRequest = { showMoveFolderDialog = false },
                title = { Text("Mover para pasta") },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            onClick = {
                                noteFolderId = null
                                notifySessionChanged(immediate = true)
                                showMoveFolderDialog = false
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = if (noteFolderId == null) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else Color.Transparent
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(10.dp))
                                Text("Sem pasta (Todas no meu phone)", fontWeight = if (noteFolderId == null) FontWeight.Bold else FontWeight.Normal)
                            }
                        }

                        folders.forEach { f ->
                            val isCurrent = noteFolderId == f.id
                            Surface(
                                onClick = {
                                    noteFolderId = f.id
                                    notifySessionChanged(immediate = true)
                                    showMoveFolderDialog = false
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else Color.Transparent
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(f.name, fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal)
                                }
                            }
                        }

                        TextButton(
                            onClick = { showCreateFolderDialogInEditor = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Criar nova pasta")
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showMoveFolderDialog = false }) { Text("Fechar") }
                }
            )
        }

        if (showCreateFolderDialogInEditor) {
            AlertDialog(
                onDismissRequest = { showCreateFolderDialogInEditor = false },
                title = { Text("Nova pasta") },
                text = {
                    OutlinedTextField(
                        value = newFolderNameInEditor,
                        onValueChange = { newFolderNameInEditor = it },
                        placeholder = { Text("Nome da pasta") },
                        singleLine = true
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            scope.launch {
                                val result = app.notesRepository.createFolder(newFolderNameInEditor)
                                if (result.isSuccess) {
                                    val newId = result.getOrNull()
                                    hasCreatedFolderInEditor = true
                                    noteFolderId = newId
                                    notifySessionChanged(immediate = true)
                                    newFolderNameInEditor = ""
                                    showCreateFolderDialogInEditor = false
                                    showMoveFolderDialog = false
                                } else {
                                    Toast.makeText(context, result.exceptionOrNull()?.message ?: "Erro ao criar pasta", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    ) { Text("Criar e Mover") }
                },
                dismissButton = {
                    TextButton(onClick = { showCreateFolderDialogInEditor = false }) { Text("Cancelar") }
                }
            )
        }
    }
}
