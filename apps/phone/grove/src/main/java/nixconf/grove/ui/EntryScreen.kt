package nixconf.grove.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.core.R as CoreR
import nixconf.core.ui.Banner
import nixconf.core.ui.Border
import nixconf.core.ui.DangerButton
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.GuessChip
import nixconf.core.ui.InkButton
import nixconf.core.ui.InlineConfirm
import nixconf.core.ui.MenuItem
import nixconf.core.ui.MoodMark
import nixconf.core.ui.MoodSteps
import nixconf.core.ui.NavIcon
import nixconf.core.ui.PaperButton
import nixconf.core.ui.PlayerBar
import nixconf.core.ui.PlayerLabels
import nixconf.core.ui.Radius
import nixconf.core.ui.Screen
import nixconf.core.ui.Space
import nixconf.core.ui.StatusBlock
import nixconf.core.ui.Tone
import nixconf.core.ui.TopBar
import nixconf.core.ui.TranscriptLine
import nixconf.core.ui.Waveform
import nixconf.grove.DiaryJson
import nixconf.grove.DiaryLog
import nixconf.grove.Entry
import nixconf.grove.EntryStore
import nixconf.grove.GroveServices
import nixconf.grove.Kind
import nixconf.grove.LevelSummary
import nixconf.grove.OpusPlayer
import nixconf.grove.Photo
import nixconf.grove.PhotoBatch
import nixconf.grove.PhotoRole
import nixconf.grove.R
import nixconf.grove.pauseMarks
import nixconf.grove.Seek
import nixconf.grove.Speed
import nixconf.grove.State
import nixconf.grove.WrapUp
import nixconf.grove.WrittenOn
import nixconf.grove.WrittenOns
import nixconf.grove.applyEdit
import nixconf.grove.fullImage
import nixconf.grove.needsUnlock
import nixconf.grove.recordedOn
import nixconf.grove.shownMood
import nixconf.grove.sync.MoodGuess
import nixconf.grove.sync.Sentence
import nixconf.grove.sync.Transcript
import nixconf.grove.sync.playingSentence
import nixconf.grove.thumbnail
import nixconf.grove.totalDurationMs
import nixconf.grove.userMood
import nixconf.grove.wrapUpOf

/** Bars the Entry screen draws across its 328 dp waveform. */
private const val WAVE_BARS = 48

/** Photos the picker hands over at once (Add photo -> Gallery). */
private const val GALLERY_PICK_MAX = 10

/**
 * Entry B Docked player (design system §7): the weekday date with "21:12 · 3:24" in the top
 * bar, Hide (and Delete everywhere) in its overflow; the meta chips (mood, about, Edit), which
 * Edit turns into the wrap-up's mood and words in a card; then, for a recording, its
 * transcript from diary-brain following the docked player, or before there is one the whole
 * entry's waveform and "No transcript yet…"; for a typed entry, its text in the reading size.
 * Photos (mockup A "Entry"): a strip above the chips, with an Add tile (Camera or Gallery);
 * without photos, an "Add photo" chip. A photo opens full screen ([PhotoViewer]), where it
 * can be removed; the camera ([CameraScreen]) takes the whole screen while it is up.
 * Opened at [atMs] (a search hit's sentence), a recording plays from there once, with that
 * sentence on the tint plate and kept in view; a typed entry ignores it.
 */
@Composable
internal fun EntryScreen(
    app: GroveServices,
    lifecycle: Lifecycle,
    id: String,
    globalReload: Int,
    onBack: () -> Unit,
    onHidden: () -> Unit,
    onRequestUnlock: () -> Unit,
    atMs: Long? = null,
) {
    var loadState by remember { mutableStateOf<EntryLoadState>(EntryLoadState.Loading) }
    var readEntry by remember { mutableStateOf<EntryStore.ReadEntry?>(null) }
    // Kept separate from readEntry.entry so a mood/about edit (readEntry.update, which needs
    // only public keys and never touches the audio file) can update what's shown without ever
    // re-running loadEntry or recreating the OpusPlayer below (review #6) - that would otherwise
    // reopen the audio file and restart playback from scratch on every edit mid-listen.
    var entrySnapshot by remember { mutableStateOf<Entry?>(null) }
    var player by remember { mutableStateOf<OpusPlayer?>(null) }
    // The transcript diary-brain sent back, opened from its sealed cache (protocol §6.2);
    // decrypted, so dropped with the entry when the screen stops.
    var transcript by remember { mutableStateOf<Transcript?>(null) }
    // The model's mood guess for this entry, shown only without a user mood; dropped likewise.
    var guess by remember { mutableStateOf<MoodGuess?>(null) }
    var actionFailed by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val syncView by app.sync.view.collectAsState()

    // Photos. Thumbnails are decrypted, so they go with the entry when the screen stops.
    val thumbs = remember { mutableStateMapOf<String, Thumb>() }
    var pending by remember { mutableStateOf<List<Shot>>(emptyList()) }
    var preparing by remember { mutableStateOf(false) }
    var sealing by remember { mutableIntStateOf(0) }
    var capturing by rememberSaveable { mutableStateOf(false) }
    var viewing by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(id, globalReload) {
        val result = loadEntry(app, id)
        loadState = result
        if (result is EntryLoadState.Loaded) {
            player?.release()
            readEntry = result.readEntry
            entrySnapshot = result.readEntry.entry
            player = OpusPlayer(result.readEntry)
        }
    }

    // Loaded, and again whenever a sync pass ends (a transcript may have just come in).
    LaunchedEffect(id, loadState, syncView.lastSyncedAt) {
        if (loadState !is EntryLoadState.Loaded || transcript != null) return@LaunchedEffect
        transcript = withContext(Dispatchers.IO) {
            try {
                app.sync.transcript(id, app.keys.privateKey())
            } catch (e: Exception) {
                null // locked again: the entry itself asks for the unlock
            }
        }
    }

    // Beside the transcript: an analysis comes in on a later sync pass.
    // Only without a user mood: a guess shows nowhere else.
    val untapped = entrySnapshot?.let { it.userMood == null } == true
    LaunchedEffect(id, loadState, syncView.lastSyncedAt, untapped) {
        if (loadState !is EntryLoadState.Loaded || !untapped) return@LaunchedEffect
        loadGuesses(app, listOf(id))[id]?.let { guess = it }
    }

    DisposableEffect(Unit) {
        onDispose { player?.release() } // signals the decode thread; never joins (review #6)
    }

    // Opened at a sentence: play from it, once (not again after a stop or a rotation).
    var cued by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(player) {
        val p = player ?: return@LaunchedEffect
        val at = atMs ?: return@LaunchedEffect
        val entry = entrySnapshot ?: return@LaunchedEffect
        if (cued || entry.kind == Kind.typed || entry.codec == null) return@LaunchedEffect
        cued = true
        p.seekTo(at)
        p.play()
    }

    // Each listed photo's thumbnail, decrypted and decoded in memory, one at a time. A file
    // that's missing or won't open is a placeholder; the unlock window having closed asks for
    // the unlock (the reload after it loads them again).
    LaunchedEffect(readEntry, entrySnapshot?.photos) {
        val read = readEntry ?: return@LaunchedEffect
        for (photo in read.entry.photos) {
            if (photo.id in thumbs) continue
            val thumb = withContext(Dispatchers.IO) {
                try {
                    thumbnail(read.readPhoto(photo.id))?.asImageBitmap()?.let { Thumb.Ready(it) } ?: Thumb.Broken
                } catch (e: Exception) {
                    if (needsUnlock(e)) null else Thumb.Broken
                }
            }
            if (thumb == null) {
                onRequestUnlock()
                return@LaunchedEffect
            }
            thumbs[photo.id] = thumb
        }
    }

    // New shots, sealed into the open entry (public keys only) in the app's scope, so a batch
    // that has started finishes even if this screen goes (the camera's orientation lock lifting
    // can recreate the activity). Shots that come back while the entry isn't open (the picker
    // stops the activity, which drops it) wait in [pending], in memory, until it is. A photo is
    // a `page` on a paper entry and a plain `photo` anywhere else. Listing one re-reads meta,
    // which needs the unlock window: when it has closed, the shot that failed and the rest go
    // back to [pending] (its file already rolled back) and the unlock's reload, a new
    // [readEntry], adds them then ([PhotoBatch]).
    val addFailedMessage = stringResource(R.string.diary_photo_add_failed)
    fun addShots(shots: List<Shot>) {
        if (shots.isEmpty()) return
        val read = readEntry
        if (read == null) {
            pending = pending + shots
            return
        }
        sealing++
        app.scope.launch {
            val role = if (read.entry.kind == Kind.paper) PhotoRole.page else PhotoRole.photo
            val batch = withContext(Dispatchers.IO) {
                PhotoBatch.addEach(shots, ::needsUnlock) { shot ->
                    val p = shot.prepared
                    read.addPhoto(p.jpeg, role, shot.source, p.width, p.height, p.takenAt)
                }
            }
            batch.failure?.let { DiaryLog.w("adding a photo failed: ${it.javaClass.simpleName}") }
            if (readEntry === read) {
                // No thumbnail of its own: left unset, so the thumbnail effect decrypts it.
                for ((photo, shot) in batch.added) shot.thumb?.let { thumbs[photo.id] = Thumb.Ready(it) }
                entrySnapshot = read.entry
            }
            if (batch.added.isNotEmpty()) app.entriesChanged()
            sealing--
            when {
                batch.needsUnlock -> {
                    pending = pending + batch.requeue
                    // Already reloaded meanwhile (unlocked): nothing will change [readEntry] again.
                    val now = readEntry
                    if (now != null && now !== read) {
                        val waiting = pending
                        pending = emptyList()
                        addShots(waiting)
                    } else {
                        onRequestUnlock()
                    }
                }
                batch.failure != null -> actionFailed = addFailedMessage
            }
        }
    }
    LaunchedEffect(readEntry) {
        if (readEntry == null || pending.isEmpty()) return@LaunchedEffect
        val waiting = pending
        pending = emptyList()
        addShots(waiting)
    }

    val notKeptMessage = stringResource(R.string.diary_photo_not_kept)
    val context = LocalContext.current
    // Registered before any early return below, so a result arrives even while the entry reloads.
    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(GALLERY_PICK_MAX)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        preparing = true
        scope.launch {
            val shots = withContext(Dispatchers.Default) {
                uris.map { galleryShot(context, it) }
            }
            if (shots.any { it == null }) actionFailed = notKeptMessage
            preparing = false
            addShots(shots.filterNotNull())
        }
    }
    fun pickFromGallery() = pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    // Leaving the screen drops the decrypted entry and its player; Root's reload on the way
    // back (globalReload) loads it again.
    OnStopAndRestart(lifecycle, onStop = {
        player?.release()
        player = null
        readEntry = null
        entrySnapshot = null
        transcript = null
        guess = null
        thumbs.clear()
        loadState = EntryLoadState.Loading
    })

    // The camera takes the whole screen. It stays up (with its tray) while the entry itself
    // reloads; the entry is still dropped when the screen stops, as above.
    if (capturing) {
        CameraScreen(
            onShots = { shots ->
                capturing = false
                addShots(shots)
            },
            onCancel = { capturing = false },
            title = stringResource(R.string.diary_add_photo),
            subtitle = entrySnapshot?.let { GroveFormat.longDate(it.recordedOn(), LocalDate.now(), LocalConfiguration.current.locales[0]) },
        )
        return
    }

    when (loadState) {
        EntryLoadState.Loading -> {
            StatusPage(onBack) { CircularProgressIndicator(color = GroveTheme.colors.accent) }
            return
        }
        is EntryLoadState.Locked -> {
            StatusPage(onBack) {
                StatusBlock(
                    icon = CoreR.drawable.ic_lock,
                    title = stringResource(R.string.diary_locked_message),
                    body = stringResource(R.string.diary_locked_body),
                ) {
                    InkButton(stringResource(R.string.diary_unlock_button), onClick = onRequestUnlock)
                }
            }
            return
        }
        is EntryLoadState.Failed -> {
            StatusPage(onBack) { StatusBlock(icon = CoreR.drawable.ic_warning, title = stringResource(R.string.diary_load_failed)) }
            return
        }
        is EntryLoadState.Loaded -> Unit // fall through below
    }
    val entry = entrySnapshot ?: return

    val playingFlow = remember(player) { player?.playing ?: MutableStateFlow(false) }
    val isPlaying by playingFlow.collectAsState()
    val positionFlow = remember(player) { player?.positionMs ?: MutableStateFlow(0L) }
    val positionMs by positionFlow.collectAsState()
    val speedFlow = remember(player) { player?.speed ?: MutableStateFlow(1f) }
    val speed by speedFlow.collectAsState()

    // OpusPlayer.error (review #1): useAudioFrames only unwraps the entry key lazily, at Play
    // time - a Play tapped after the 300s auth window dies on the decode thread with nothing
    // visible until this is observed. needsUnlock -> ask for unlock (a fresh OpusPlayer gets
    // created once the reload after a successful unlock re-fetches this entry, so Play works
    // again); anything else -> a short, fixed message.
    val errorFlow = remember(player) { player?.error ?: MutableStateFlow<Throwable?>(null) }
    val playbackError by errorFlow.collectAsState()
    val playFailedMessage = stringResource(R.string.diary_play_failed)
    LaunchedEffect(playbackError) {
        val err = playbackError ?: return@LaunchedEffect
        if (needsUnlock(err)) onRequestUnlock() else actionFailed = playFailedMessage
    }

    val updateFailedMessage = stringResource(R.string.diary_update_failed)
    fun applyUpdate(f: (Entry) -> Entry) {
        scope.launch {
            val updated = diaryIo(onRequestUnlock, { actionFailed = updateFailedMessage }) {
                readEntry?.update(f)
                readEntry?.entry
            }
            if (updated != null) entrySnapshot = updated
        }
    }

    val hideFailedMessage = stringResource(R.string.diary_hide_failed)
    fun hide() {
        scope.launch {
            val ok = diaryIo(onRequestUnlock, { actionFailed = hideFailedMessage }) {
                app.store.setHidden(id, true, app.keys.privateKey())
            }
            if (ok != null) {
                player?.pause()
                onHidden()
            }
        }
    }

    // Delete everywhere (§7): hidden here at once, then the purge request in the background;
    // the entry goes from this phone when the owner confirms it on the brain (or at once if it
    // never left).
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    val deleteFailedMessage = stringResource(R.string.diary_delete_failed)
    fun deleteEverywhere() {
        confirmingDelete = false
        scope.launch {
            val ok = diaryIo(onRequestUnlock, { actionFailed = deleteFailedMessage }) {
                app.store.setHidden(id, true, app.keys.privateKey())
            }
            if (ok != null) {
                player?.pause()
                app.deleteEverywhere(id)
                onHidden()
            }
        }
    }

    val locale = LocalConfiguration.current.locales[0]
    val today = LocalDate.now()
    val at = Instant.ofEpochMilli(entry.recordedAt).atZone(ZoneId.of(entry.zone))
    val recordedOn = at.toLocalDate()
    val time = GroveFormat.time(at.toLocalTime(), GroveFormat.is24Hour(context), locale)
    val total = entry.totalDurationMs()
    val paper = entry.kind == Kind.paper
    // A paper entry with neither a finished recording nor an interrupted one: photos only.
    val spoken = entry.codec != null && !(paper && total == null && entry.state != State.Interrupted)
    // Paper (mockup A Entry): "Written ~Spring 2019", and quietly when it was read in.
    val readIn = if (paper) stringResource(R.string.diary_read_in_caption, GroveFormat.fullDate(recordedOn, locale)) else null
    val lead = readIn ?: time
    val caption = when {
        !spoken && !paper -> stringResource(R.string.diary_entry_written, time)
        total != null -> stringResource(R.string.diary_entry_caption, lead, GroveFormat.duration(total))
        entry.state == State.Interrupted -> stringResource(R.string.diary_entry_caption, lead, stringResource(R.string.diary_entry_interrupted))
        else -> lead
    }
    val onBrain = syncView.paired && app.sync.uploaded(id)
    val subtitle = if (onBrain) stringResource(R.string.diary_entry_synced, caption) else caption
    var editing by rememberSaveable { mutableStateOf(false) }
    val writtenLabel = entry.writtenOn?.let { writtenOnLabel(it) }
    val title = when {
        !paper -> GroveFormat.longDate(recordedOn, today, locale)
        writtenLabel != null -> stringResource(R.string.diary_written_on_title, writtenLabel)
        else -> stringResource(R.string.diary_needs_date)
    }
    val titleGuess = if (writtenLabel != null) GroveFormat.guessRange(title, writtenLabel, entry.writtenOn?.guess == true) else null

    // Change written-on (paper only): the loop's picker over the whole screen, saved on Save.
    var changingWrittenOn by rememberSaveable { mutableStateOf(false) }
    var draftJson by rememberSaveable { mutableStateOf<String?>(null) }
    if (paper && changingWrittenOn) {
        val draft = draftJson?.let { DiaryJson.decodeFromString(WrittenOn.serializer(), it) } ?: entry.writtenOn ?: WrittenOns.day(today)
        fun close() {
            changingWrittenOn = false
            draftJson = null
        }
        BackHandler { close() }
        WrittenOnScreen(
            value = draft,
            onChange = { draftJson = DiaryJson.encodeToString(WrittenOn.serializer(), it) },
            onBack = ::close,
            subtitle = title,
            // No "same as the last page" here: there is no last page, only this entry's own date.
            previous = null,
            bottom = {
                Row(Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, top = Space.m, bottom = Space.l)) {
                    InkButton(stringResource(R.string.diary_save), onClick = {
                        close()
                        applyUpdate { it.copy(writtenOn = draft) }
                    }, modifier = Modifier.weight(1f), large = true)
                }
            },
        )
        return
    }

    val removeFailedMessage = stringResource(R.string.diary_photo_remove_failed)
    fun removePhoto(photo: Photo) {
        val at = entrySnapshot?.photos?.indexOfFirst { it.id == photo.id } ?: -1
        scope.launch {
            val ok = diaryIo(onRequestUnlock, { actionFailed = removeFailedMessage }) { readEntry?.removePhoto(photo.id) }
            readEntry?.let { entrySnapshot = it.entry }
            if (ok != null) {
                thumbs.remove(photo.id)
                app.entriesChanged()
                // The viewer stays open on the neighbour (the next one, or the one before the
                // last); it closes only when none are left.
                val left = entrySnapshot?.photos.orEmpty()
                viewing = left.getOrNull(at.coerceIn(0, (left.size - 1).coerceAtLeast(0)))?.id
            }
        }
    }

    val viewed = entry.photos.indexOfFirst { it.id == viewing }
    if (viewed >= 0) {
        PhotoViewer(
            entry.photos,
            start = viewed,
            caption = title,
            captionGuess = titleGuess,
            load = { id ->
                val read = readEntry
                if (read == null) {
                    null
                } else {
                    withContext(Dispatchers.IO) {
                        try {
                            fullImage(read.readPhoto(id))?.asImageBitmap()
                        } catch (e: Exception) {
                            if (needsUnlock(e)) withContext(Dispatchers.Main) { onRequestUnlock() }
                            null
                        }
                    }
                }
            },
            thumb = { thumbs[it] ?: Thumb.Loading },
            onClose = { viewing = null },
            onRemove = ::removePhoto,
        )
        return
    }

    var addMenu by remember { mutableStateOf(false) }
    val addPhoto: @Composable () -> Unit = {
        AddPhotoMenu(
            addMenu,
            onDismiss = { addMenu = false },
            onCamera = {
                player?.pause()
                capturing = true
            },
            onGallery = ::pickFromGallery,
        )
    }

    Screen(
        topBar = {
            TopBar(
                title,
                nav = NavIcon.Back,
                navLabel = stringResource(R.string.diary_back),
                onNav = onBack,
                subtitle = subtitle,
                titleGuess = titleGuess,
                // Share audio joins here once one entry can be exported on its own.
                overflow = listOf(
                    MenuItem(stringResource(R.string.diary_hide), CoreR.drawable.ic_visibility_off) { hide() },
                ) + if (syncView.paired) {
                    // Only when paired: unpaired, nothing is elsewhere (Discard covers a fresh one).
                    listOf(MenuItem(stringResource(R.string.diary_delete_everywhere), CoreR.drawable.ic_delete, destructive = true) { confirmingDelete = true })
                } else {
                    emptyList()
                },
                overflowLabel = stringResource(R.string.diary_more_options),
            )
        },
        bottomBar = {
            val p = player
            if (spoken && p != null) EntryPlayer(p, entry, positionMs, isPlaying, speed)
        },
    ) {
        actionFailed?.let {
            Banner(it, Tone.Error, Modifier.padding(start = Space.gutter, end = Space.gutter, bottom = Space.m))
        }
        if (confirmingDelete && syncView.paired) {
            InlineConfirm(
                stringResource(R.string.diary_delete_everywhere_title),
                Modifier.padding(start = Space.gutter, end = Space.gutter, bottom = Space.m),
                body = if (onBrain) {
                    stringResource(R.string.diary_delete_everywhere_body_sent, syncView.pairing?.label.orEmpty())
                } else {
                    stringResource(R.string.diary_delete_everywhere_body_local)
                },
                tone = Tone.Error,
            ) {
                PaperButton(stringResource(R.string.diary_keep_it), onClick = { confirmingDelete = false })
                DangerButton(stringResource(R.string.diary_delete), onClick = ::deleteEverywhere)
            }
        }
        if (entry.photos.isNotEmpty() || preparing || sealing > 0 || pending.isNotEmpty()) {
            PhotoStrip(
                entry,
                load = { thumbs[it] ?: Thumb.Loading },
                onAdd = { addMenu = true },
                onOpen = { viewing = it },
                busy = preparing || sealing > 0 || pending.isNotEmpty(),
                addMenu = addPhoto,
            )
        }
        val motion = GroveTheme.motion
        AnimatedContent(
            targetState = editing,
            transitionSpec = {
                (fadeIn(tween(motion.base)) + expandVertically(tween(motion.base))) togetherWith
                    (fadeOut(tween(motion.base)) + shrinkVertically(tween(motion.base)))
            },
            label = "edit",
        ) { open ->
            if (open) {
                EditCard(app, entry, onDone = { initial, choice ->
                    editing = false
                    if (choice != initial) applyUpdate { choice.applyEdit(it) }
                })
            } else {
                MetaChips(
                    entry,
                    guess,
                    today,
                    onEdit = { editing = true },
                    onChangeWrittenOn = if (paper) ({ changingWrittenOn = true }) else null,
                    // With photos, the strip's own Add tile does this.
                    onAddPhoto = if (entry.photos.isEmpty() && !preparing && sealing == 0 && pending.isEmpty()) ({ addMenu = true }) else null,
                    addMenu = addPhoto,
                )
            }
        }
        val sentences = transcript?.sentences.orEmpty()
        if (spoken && sentences.isNotEmpty()) {
            TranscriptBody(sentences, positionMs, isPlaying) { ms ->
                player?.seekTo(ms)
                player?.play()
            }
        } else if (paper && !spoken) {
            Text(
                // Still being read in (the loop's recording into it hasn't stopped): not "photos only".
                stringResource(if (entry.state == State.Recording) R.string.diary_paper_reading_in else R.string.diary_photos_only),
                Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.xs, bottom = Space.xl),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (spoken) {
            val label = syncView.pairing?.label.orEmpty()
            val waveCaption = when (SyncText.noTranscript(syncView, onBrain, app.sync.transcriptStatus(id))) {
                SyncText.NoTranscript.NotSetUp -> stringResource(R.string.diary_no_transcript)
                SyncText.NoTranscript.NotSent -> stringResource(R.string.diary_no_transcript_not_sent, label)
                SyncText.NoTranscript.Transcribing -> stringResource(R.string.diary_no_transcript_transcribing, label)
                SyncText.NoTranscript.Failed -> stringResource(R.string.diary_no_transcript_failed, label)
            }
            WaveBody(entry, played = positionMs.toFloat() / (player?.durationMs ?: 0L).coerceAtLeast(1L), caption = waveCaption)
        } else {
            Text(
                entry.text.orEmpty(),
                Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.xs, bottom = Space.xl),
                style = GroveTheme.reading,
            )
        }
    }

}

/**
 * The row under the top bar: the mood (mark and words; without a user mood, the model's
 * [guess] on a dashed chip that says so), what the entry is about when that's
 * another day, Edit, "Change written-on" for a paper entry ([onChangeWrittenOn]), and "Add photo" ([onAddPhoto], with [addMenu] anchored to it) while the
 * entry has none. Mic route joins when entries record it.
 */
@Composable
private fun MetaChips(
    entry: Entry,
    guess: MoodGuess?,
    today: LocalDate,
    onEdit: () -> Unit,
    onChangeWrittenOn: (() -> Unit)? = null,
    onAddPhoto: (() -> Unit)? = null,
    addMenu: @Composable () -> Unit = {},
) {
    val locale = LocalConfiguration.current.locales[0]
    FlowRow(
        Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, bottom = Space.m),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        val shown = shownMood(entry, guess)
        if (shown?.guess == true) {
            // Each word in its own direction inside the English "Guess: …" (FSI…PDI).
            val said = listOfNotNull(
                shown.scale?.toString(),
                shown.words.joinToString(", ") { "\u2068$it\u2069" }.ifEmpty { null },
            ).joinToString(" · ")
            val mark: (@Composable () -> Unit)? = shown.scale?.let { scale -> { MoodMark(scale, guess = true, height = 16.dp) } }
            GuessChip(stringResource(R.string.diary_guess_chip, said), leading = mark)
        } else if (shown != null) {
            val words = shown.words.joinToString(", ")
            val described = listOfNotNull(shown.scale?.let { stringResource(R.string.diary_mood_of, it, MoodSteps.MAX) }, words.ifEmpty { null })
                .joinToString(", ")
            MetaChip(Modifier.semantics(mergeDescendants = true) { contentDescription = described }) {
                shown.scale?.let { MoodMark(it, height = 16.dp) }
                if (words.isNotEmpty()) ChipText(words)
            }
        }
        GroveFormat.about(entry.about, entry.recordedOn(), today, locale)?.let { about ->
            MetaChip {
                Icon(painterResource(CoreR.drawable.ic_calendar_today), contentDescription = null, modifier = Modifier.size(16.dp))
                ChipText(stringResource(R.string.diary_about_meta, about))
            }
        }
        MetaChip(onClick = onEdit) {
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            Icon(painterResource(CoreR.drawable.ic_edit), contentDescription = null, tint = muted, modifier = Modifier.size(16.dp))
            ChipText(stringResource(R.string.diary_edit), color = muted)
        }
        if (onChangeWrittenOn != null) {
            MetaChip(onClick = onChangeWrittenOn) {
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                Icon(painterResource(CoreR.drawable.ic_calendar_today), contentDescription = null, tint = muted, modifier = Modifier.size(16.dp))
                ChipText(stringResource(R.string.diary_change_written_on), color = muted)
            }
        }
        if (onAddPhoto != null) {
            Box {
                MetaChip(onClick = onAddPhoto) {
                    val muted = MaterialTheme.colorScheme.onSurfaceVariant
                    Icon(painterResource(CoreR.drawable.ic_photo_camera), contentDescription = null, tint = muted, modifier = Modifier.size(16.dp))
                    ChipText(stringResource(R.string.diary_add_photo), color = muted)
                }
                addMenu()
            }
        }
    }
}

/** A 32 dp hairline chip that shows, not toggles; tappable (48 dp target) with [onClick]. */
@Composable
private fun MetaChip(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(Radius.control)
    val target = if (onClick != null) Modifier.minimumInteractiveComponentSize() else Modifier
    val click = if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier
    Row(
        modifier.then(target).height(32.dp).border(Border.hairline, GroveTheme.colors.hairline, shape).then(click).padding(horizontal = Space.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

@Composable
private fun ChipText(text: String, color: Color = MaterialTheme.colorScheme.onSurface) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = color, maxLines = 1)
}

/**
 * Edit: the wrap-up's parts in a card ("How did you feel?", words) with Done.
 * Back is Done too.
 */
@Composable
private fun EditCard(app: GroveServices, entry: Entry, onDone: (initial: WrapUp, choice: WrapUp) -> Unit) {
    val words by app.moodWords.words.collectAsState()
    val initial by rememberSaveable(entry.id, stateSaver = WrapUpSaver) { mutableStateOf(wrapUpOf(entry)) }
    var choice by rememberSaveable(entry.id, stateSaver = WrapUpSaver) { mutableStateOf(initial) }
    BackHandler { onDone(initial, choice) }
    val shape = RoundedCornerShape(Radius.panel)
    Column(
        Modifier
            .padding(start = Space.gutter, end = Space.gutter, bottom = Space.l)
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow, shape)
            .border(Border.hairline, GroveTheme.colors.hairline, shape)
            .padding(Space.l),
    ) {
        MoodAndWords(
            choice,
            words,
            onChange = { choice = it },
            onAddWord = app.moodWords::add,
            title = stringResource(R.string.diary_edit_mood_title),
            optional = false,
        )
        Row(Modifier.fillMaxWidth().padding(top = Space.l), horizontalArrangement = Arrangement.End) {
            InkButton(stringResource(R.string.diary_done), onClick = { onDone(initial, choice) })
        }
    }
}

/**
 * The transcript (Entry B, design system §5 `TranscriptLine`): one line per sentence with its
 * start time; the one being heard sits on the tint plate and is kept in view while playing.
 * Tapping a sentence plays from its start. Each sentence keeps its own direction (Arabic
 * right, English left), whatever the UI language.
 */
@Composable
private fun TranscriptBody(sentences: List<Sentence>, positionMs: Long, isPlaying: Boolean, onPlayFrom: (Long) -> Unit) {
    val current = if (isPlaying || positionMs > 0) playingSentence(sentences, positionMs) else -1
    val follow = remember { BringIntoViewRequester() }
    LaunchedEffect(current, isPlaying) {
        if (isPlaying && current >= 0) follow.bringIntoView()
    }
    Column(
        Modifier.fillMaxWidth().padding(start = Space.gutter - Space.s, end = Space.gutter - Space.s, bottom = Space.m),
        verticalArrangement = Arrangement.spacedBy(Space.xxs),
    ) {
        sentences.forEachIndexed { i, s ->
            TranscriptLine(
                time = GroveFormat.duration(s.startMs),
                text = s.text.trim(),
                playing = i == current,
                onClick = { onPlayFrom(s.startMs) },
                modifier = if (i == current) Modifier.bringIntoViewRequester(follow) else Modifier,
            )
        }
    }
}

/**
 * Before a transcript: the whole entry's waveform, played part in ink, and [caption] saying
 * where the transcript will come from (or that it is on its way). An entry without stored
 * levels (recorded before they existed, or never stopped) gets the flat line.
 */
@Composable
private fun WaveBody(entry: Entry, played: Float, caption: String) {
    val bars = remember(entry.levels) {
        if (entry.levels.isEmpty()) List(WAVE_BARS) { 0f } else LevelSummary.fit(entry.levels.map { it / 100f }, WAVE_BARS)
    }
    Column(
        Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, top = Space.xl, bottom = Space.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.l),
    ) {
        // Where it was paused (A): a gap with a dashed line.
        val pauses = remember(entry.pauses, entry.durationMs) {
            pauseMarks(entry.pauses, entry.durationMs).map { it.toFloat() / entry.durationMs }
        }
        Waveform(bars, Modifier.widthIn(max = 328.dp).fillMaxWidth().height(96.dp), played = played, pauses = pauses)
        Text(
            caption,
            Modifier.widthIn(max = 280.dp),
            style = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The docked player for [player]: scrubber with [Entry.marks] as ticks and [Entry.pauses] dashed, speed, −10 s, play, +10 s. */
@Composable
private fun EntryPlayer(player: OpusPlayer, entry: Entry, positionMs: Long, playing: Boolean, speed: Float) {
    val labels = PlayerLabels(
        play = stringResource(R.string.diary_entry_play),
        pause = stringResource(R.string.diary_entry_pause),
        back10 = stringResource(R.string.diary_back_10),
        forward10 = stringResource(R.string.diary_forward_10),
        speed = stringResource(R.string.diary_speed),
        position = stringResource(R.string.diary_position),
    )
    PlayerBar(
        positionMs = positionMs,
        // An interrupted entry has no stored length: the bar grows with what has played.
        durationMs = maxOf(player.durationMs, positionMs),
        playing = playing,
        onPlayPause = { if (playing) player.pause() else player.play() },
        onSeek = player::seekTo,
        onBack10 = { player.skip(-Seek.SKIP_MS) },
        onForward10 = { player.skip(Seek.SKIP_MS) },
        speedLabel = Speed.label(speed),
        onSpeed = player::nextSpeed,
        format = GroveFormat::duration,
        labels = labels,
        marks = entry.marks,
        pauses = pauseMarks(entry.pauses, entry.durationMs),
    )
}
