package nixconf.grove.ui

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.core.DiaryField
import nixconf.core.R as CoreR
import nixconf.core.ui.Banner
import nixconf.core.ui.Border
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.InlineConfirm
import nixconf.core.ui.NavIcon
import nixconf.core.ui.PaperButton
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Screen
import nixconf.core.ui.Space
import nixconf.core.ui.Tone
import nixconf.core.ui.TopBar
import nixconf.core.ui.applyPaperStyle
import nixconf.core.ui.paperEditTextStyle
import nixconf.grove.About
import nixconf.grove.CaptureKind
import nixconf.grove.Codec
import nixconf.grove.DiaryLog
import nixconf.grove.EntryStore
import nixconf.grove.GroveServices
import nixconf.grove.Kind
import nixconf.grove.PhotoRole
import nixconf.grove.R
import nixconf.grove.WrapUp
import nixconf.grove.WriteDraft
import nixconf.grove.WriteStage
import nixconf.grove.wordCount

/** Photos the picker hands over at once (the wrap-up's Add photo -> Gallery). */
private const val GALLERY_PICK_MAX = 10

/**
 * Write (design system §7): close · "New entry" · Save (ink, faint until there's text), a
 * hairline, the editor above the keyboard; closing with text asks "Discard this entry?"
 * inline (Discard / Keep writing), system Back the same; Save seals the entry and shows the
 * typed wrap-up ("Saved · 38 words", mood, words, Done). The flow is
 * [WriteDraft]'s; [onLeave] pops the page. With [about] (the Review's Write instead) the
 * entry is a typed telling about that week.
 */
@Composable
internal fun WriteScreen(app: GroveServices, lifecycle: Lifecycle, about: About.Range? = null, onLeave: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var stageName by rememberSaveable { mutableStateOf(WriteStage.Editing.name) }
    var saveFailed by rememberSaveable { mutableStateOf(false) }
    var savedId by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val leave by rememberUpdatedState(onLeave)

    fun current() = WriteDraft(text, WriteStage.valueOf(stageName), saveFailed)
    // Leaves once, on the way to Left (a second tap while the page fades out does nothing).
    fun set(next: WriteDraft) {
        val leaving = next.stage == WriteStage.Left && stageName != WriteStage.Left.name
        text = next.text
        stageName = next.stage.name
        saveFailed = next.saveFailed
        if (leaving) leave()
    }

    // A save cut off by a rotation or process death can't report back: edit again (the text is kept).
    LaunchedEffect(Unit) { if (current().stage == WriteStage.Saving) set(current().copy(stage = WriteStage.Editing)) }

    fun save() {
        val saving = current().save()
        if (saving.stage != WriteStage.Saving) return
        set(saving)
        val toSave = saving.text
        scope.launch {
            // Typed entries need no private key at all (create/update/finish are all
            // public-key operations) - diaryIo's needsUnlock branch realistically never fires
            // here, but routes through the same helper for consistency.
            val open = diaryIo(onRequestUnlock = {}, onFailure = { set(current().failed()) }) {
                // create() needs a non-null Codec; a typed entry has no audio, so the codec is
                // cleared right back out before finish(). active = false: this must never
                // steal EntryStore.activeId from a real recording that might be in progress.
                app.store.create(Kind.typed, Codec.pcm_s16le, ZoneId.systemDefault().id, active = false, about = about).also {
                    it.update { e -> e.copy(codec = null, text = toSave) }
                    it.finish(0)
                }
            }
            if (open != null) {
                app.lastTyped = open
                savedId = open.entry.id
                app.entriesChanged()
                set(current().saved())
            }
        }
    }

    val draft = current()
    // Quiet mode while writing (spec §3 goal 6): from the editor opening until it is saved or
    // left; the wrap-up isn't capture any more. Paused while Grove is in the background.
    QuietWhileCapturing(app.quiet, CaptureKind.Typed, capturing = draft.stage != WriteStage.Saved && draft.stage != WriteStage.Left)
    // Left: the page is fading out; keep showing what was there.
    val wrapUp = draft.stage == WriteStage.Saved || (draft.stage == WriteStage.Left && savedId != null)
    when {
        wrapUp -> TypedWrapUp(app, lifecycle, savedId, draft.text, onDone = { set(current().done()) })
        else -> Editor(
            draft,
            chips = { CaptureChipsBar(app, Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, bottom = Space.s)) },
            onEdit = { set(current().edit(it)) },
            onClose = { set(current().close()) },
            onSave = ::save,
            onDiscard = { set(current().discard()) },
            onKeepWriting = { set(current().keepWriting()) },
        )
    }
}

@Composable
private fun Editor(
    draft: WriteDraft,
    chips: @Composable () -> Unit,
    onEdit: (String) -> Unit,
    onClose: () -> Unit,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onKeepWriting: () -> Unit,
) {
    // After Root's: Back asks before it leaves (WriteDraft.close).
    BackHandler(onBack = onClose)
    Screen(
        topBar = {
            Column {
                TopBar(
                    stringResource(R.string.diary_new_entry),
                    nav = NavIcon.Close,
                    navLabel = stringResource(R.string.diary_close),
                    onNav = onClose,
                    trailing = {
                        QuietButton(stringResource(R.string.diary_save), onClick = onSave, enabled = draft.canSave, ink = true)
                    },
                )
                // Quiet, airplane and Wi-Fi (A): quiet covers typed entries too.
                chips()
                HorizontalDivider(thickness = Border.hairline, color = GroveTheme.colors.hairline)
            }
        },
        bottomBar = {
            if (draft.stage == WriteStage.ConfirmDiscard) {
                InlineConfirm(
                    stringResource(R.string.diary_discard_title),
                    Modifier.padding(start = Space.gutter, end = Space.gutter, bottom = Space.m),
                    body = stringResource(R.string.diary_discard_body),
                ) {
                    QuietButton(stringResource(R.string.diary_discard), onClick = onDiscard, destructive = true)
                    InkButton(stringResource(R.string.diary_keep_writing), onClick = onKeepWriting)
                }
            }
        },
        scroll = false,
    ) {
        if (draft.saveFailed) {
            Banner(stringResource(R.string.diary_typed_save_failed), Tone.Error, Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.m))
        }
        DiaryTextField(
            initial = draft.text,
            enabled = draft.stage == WriteStage.Editing || draft.stage == WriteStage.ConfirmDiscard,
            onTextChange = onEdit,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, top = Space.l),
        )
    }
}

/**
 * After Save: "Saved" with when and how many words, "Add photo" (camera or gallery; then the
 * photos so far), then the same mood and words as after a recording, and Done. Back is Done; leaving the screen (Home, screen off)
 * writes the choice too. Nothing chosen writes nothing.
 */
@Composable
private fun TypedWrapUp(app: GroveServices, lifecycle: Lifecycle, savedId: String?, text: String, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val words by app.moodWords.words.collectAsState()
    val handle = remember(savedId) { app.lastTyped?.takeIf { it.entry.id == savedId } }
    var choice by rememberSaveable(savedId, stateSaver = WrapUpSaver) { mutableStateOf(WrapUp()) }
    var written by rememberSaveable(savedId, stateSaver = WrapUpSaver) { mutableStateOf(WrapUp()) }
    var failed by rememberSaveable(savedId) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    // Add photo (spec §7.6): sealed into the entry just saved through the same handle the mood
    // goes through (public keys only), so neither write drops the other. Thumbnails are the
    // shots' own, in memory; this screen can't decrypt.
    var shown by remember(handle) { mutableStateOf(handle?.entry) }
    val thumbs = remember(handle) { mutableStateMapOf<String, Thumb>() }
    var capturing by rememberSaveable(savedId) { mutableStateOf(false) }
    // Picker preparations and seal batches in flight (they can overlap).
    var adding by remember { mutableIntStateOf(0) }
    var addMenu by remember { mutableStateOf(false) }
    var photoMessage by remember { mutableStateOf<String?>(null) }
    val addFailedMessage = stringResource(R.string.diary_photo_add_failed)
    val notKeptMessage = stringResource(R.string.diary_photo_not_kept)
    val context = LocalContext.current
    fun addShots(shots: List<Shot>, notKept: Boolean = false) {
        val entry = handle ?: return
        photoMessage = if (notKept) notKeptMessage else null
        if (shots.isEmpty()) return
        adding++
        // The app's scope: a batch that has started finishes even if the screen goes.
        app.scope.launch {
            val added = mutableListOf<Pair<String, Shot>>()
            diaryIo(onRequestUnlock = {}, onFailure = { photoMessage = addFailedMessage }) {
                for (shot in shots) {
                    val p = shot.prepared
                    added += entry.addPhoto(p.jpeg, PhotoRole.photo, shot.source, p.width, p.height, p.takenAt).id to shot
                }
            }
            for ((id, shot) in added) shot.thumb?.let { thumbs[id] = Thumb.Ready(it) }
            shown = entry.entry
            adding--
            if (added.isNotEmpty()) app.entriesChanged()
        }
    }
    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(GALLERY_PICK_MAX)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        adding++
        scope.launch {
            val shots = withContext(Dispatchers.Default) {
                uris.map { galleryShot(context, it) }
            }
            adding--
            addShots(shots.filterNotNull(), notKept = shots.any { it == null })
        }
    }

    // Storage I/O off the main thread; never throws (the entry itself is saved either way).
    suspend fun write(target: WrapUp, entry: EntryStore.OpenEntry?): Boolean {
        if (!target.needsWrite(written)) return true
        if (entry == null) return false
        return try {
            withContext(Dispatchers.IO) { entry.update { target.applyTo(it) } }
            written = target
            true
        } catch (e: Exception) {
            DiaryLog.w("typed wrap-up update failed: ${e.javaClass.simpleName}")
            false
        }
    }

    fun done() {
        if (busy) return
        busy = true
        scope.launch {
            if (write(choice, handle)) onDone() else failed = true
            busy = false
        }
    }

    // Back is Done; once a write has failed, Back leaves anyway (the entry is kept).
    BackHandler { if (failed) onDone() else done() }
    val latest by rememberUpdatedState(choice)
    OnStopAndRestart(lifecycle, onStop = { app.scope.launch { write(latest, handle) } })

    if (capturing) {
        CameraScreen(
            onShots = { shots ->
                capturing = false
                addShots(shots)
            },
            onCancel = { capturing = false },
            title = stringResource(R.string.diary_add_photo),
        )
        return
    }

    val locale = LocalConfiguration.current.locales[0]
    val caption = handle?.entry?.let { e ->
        val at = Instant.ofEpochMilli(e.recordedAt).atZone(ZoneId.of(e.zone))
        val n = wordCount(text)
        pluralStringResource(
            R.plurals.diary_saved_typed_caption,
            n,
            n,
            GroveFormat.shortDate(at.toLocalDate(), LocalDate.now(), locale),
            GroveFormat.time(at.toLocalTime(), GroveFormat.is24Hour(context), locale),
        )
    }
    Screen(
        bottomBar = {
            Row(
                Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, top = Space.m, bottom = Space.l),
                horizontalArrangement = Arrangement.End,
            ) {
                InkButton(stringResource(R.string.diary_done), onClick = ::done, large = true, modifier = Modifier.widthIn(min = 132.dp))
            }
        },
    ) {
        Column(Modifier.padding(start = Space.gutter, end = Space.gutter, top = 20.dp, bottom = Space.l)) {
            SavedHeader(stringResource(R.string.diary_saved_typed), caption)
            val menu: @Composable () -> Unit = {
                AddPhotoMenu(addMenu, onDismiss = { addMenu = false }, onCamera = { capturing = true }, onGallery = {
                    pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                })
            }
            val withPhotos = shown?.takeIf { it.photos.isNotEmpty() }
            if (handle != null && (withPhotos != null || adding > 0)) {
                PhotoStrip(
                    withPhotos ?: handle.entry,
                    load = { thumbs[it] ?: Thumb.Loading },
                    onAdd = { addMenu = true },
                    onOpen = null,
                    modifier = Modifier.padding(top = Space.xl).layout { m, c ->
                        // Edge to edge inside this padded column, like the entry screen's strip.
                        val gutter = Space.gutter.roundToPx()
                        val p = m.measure(c.copy(maxWidth = c.maxWidth + 2 * gutter))
                        layout(c.maxWidth, p.height) { p.place(-gutter, 0) }
                    },
                    busy = adding > 0,
                    addMenu = menu,
                )
            } else if (handle != null) {
                Box(Modifier.padding(top = Space.xl)) {
                    PaperButton(stringResource(R.string.diary_add_photo), onClick = { addMenu = true }, icon = CoreR.drawable.ic_photo_camera)
                    menu()
                }
            }
            photoMessage?.let { Banner(it, Tone.Error, Modifier.padding(top = Space.l)) }
            if (failed) {
                Banner(
                    stringResource(R.string.diary_save_failed_typed),
                    Tone.Error,
                    Modifier.padding(top = Space.l),
                    action = stringResource(R.string.diary_try_again),
                    onAction = { scope.launch { if (write(choice, handle)) failed = false } },
                )
            }
            MoodAndWords(choice, words, onChange = { choice = it }, onAddWord = app.moodWords::add, modifier = Modifier.padding(top = 28.dp))
        }
    }
}

/**
 * The editor: a platform EditText, since Compose's text fields can't set
 * [EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING]. That flag is what keeps the entry out of
 * keyboards' learning (Gboard and the like). That flag plus [DiaryField.NO_DICTATION] in
 * privateImeOptions, in one of [DiaryField.PACKAGES], is what makes Pollen's keyboard refuse
 * dictation here (Pollen's ime/Fields.kt, diaryFieldDisablesDrafts): dictating would write a
 * plaintext WAV draft to Pollen's files/drafts and send the audio to the server. Record a
 * voice entry instead. Starts with [initial] (restored text) and the keyboard up.
 */
@Composable
private fun DiaryTextField(initial: String, enabled: Boolean, onTextChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val onChange by rememberUpdatedState(onTextChange)
    val style = paperEditTextStyle()
    AndroidView(
        factory = { context ->
            EditText(context).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                privateImeOptions = DiaryField.NO_DICTATION
                hint = context.getString(R.string.diary_typed_placeholder)
                gravity = Gravity.TOP or Gravity.START
                setText(initial)
                setSelection(initial.length)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: Editable?) = onChange(s?.toString().orEmpty())
                })
                post {
                    if (requestFocus()) context.getSystemService(InputMethodManager::class.java).showSoftInput(this, 0)
                }
            }
        },
        update = { field ->
            field.applyPaperStyle(style)
            field.isEnabled = enabled
        },
        modifier = modifier,
    )
}
