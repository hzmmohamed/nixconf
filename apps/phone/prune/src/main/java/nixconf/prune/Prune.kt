package nixconf.prune

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.prune.model.Action
import nixconf.prune.model.AiPrompt
import nixconf.prune.model.Change
import nixconf.prune.model.ChangeLog
import nixconf.prune.model.ChannelInfo
import nixconf.prune.model.ChannelState
import nixconf.prune.model.KeywordSorter
import nixconf.prune.model.Verdict

/** Where peacelily's sort stands. */
sealed interface AiStatus {
    data object Idle : AiStatus

    data class Running(val done: Int, val total: Int) : AiStatus

    data class Done(val sorted: Int) : AiStatus

    data class Failed(val message: String) : AiStatus
}

/** A short message for the snackbar; [undo] is offered when set. */
data class Notice(val text: String, val undo: List<Change>? = null, val id: Long = System.nanoTime())

data class Scan(val done: Int, val total: Int, val app: String)

data class UiState(
    val listenerGranted: Boolean = false,
    val associations: Int = 0,
    val connected: Boolean = false,
    val channels: List<ChannelInfo>? = null,
    val scanning: Scan? = null,
    val scanError: String? = null,
    val keyword: Map<String, Verdict> = emptyMap(),
    val ai: Map<String, Verdict> = emptyMap(),
    val aiStatus: AiStatus = AiStatus.Idle,
    val selected: Set<String> = emptySet(),
    val applying: Boolean = false,
    val log: ChangeLog = ChangeLog(),
    val notice: Notice? = null,
    /** Debug builds only: the list is DebugHooks' made-up channels, not a scan. */
    val fixtures: Boolean = false,
) {
    val ready: Boolean get() = listenerGranted && associations > 0

    fun verdict(key: String): Verdict = ai[key] ?: keyword[key] ?: Verdict.Unsure
}

/**
 * Prune's state and actions, process-wide so a rotation doesn't restart a scan. All channel
 * work goes through the connected [PruneListener] on the IO dispatcher.
 */
// The application context only: no leak.
@android.annotation.SuppressLint("StaticFieldLeak")
object Prune {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val state = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = state.asStateFlow()

    private lateinit var app: Context
    lateinit var store: Store
        private set
    private var scanJob: Job? = null

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        store = Store(app)
        state.update { it.copy(log = store.loadLog()) }
        scope.launch {
            PruneListener.connected.collect { l ->
                state.update { it.copy(connected = l != null) }
                if (l != null && state.value.ready && state.value.channels == null) scan()
            }
        }
    }

    /** Re-reads access (on every resume: the user may have just granted it). */
    fun refreshAccess() {
        val granted = Access.listenerGranted(app)
        val links = Access.associations(app)
        val was = state.value
        state.update { it.copy(listenerGranted = granted, associations = links) }
        if (granted && PruneListener.connected.value == null) PruneListener.rebind(app)
        if (!was.ready && state.value.ready && PruneListener.connected.value != null && state.value.channels == null) scan()
    }

    /**
     * Reads every app's channels again. [announce]: the user asked (Scan again), so say what
     * was found when it's done. Leaves the debug fixtures.
     */
    fun scan(announce: Boolean = false) {
        if (fixtureMode && !announce) return
        fixtureMode = false
        val listener = PruneListener.connected.value ?: run {
            PruneListener.rebind(app)
            if (announce) state.update { it.copy(notice = Notice("Notification access isn't connected yet; trying again")) }
            return
        }
        if (scanJob?.isActive == true) return
        scanJob = scope.launch {
            state.update { it.copy(scanning = Scan(0, 0, ""), scanError = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    Scanner.scan(app, listener) { done, total, label -> state.update { it.copy(scanning = Scan(done, total, label)) } }
                }
            }
            result.onSuccess { channels ->
                val keyword = channels.associate { it.key to KeywordSorter.sort(it) }
                val cache = withContext(Dispatchers.IO) { store.loadVerdicts() }
                val ai = channels.mapNotNull { c -> cache[c.key]?.takeIf { it.fingerprint == AiPrompt.fingerprint(c) }?.let { c.key to it.verdict } }.toMap()
                val apps = channels.map { it.pkg }.distinct().size
                state.update { s ->
                    s.copy(
                        channels = channels,
                        fixtures = false,
                        notice = if (announce) Notice("Scanned: $apps apps, ${channels.size} categories") else s.notice,
                        keyword = keyword,
                        ai = ai,
                        scanning = null,
                        selected = s.selected.filter { k -> channels.any { it.key == k } }.toSet(),
                    )
                }
            }.onFailure { e ->
                state.update { it.copy(scanning = null, scanError = e.message ?: "Scan failed") }
            }
        }
    }

    /** Debug builds (DebugHooks): made-up channels in place of a scan; nothing scans over them. */
    fun showFixtures(channels: List<ChannelInfo>) {
        fixtureMode = true
        scanJob?.cancel()
        state.update {
            it.copy(
                channels = channels,
                fixtures = true,
                keyword = channels.associate { c -> c.key to KeywordSorter.sort(c) },
                ai = emptyMap(),
                scanning = null,
                scanError = null,
                selected = emptySet(),
            )
        }
    }

    private var fixtureMode = false

    fun toggle(key: String) = state.update { s -> s.copy(selected = if (key in s.selected) s.selected - key else s.selected + key) }

    fun select(keys: Collection<String>, on: Boolean) = state.update { s -> s.copy(selected = if (on) s.selected + keys else s.selected - keys.toSet()) }

    fun clearSelection() = state.update { it.copy(selected = emptySet()) }

    fun dismissNotice() = state.update { it.copy(notice = null) }

    /** Sorts with peacelily every channel it hasn't sorted at its current name. */
    fun sortWithAi() {
        val channels = state.value.channels ?: return
        if (state.value.aiStatus is AiStatus.Running) return
        val todo = channels.filter { it.key !in state.value.ai }
        scope.launch {
            state.update { it.copy(aiStatus = AiStatus.Running(0, 1)) }
            val url = store.serverUrl
            val model = store.model
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    AiSorter.sort(url, model, todo) { done, total -> state.update { it.copy(aiStatus = AiStatus.Running(done, total)) } }
                }
            }
            result.onSuccess { verdicts ->
                withContext(Dispatchers.IO) {
                    val cache = store.loadVerdicts().toMutableMap()
                    for (c in todo) verdicts[c.key]?.let { cache[c.key] = CachedVerdict(AiPrompt.fingerprint(c), it) }
                    store.saveVerdicts(cache)
                }
                state.update { s -> s.copy(ai = s.ai + verdicts, aiStatus = AiStatus.Done(s.ai.size + verdicts.size)) }
            }.onFailure { e ->
                state.update { it.copy(aiStatus = AiStatus.Failed(e.message ?: e.javaClass.simpleName)) }
            }
        }
    }

    fun apply(action: Action) {
        val s = state.value
        val targets = s.channels.orEmpty().filter { it.key in s.selected }
        if (targets.isEmpty()) return
        change(targets.map { it to { live: ChannelState -> action.applyTo(live) } }, action, undoable = true) { n, failed ->
            buildString {
                append("${action.past} $n ${if (n == 1) "category" else "categories"}")
                if (failed > 0) append(" · $failed didn't change")
            }
        }
        state.update { it.copy(selected = emptySet()) }
    }

    /** Puts the channels of [changes] back to their state before that batch. */
    fun undo(changes: List<Change>) {
        val byKey = state.value.channels.orEmpty().associateBy { it.key }
        val pairs = changes.mapNotNull { c -> byKey[c.key]?.let { it to { _: ChannelState -> c.before } } }
        change(pairs, changes.firstOrNull()?.action ?: Action.Block, undoable = false) { n, failed ->
            "Undone ($n)" + if (failed > 0) " · $failed didn't change" else ""
        }
    }

    /** Back to the state before Prune first touched them. */
    fun restore(changes: List<Change>) {
        val byKey = state.value.channels.orEmpty().associateBy { it.key }
        val pairs = changes.map { c ->
            (byKey[c.key] ?: ChannelInfo(c.pkg, c.app, c.channelId, c.channelName, "", "", c.after)) to { _: ChannelState -> c.before }
        }
        change(pairs, null, undoable = false) { n, failed ->
            "Restored $n ${if (n == 1) "category" else "categories"}" + if (failed > 0) " · $failed couldn't be" else ""
        }
    }

    /**
     * Sets each channel to its target state, records what changed in the log, updates the
     * list, and reports with [message] (changed count, failed count).
     */
    private fun change(
        targets: List<Pair<ChannelInfo, (ChannelState) -> ChannelState>>,
        action: Action?,
        undoable: Boolean,
        message: (Int, Int) -> String,
    ) {
        val listener = PruneListener.connected.value ?: run {
            state.update { it.copy(notice = Notice("Notification access isn't connected; try again in a moment")) }
            PruneListener.rebind(app)
            return
        }
        if (state.value.applying) return
        scope.launch {
            state.update { it.copy(applying = true) }
            val now = System.currentTimeMillis()
            val outcome = withContext(Dispatchers.IO) {
                var log = state.value.log
                val batch = mutableListOf<Change>()
                val newStates = mutableMapOf<String, ChannelState>()
                val gone = mutableListOf<String>()
                var failed = 0
                for ((c, target) in targets) {
                    when (val r = Applier.change(listener, c.pkg, c.id, target)) {
                        is Applied.Done -> {
                            newStates[c.key] = r.after
                            if (r.after != r.before) {
                                val ch = Change(c.pkg, c.app, c.id, c.name, action ?: log[c.key]?.action ?: Action.Block, r.before, r.after, now)
                                batch += ch
                                log = log.record(ch)
                            }
                        }
                        Applied.Gone -> {
                            gone += c.key
                            log = log.forget(c.key)
                            failed++
                        }
                        is Applied.DidNotStick -> {
                            newStates[c.key] = r.got
                            failed++
                        }
                        is Applied.Failed -> failed++
                    }
                }
                store.saveLog(log)
                Outcome(log, batch, newStates, gone, failed)
            }
            state.update { s ->
                s.copy(
                    applying = false,
                    log = outcome.log,
                    channels = s.channels?.filterNot { it.key in outcome.gone }?.map { c -> outcome.states[c.key]?.let { c.copy(state = it) } ?: c },
                    notice = Notice(message(outcome.batch.size, outcome.failed), undo = outcome.batch.takeIf { undoable && it.isNotEmpty() }),
                )
            }
        }
    }

    private class Outcome(
        val log: ChangeLog,
        val batch: List<Change>,
        val states: Map<String, ChannelState>,
        val gone: List<String>,
        val failed: Int,
    )
}
