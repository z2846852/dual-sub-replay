package com.kienhoang.dualsubreplay.ui

import com.kienhoang.dualsubreplay.listening.ReplayFeature
import com.kienhoang.dualsubreplay.listening.ReplayFeatureUsage
import com.kienhoang.dualsubreplay.listening.ReplayFeatureUsageDialog
import android.content.res.Configuration
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kienhoang.dualsubreplay.R
import com.kienhoang.dualsubreplay.data.AI_SUBTITLE_TRACK_ID
import com.kienhoang.dualsubreplay.data.DictationCheck
import com.kienhoang.dualsubreplay.data.SubtitleSegment
import com.kienhoang.dualsubreplay.data.VideoKeys
import com.kienhoang.dualsubreplay.data.WordTap
import com.kienhoang.dualsubreplay.data.soundReplayClip
import com.kienhoang.dualsubreplay.listening.DictionaryWorkspaceDialog
import com.kienhoang.dualsubreplay.listening.ListeningGitHub
import com.kienhoang.dualsubreplay.listening.ListeningScreen
import com.kienhoang.dualsubreplay.listening.ListeningStore
import com.kienhoang.dualsubreplay.listening.ListeningVoicePrefetch
import com.kienhoang.dualsubreplay.translation.TranslationLanguages
import com.kienhoang.dualsubreplay.ui.theme.DualSubTheme
import com.kienhoang.dualsubreplay.ui.theme.brandColors
import com.kienhoang.dualsubreplay.ui.theme.brandTint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
@Suppress("LongMethod")
fun DualSubApp(
    viewModel: AppViewModel,
    playerMode: PlayerExperienceMode = PlayerExperienceMode.TRANSCRIPT_PANEL,
    effectivePlayerMode: PlayerExperienceMode = playerMode,
    onPlayerModeChange: (PlayerExperienceMode) -> Unit = {},
    externalSettingsRequestId: Long = 0L,
    fullscreenLearningOverlay: (@Composable BoxScope.() -> Unit)? = null,
    onNavigationVisibilityChange: (Boolean) -> Unit = {},
    onVideoVisibilityChange: (Boolean) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val savedWords by viewModel.vocabulary.words.collectAsStateWithLifecycle()
    val listeningContext = LocalContext.current.applicationContext
    val featureUsageScope = rememberCoroutineScope()
    var featureUsageOpen by remember { mutableStateOf(false) }
    var loadedStore by remember(viewModel) { mutableStateOf<ListeningStore?>(null) }
    var storeError by remember { mutableStateOf(false) }
    var loadRetry by remember { mutableIntStateOf(0) }
    LaunchedEffect(viewModel, loadRetry) {
        storeError = false
        try { loadedStore = viewModel.loadEnglishStore() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { storeError = true }
    }
    val listeningStore = loadedStore
    val listeningGitHub = remember(listeningStore) { listeningStore?.let { ListeningGitHub(listeningContext, it) } }
    // The YouTube Practice vocabulary is canonical: every saved English word becomes a local
    // pending learning event, including the words saved before this feature was installed.
    LaunchedEffect(savedWords, listeningStore) {
        if (listeningStore != null) withContext(Dispatchers.IO) { listeningStore.importSavedVocabulary(savedWords) }
    }
    // Import older saved words before the daily GitHub upload; do not depend on the order in
    // which the ViewModel and Compose finish their initial database refresh.
    val listeningSyncLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(listeningGitHub, listeningSyncLifecycle) {
        if (listeningGitHub == null || listeningStore == null) return@LaunchedEffect
        viewModel.vocabulary.refresh()
        withContext(Dispatchers.IO) {
            listeningStore.importSavedVocabulary(viewModel.vocabulary.words.value)
        }
        // Resume uncached dialogue audio independently of the daily GitHub availability.
        withContext(Dispatchers.IO) { ListeningVoicePrefetch.schedule(listeningContext, listeningStore.state.value.packs) }
        listeningSyncLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                listeningGitHub.autoSyncOnceDaily()
                // The daily retry policy applies its longer failure backoff within this check.
                kotlinx.coroutines.delay(60_000)
            }
        }
    }
    // Cold start always opens English; no persisted video route is restored on the phone.
    val isTv = LocalTvLayout.current
    val homeStateHolder = rememberSaveableStateHolder()
    var resumePage by remember { mutableStateOf<String?>(if (isTv) "youtube" else "overview") }
    var videoOpened by remember { mutableStateOf(isTv) }
    val immersionDays by viewModel.immersion.days.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.immersion.refresh() }
    fun openVideoPage() { videoOpened = true; resumePage = "youtube" }
    fun returnFromPage() { resumePage = if (videoOpened) "youtube" else "overview" }
    fun openOverviewPage() { videoOpened = false; resumePage = "overview" }
    LaunchedEffect(viewModel) {
        viewModel.sharedVideoRequests.collect { id ->
            if (id > 0L) {
                openVideoPage()
                viewModel.consumeSharedVideoRequest(id)
            }
        }
    }
    val videoVisible = resumePage == "youtube" && state.onboardingCompleted && state.guideCompleted && state.dailyGoalPromptCompleted
    LaunchedEffect(videoVisible) { onVideoVisibilityChange(videoVisible) }
    var listeningFromShortcut by remember { mutableStateOf(false) }
    var listeningFromOverview by remember { mutableStateOf(false) }
    var crashChecked by remember { mutableStateOf(false) }
    var startupCrash by remember { mutableStateOf(false) }
    LaunchedEffect(listeningContext) {
        val report = withContext(Dispatchers.IO) {
            com.kienhoang.dualsubreplay.data.ReplayCrashLog.read(listeningContext)
        }
        val navigation = replayNavigationPreferences(listeningContext)
        val marker = report.identity
        val seen = navigation.getString("seen_crash", null)
        if (marker != null && marker != seen) {
            navigation.edit().putString("seen_crash", marker).apply()
            if (seen != report.legacyIdentity && seen != report.forClipboard().hashCode().toString()) {
                startupCrash = true
            }
        }
        crashChecked = true
    }
    val webController = rememberYouTubeWebController()
    val activity = LocalActivity.current
    val latestVideoParent by rememberUpdatedState(videoOpened)
    val latestTv by rememberUpdatedState(isTv)
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, viewModel) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    viewModel.setAppVisible(true)
                    featureUsageScope.launch { ReplayFeatureUsage.onOpen(listeningContext) }
                }
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    webController.pause()
                    viewModel.setAppVisible(false)
                    if (returnToEnglishOnStop(latestVideoParent, latestTv, activity?.isChangingConfigurations == true)) {
                        // Returning from Android Home or recents must show the real English root.
                        viewModel.selectLearningWord(null)
                        openOverviewPage()
                    }
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); viewModel.setAppVisible(false) }
    }
    val pronouncer = rememberWordPronouncer()
    BindPhraseActions(
        state,
        webController,
        pronouncer,
        viewModel::translateSubtitleText,
        meaningInSentence = { tap -> viewModel.meaningInContext(tap) },
        ankiCard = viewModel::ankiCard,
        quickSave = { tap, meaning ->
            // Uses the same SavedWord record and video context as the regular word card.
            viewModel.saveWord(
                selection = viewModel.learningSelectionForQuickSave(tap),
                meaning = meaning,
                online = true,
            )
        },
    )
    BindLineSoundReplay(webController, state.activeVideoId.takeUnless { state.liveFallback })
    val studyRunner = rememberStudyPlaybackRunner(webController, state)
    DisposableEffect(studyRunner, viewModel) {
        studyRunner.liveState = { viewModel.state.value }
        studyRunner.onSteeringChanged = viewModel::setStudySteering
        onDispose {
            studyRunner.liveState = null
            studyRunner.onSteeringChanged = null
            StudyOffScreen.steering = false
        }
    }
    // The dictionary persists its own active tab; only explicit new links select an initial word.
    var expandedDictionaryWord by remember { mutableStateOf<String?>(null) }
    // The no-captions card's "Add a free Gemini key" opens Settings → AI assistant.
    var aiSettingsRequestId by remember { mutableLongStateOf(0L) }
    // The word card's More → Word card settings opens Settings → Word learning.
    var wordSettingsRequestId by remember { mutableLongStateOf(0L) }
    val aiAssistantHost = LocalAiAssistant.current
    val aiSubtitleActions =
        remember(viewModel, aiAssistantHost) {
            AiSubtitleActions(
                make = viewModel::makeAiSubtitles,
                openAiSettings = { aiSettingsRequestId++ },
                // Without a Gemini key and nothing free to try, it opens Settings → AI assistant.
                useTranscript = {
                    val keyReady =
                        aiAssistantHost
                            ?.controller
                            ?.state
                            ?.value
                            ?.let(::geminiReady) == true
                    if (!viewModel.useAiTranscript(keyReady)) aiSettingsRequestId++
                },
                closeSuggestion = viewModel::closeAiTranscriptSuggestion,
                videoOpen = { viewModel.state.value.activeVideoId != null },
            )
        }
    val wholeTranscript =
        remember(viewModel) {
            WholeTranscriptAccess(
                viewModel.wholeTranscript,
                viewModel.transcriptExport,
            ) { viewModel.videoTitle(viewModel.state.value.activeVideoId) }
        }

    DualSubTheme {
        if (!state.onboardingCompleted) {
            LanguageSetupScreen(onComplete = viewModel::completeOnboarding, onSkip = viewModel::skipOnboarding)
        } else if (!state.guideCompleted) {
            GuideScreen(onFinish = viewModel::completeGuide)
        } else if (!state.dailyGoalPromptCompleted) {
            DailyGoalSetupScreen(onFinish = viewModel::completeDailyGoalPrompt)
        } else if (listeningStore != null && ((videoOpened && resumePage != "overview") || resumePage == "settings")) {
            CompositionLocalProvider(
                LocalLineLoop provides studyRunner.lineLoop,
                LocalDictation provides studyRunner.dictation,
                LocalAiSubtitleActions provides aiSubtitleActions,
                LocalWholeTranscript provides wholeTranscript,
                LocalCaptionVocabularyStore provides listeningStore,
            ) {
                DualSubExperience(
                    state = state,
                    renderPlayer = resumePage != "settings",
                    onCloseSettings = { returnFromPage() },
                    webController = webController,
                    onVocabulary = {
                        viewModel.selectLearningWord(null)
                        webController.pause()
                        resumePage = "vocabulary"
                    },
                    onListening = {
                        viewModel.selectLearningWord(null)
                        webController.pause()
                        clearReplayListeningPage(listeningContext)
                        listeningFromShortcut = false
                        listeningFromOverview = false
                        resumePage = "listening"
                    },
                    onListeningPractice = {
                        viewModel.selectLearningWord(null)
                        webController.pause()
                        listeningFromShortcut = true
                        listeningFromOverview = false
                        resumePage = "listening"
                    },
                    onEnglishOverview = {
                        viewModel.selectLearningWord(null)
                        webController.pause()
                        listeningFromShortcut = false
                        listeningFromOverview = true
                        openOverviewPage()
                    },
                    onTranslate = {
                        viewModel.selectLearningWord(null)
                        webController.pause()
                        resumePage = "translate"
                    },
                    onProgress = {
                        viewModel.selectLearningWord(null)
                        webController.pause()
                        resumePage = "progress"
                    },
                    onAutoPronounceChange = viewModel::setAutoPronounce,
                    playerMode = playerMode,
                    effectivePlayerMode = effectivePlayerMode,
                    onPlayerModeChange = onPlayerModeChange,
                    externalSettingsRequestId = externalSettingsRequestId,
                    aiSettingsRequestId = aiSettingsRequestId,
                    wordSettingsRequestId = wordSettingsRequestId,
                    fullscreenLearningOverlay = fullscreenLearningOverlay,
                    onNavigationVisibilityChange = onNavigationVisibilityChange,
                    onPageChanged = viewModel::onYouTubePageChanged,
                    onPlaybackSecond = studyRunner.afterSecond(viewModel::onWebPlaybackSecond),
                    onPlaybackPaused = studyRunner.afterPaused(viewModel::onWebPlaybackPaused),
                    onShowSubtitles = { viewModel.reopenSubtitles() },
                    onHideSubtitles = viewModel::closeSubtitles,
                    onRetry = viewModel::retryCaptions,
                    onSourceChange = { choice ->
                        if (choice == AI_TRANSCRIPT_CHOICE) aiSubtitleActions.useTranscript() else viewModel.setSourcePreference(choice)
                    },
                    onTargetChange = viewModel::setTargetLanguage,
                    onThirdLineChange = viewModel::setThirdLine,
                    onCaptionVisibilityChange = viewModel::setCaptionVisibility,
                    onFontScaleChange = viewModel::setFontScale,
                    onPortraitPanelOffsetFractionChange = viewModel::setPortraitPanelOffsetFraction,
                    onResetPortraitPanelPosition = viewModel::resetPortraitPanelPosition,
                    onLandscapeSplitChange = viewModel::setLandscapeSplitEnabled,
                    onOriginalColorChange = viewModel::setOriginalSubtitleColor,
                    onTranslatedColorChange = viewModel::setTranslatedSubtitleColor,
                    onHighlightColorChange = viewModel::setHighlightColor,
                    onWordHighlightChange = viewModel::setWordHighlightEnabled,
                    onCustomColorsChange = viewModel::setCustomColorsEnabled,
                    onCaptionFormatChange = viewModel::setCaptionFormat,
                    onTranslationPositionChange = viewModel::setTranslationPosition,
                    onTranscriptFollowChange = viewModel::setTranscriptFollow,
                    lockOverlayToVideo = state.lockOverlayToVideo,
                    onLockOverlayToVideoChange = viewModel::setLockOverlayToVideo,
                    preloadModelsEnabled = state.preloadModelsEnabled,
                    onPreloadModelsChange = viewModel::setPreloadModelsEnabled,
                    naturalSubtitlesEnabled = state.naturalSubtitlesEnabled,
                    onNaturalSubtitlesChange = viewModel::setNaturalSubtitlesEnabled,
                    onHideSoundCuesChange = viewModel::setHideSoundCues,
                    wordLearningEnabled = state.wordLearningEnabled,
                    onWordLearningChange = viewModel::setWordLearningEnabled,
                    wordLearningTarget = state.wordLearningTarget,
                    onWordLearningTargetChange = viewModel::setWordLearningTarget,
                    wordLearningActiveOnly = state.wordLearningActiveOnly,
                    onWordLearningActiveOnlyChange = viewModel::setWordLearningActiveOnly,
                    tapToLearnEnabled = state.tapToLearnEnabled,
                    onTapToLearnChange = viewModel::setTapToLearnEnabled,
                    onWordClick = viewModel::selectLearningWord,
                    onResetSettings = viewModel::resetAllSettings,
                    tabActions = remember(viewModel) { browserTabActions(viewModel) },
                    onOpenVideo = { videoId -> viewModel.acceptSharedText("https://m.youtube.com/watch?v=$videoId") },
                )
            }
        }
        if (!videoOpened || resumePage == "settings" || resumePage == "overview") {
            AppUpdateDialogHost()
            AppNoticesHost()
        }
        // A setup link from the landing site or a chat asks before it changes anything.
        if (state.onboardingCompleted) PendingSetupDialog()
        // A newly recorded crash is reviewable before opening a potentially failing saved route.
        if (startupCrash) {
            CrashHistoryDialog(
                onDismiss = { startupCrash = false },
                onGoHome = { openOverviewPage(); expandedDictionaryWord = null; startupCrash = false },
            )
        }
        val restorePages = crashChecked && !startupCrash && state.onboardingCompleted &&
            state.guideCompleted && state.dailyGoalPromptCompleted
        // English home is a real root page. It does not host ListeningScreen or a player underneath.
        if (state.onboardingCompleted && state.guideCompleted && state.dailyGoalPromptCompleted && resumePage == "overview") {
            homeStateHolder.SaveableStateProvider("english-root") {
                com.kienhoang.dualsubreplay.listening.EnglishHomeScreen(
                    store = listeningStore, immersionDays = immersionDays, storeError = storeError,
                    onRetry = { loadRetry++ },
                    onVocabulary = {
                        ReplayFeatureUsage.record(listeningContext, ReplayFeature.DICTIONARY)
                        resumePage = "dictionary"
                    },
                    onCoreLesson = {
                        ReplayFeatureUsage.record(listeningContext, ReplayFeature.CORE_WORDS)
                        resumePage = "core360"
                    },
                    onRecall = {
                        ReplayFeatureUsage.record(listeningContext, ReplayFeature.RECALL)
                        listeningFromShortcut = true; listeningFromOverview = false; resumePage = "listening"
                    },
                    onReview = {
                        ReplayFeatureUsage.record(listeningContext, ReplayFeature.REVIEW)
                        listeningFromShortcut = false; listeningFromOverview = true; resumePage = "review"
                    },
                    onDetails = { listeningFromShortcut = false; listeningFromOverview = true; resumePage = "listening" },
                    onVideo = {
                        ReplayFeatureUsage.record(listeningContext, ReplayFeature.VIDEO)
                        openVideoPage()
                    },
                    onVideoStats = { resumePage = "progress" },
                    onSettings = { resumePage = "settings" },
                    onTranslate = {
                        ReplayFeatureUsage.record(listeningContext, ReplayFeature.TRANSLATE)
                        resumePage = "translate"
                    },
                    onFeatureUsage = { featureUsageOpen = true },
                )
            }
        }
        if (featureUsageOpen && resumePage == "overview") {
            ReplayFeatureUsageDialog(onClose = { featureUsageOpen = false })
        }
        if (restorePages && listeningStore == null && resumePage != "overview") {
            Column(Modifier.fillMaxSize().padding(20.dp)) {
                Text(if (storeError) "本地学习数据读取失败，原文件未删除。" else "正在打开本地学习资源…")
                if (storeError) TextButton(onClick = { loadRetry++ }) { Text("重试") }
                TextButton(onClick = { openOverviewPage() }) { Text("返回总览") }
            }
        }
        if (restorePages && resumePage == "youtube" && !isTv) {
            androidx.activity.compose.BackHandler(enabled = !navigationMenuOpen.collectAsStateWithLifecycle().value &&
                state.selectedLearningWord == null && !youtubeFullscreenActive.collectAsStateWithLifecycle().value) {
                webController.pause()
                openOverviewPage()
            }
        }
        if (restorePages && listeningStore != null && resumePage == "core360") {
            com.kienhoang.dualsubreplay.listening.Core360LessonDialog(listeningStore, onClose = { openOverviewPage() })
        }
        if (restorePages && listeningStore != null && resumePage == "dictionary") {
            DictionaryWorkspaceDialog(
                store = listeningStore,
                revision = 0,
                initialWord = expandedDictionaryWord,
                onClose = { expandedDictionaryWord = null; returnFromPage() },
            )
        } else if (restorePages && resumePage == "youtube") {
            state.selectedLearningWord?.let { selection ->
                SelectedWordDialog(
                    selection,
                    state,
                    savedWords,
                    viewModel,
                    webController,
                    pronouncer,
                    onExpand = { expandedDictionaryWord = it; resumePage = "dictionary" },
                    onOpenSettings = {
                        viewModel.selectLearningWord(null)
                        wordSettingsRequestId++
                    },
                )
            }
        }
        if (restorePages && resumePage == "vocabulary") {
            SavedWordsScreen(
                repository = viewModel.vocabulary,
                onOnline = { word ->
                    pronouncer.stop()
                    if (state.activeVideoId != word.videoId) {
                        word.videoId?.let { viewModel.acceptSharedText(VideoKeys.watchUrl(it)) }
                    }
                    webController.replayClip(word)
                },
                onPause = { webController.pause() },
                onDismiss = { returnFromPage() },
            )
        }
        if (restorePages && resumePage == "translate") {
            BilingualTranslateScreen(
                vocabulary = viewModel.vocabulary,
                onClose = { returnFromPage() },
            )
        }
        if (restorePages && listeningStore != null && listeningGitHub != null &&
            (resumePage == "listening" || resumePage == "review")) {
            val home = !videoOpened
            key(resumePage) {
                ListeningScreen(
                    store = listeningStore,
                    github = listeningGitHub,
                    vocabulary = viewModel.vocabulary,
                    startInRecall = listeningFromShortcut,
                    startInOverview = listeningFromOverview && resumePage != "review",
                    startInReview = resumePage == "review",
                    homeMode = home,
                    immersionDays = immersionDays,
                    onOpenVideo = { openVideoPage() },
                    onOpenVideoStats = { resumePage = "progress" },
                    onOpenTranslate = { resumePage = "translate" },
                    onOpenSettings = { resumePage = "settings" },
                    onClose = { returnFromPage() },
                )
            }
        }
        if (restorePages && resumePage == "progress") {
            ProgressScreen(
                repository = viewModel.immersion,
                savedWords = savedWords,
                goalMinutes = state.dailyGoalMinutes,
                onGoalChange = viewModel::setDailyGoal,
                onDismiss = { returnFromPage() },
            )
        }
    }
}

@Composable
private fun SelectedWordDialog(
    selection: com.kienhoang.dualsubreplay.data.LearningWordSelection,
    state: DualSubUiState,
    savedWords: List<com.kienhoang.dualsubreplay.data.SavedWord>,
    viewModel: AppViewModel,
    webController: YouTubeWebController,
    pronouncer: WordPronouncer,
    onExpand: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    androidx.compose.runtime.key(selection) {
        androidx.compose.runtime.DisposableEffect(selection) {
            onDispose { pronouncer.stop() }
        }
        // The word's voice and its line's other words are fetched while the card is read (lion737, #81).
        androidx.compose.runtime.LaunchedEffect(selection) {
            val words = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { lineSpokenWords(selection) }
            pronouncer.prepare(words, selection.wordLanguage)
        }
        val context = LocalContext.current
        val existingWord =
            savedWords.firstOrNull {
                it.id ==
                    com.kienhoang.dualsubreplay.data
                        .savedWordFrom(selection, "", false)
                        .id
            }
        val namedDecks =
            remember(savedWords) {
                com.kienhoang.dualsubreplay.data
                    .namedDecks(savedWords)
            }
        var deck by remember(selection) {
            mutableStateOf(
                if (existingWord !=
                    null
                ) {
                    existingWord.deck
                } else {
                    rememberedDeck(context, selection.wordLanguage)?.takeIf { it in namedDecks }
                },
            )
        }
        val englishWord = !selection.isPhrase && selection.wordLanguage.substringBefore('-').equals("en", ignoreCase = true)
        WordLearningDialog(
            selection = selection,
            existingWord = existingWord,
            deck = deck,
            namedDecks = namedDecks,
            onDeckChange = { deck = it },
            autoPronounce = state.autoPronounce && (!englishWord || state.playbackPaused),
            onTranslateWord = { viewModel.translateSelection(selection) },
            onMeaningInContext = { viewModel.meaningInContext(selection) },
            onSave = { meaning, online ->
                viewModel.saveWord(selection, meaning, online, deck)
                rememberDeck(context, selection.wordLanguage, deck)
            },
            onSpeak = {
                if (!englishWord) webController.pause()
                pronouncer.speak(spokenText(selection.token.text, selection.token.startIndex, selection.parts), selection.wordLanguage)
            },
            speechMessage = pronouncer.message,
            onSpeechSettings = if (pronouncer.showSpeechSettings) pronouncer::openSpeechSettings else null,
            onDismiss = { viewModel.selectLearningWord(null) },
            onOpenSettings = onOpenSettings,
            onExpandToWorkspace =
                if (englishWord) {
                    { onExpand(selection.token.baseForm?.takeIf { it.isNotBlank() } ?: selection.token.text) }
                } else {
                    null
                },
            learningEvidence = { if (englishWord) SubtitleWordEvidence(selection, savedWords) },
            onSpeakPart = { part ->
                webController.pause()
                pronouncer.speak(spokenWord(part.text, part.reading), selection.wordLanguage)
            },
        )
    }
}

@Composable
@Suppress("LongMethod")
private fun DualSubExperience(
    state: DualSubUiState,
    renderPlayer: Boolean = true,
    onCloseSettings: () -> Unit = {},
    webController: YouTubeWebController,
    onVocabulary: () -> Unit,
    onListening: () -> Unit,
    onListeningPractice: () -> Unit,
    onEnglishOverview: () -> Unit,
    onTranslate: () -> Unit,
    onProgress: () -> Unit,
    onAutoPronounceChange: (Boolean) -> Unit,
    playerMode: PlayerExperienceMode,
    effectivePlayerMode: PlayerExperienceMode = playerMode,
    onPlayerModeChange: (PlayerExperienceMode) -> Unit,
    externalSettingsRequestId: Long,
    aiSettingsRequestId: Long = 0L,
    wordSettingsRequestId: Long = 0L,
    fullscreenLearningOverlay: (@Composable BoxScope.() -> Unit)?,
    onNavigationVisibilityChange: (Boolean) -> Unit,
    onPageChanged: (String) -> Unit,
    onPlaybackSecond: (String, Float, LiveCaptionSample?, String) -> Unit,
    onPlaybackPaused: (String, Boolean) -> Unit,
    onShowSubtitles: () -> Unit,
    onHideSubtitles: () -> Unit,
    onRetry: () -> Unit,
    onSourceChange: (String) -> Unit,
    onTargetChange: (String) -> Unit,
    onThirdLineChange: (ThirdLineChoice) -> Unit = {},
    onCaptionVisibilityChange: (original: Boolean, visibility: CaptionVisibility) -> Unit = { _, _ -> },
    onFontScaleChange: (Float) -> Unit,
    onPortraitPanelOffsetFractionChange: (Float) -> Unit,
    onResetPortraitPanelPosition: () -> Unit,
    onLandscapeSplitChange: (Boolean) -> Unit,
    onOriginalColorChange: (String) -> Unit,
    onTranslatedColorChange: (String) -> Unit,
    onHighlightColorChange: (String) -> Unit,
    onWordHighlightChange: (Boolean) -> Unit,
    onCustomColorsChange: (Boolean) -> Unit,
    onCaptionFormatChange: (CaptionFormat) -> Unit,
    onTranslationPositionChange: (TranslationPosition) -> Unit = {},
    onTranscriptFollowChange: (TranscriptFollow) -> Unit = {},
    lockOverlayToVideo: Boolean = false,
    onLockOverlayToVideoChange: (Boolean) -> Unit = {},
    preloadModelsEnabled: Boolean = true,
    onPreloadModelsChange: (Boolean) -> Unit = {},
    naturalSubtitlesEnabled: Boolean = true,
    onNaturalSubtitlesChange: (Boolean) -> Unit = {},
    onHideSoundCuesChange: (Boolean) -> Unit = {},
    wordLearningEnabled: Boolean = true,
    onWordLearningChange: (Boolean) -> Unit = {},
    wordLearningTarget: String = DEFAULT_WORD_LEARNING_TARGET,
    onWordLearningTargetChange: (String) -> Unit = {},
    wordLearningActiveOnly: Boolean = true,
    onWordLearningActiveOnlyChange: (Boolean) -> Unit = {},
    tapToLearnEnabled: Boolean = true,
    onTapToLearnChange: (Boolean) -> Unit = {},
    onWordClick: (WordTap) -> Unit = {},
    onResetSettings: () -> Unit,
    tabActions: BrowserTabActions = BrowserTabActions(),
    onOpenVideo: (videoId: String) -> Unit = {},
) {
    // The assistant panel beside the app may pause, replay and change the speed of the page video.
    BindAiPlayerControls(webController)
    var showSettings by remember(renderPlayer) { mutableStateOf(!renderPlayer) }
    // Kept while the app runs, so the settings page reopens where it was (owner request 2026-10-31).
    val settingsPageMemory = remember { SettingsPageMemory() }
    var settingsJumpSection by remember { mutableStateOf<MoreSettingsSection?>(null) }
    val openLayoutSettings = {
        settingsJumpSection = MoreSettingsSection.LAYOUT
        showSettings = true
    }
    // Gear icons on the player open a small Subtitles popup (languages, Hide while playing); the sidebar opens the full page.
    var showQuickSettings by remember { mutableStateOf(false) }
    // Opened from the gear popup: every line of the video, search and export (25kiuo, #81, 2026-11-17).
    var showWholeTranscript by remember { mutableStateOf(false) }
    val openWholeTranscript =
        rememberWholeTranscriptOpener {
            showQuickSettings = false
            showWholeTranscript = true
        }
    val configuration = LocalConfiguration.current
    val context = LocalContext.current
    val layoutPreferences =
        remember(context) {
            context.getSharedPreferences("dual_sub_preferences", 0)
        }
    var landscapeVideoFraction by remember {
        mutableFloatStateOf(
            normalizeLandscapeVideoFraction(
                layoutPreferences.getFloat(
                    LANDSCAPE_VIDEO_FRACTION_PREFERENCE,
                    DEFAULT_LANDSCAPE_VIDEO_FRACTION,
                ),
            ),
        )
    }
    var splitContainerWidthPx by remember { mutableFloatStateOf(0f) }
    val splitDragState =
        rememberDraggableState { delta ->
            if (splitContainerWidthPx <= 0f) return@rememberDraggableState
            landscapeVideoFraction =
                normalizeLandscapeVideoFraction(
                    landscapeVideoFraction + delta / splitContainerWidthPx,
                )
        }
    val nativeDialogVisible by youtubeNativeDialogVisible.collectAsStateWithLifecycle()
    val playerFrame by youtubePlayerFrame.collectAsStateWithLifecycle()
    val tracksVisible = state.tracksVisible()
    // The TV layout opens on TV home and always keeps the panel beside the video.
    val tvLayout = LocalTvLayout.current
    var tvHomeShown by rememberSaveable { mutableStateOf(true) }
    val sideBySide =
        tracksVisible && !nativeDialogVisible &&
            shouldUseLandscapeSplit(
                splitEnabled = landscapeSplitWanted(state.landscapeSplitEnabled, tvLayout),
                subtitlePanelVisible = state.subtitlePanelVisible,
                hasActiveVideo = state.activeVideoId != null,
                orientation = configuration.orientation,
            )
    val contentInsets =
        if (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            WindowInsets(0, 0, 0, 0)
        } else {
            WindowInsets.safeDrawing
        }
    val liveCaptionCaptureEnabled = shouldCaptureCaptionsForPresentation(state, effectivePlayerMode)

    LaunchedEffect(externalSettingsRequestId) {
        if (externalSettingsRequestId > 0L) showQuickSettings = true
    }
    OnSettingsRequest(aiSettingsRequestId) {
        settingsJumpSection = MoreSettingsSection.AI_ASSISTANT
        showSettings = true
    }
    OnSettingsRequest(wordSettingsRequestId) {
        settingsJumpSection = MoreSettingsSection.WORD_LEARNING
        showSettings = true
    }
    // Settings → Beta → Bilibili, first time on: Bilibili opens in a new tab at once (owner pick 2026-11-17).
    OpenBetaSiteWhenFirstOn(tabActions.openSite) { showSettings = false }
    val differentTabAccounts by rememberDifferentTabAccounts()
    val snackbars = remember { SnackbarHostState() }
    val pageTabActions = rememberPageTabActions(tabActions, state.browserTabs, snackbars)

    if (renderPlayer) {
    AppNavigation(
        onPractice = onVocabulary,
        onListening = onListening,
        onTranslate = onTranslate,
        onProgress = onProgress,
        onSettings = { showSettings = true },
        onVisibilityChange = onNavigationVisibilityChange,
        tabs = state.browserTabs,
        differentTabAccounts = differentTabAccounts,
        tabActions = tabActions,
    ) { menuButton ->
        Scaffold(contentWindowInsets = contentInsets, snackbarHost = { SnackbarHost(snackbars) }, topBar = {
            Surface {
                Row(Modifier.fillMaxWidth().statusBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
                    menuButton()
                    if (!tvLayout) {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            TextButton(
                                onClick = onListeningPractice,
                                modifier = Modifier.weight(1f).height(40.dp).testTag("quick_listening_recall"),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 2.dp),
                                colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                            ) { Text("练习", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                            TextButton(
                                onClick = onTranslate,
                                modifier = Modifier.weight(1f).height(40.dp).testTag("quick_bilingual_translate"),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 2.dp),
                                colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = MaterialTheme.colorScheme.onSurface,
                                ),
                            ) { Text("翻译", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                            TextButton(
                                onClick = onEnglishOverview,
                                modifier = Modifier.weight(1.35f).height(40.dp).testTag("quick_english_overview"),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 2.dp),
                                colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                ),
                            ) { Text("返回总览", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                        }
                    }
                    if (tvLayout) Spacer(Modifier.weight(1f))
                    else Spacer(Modifier.width(3.dp))
                    // Translation problems show here instead of interrupting the video: in the
                    // assistant panel when the assistant is on, otherwise in their own icon.
                    val tryGoogleAgain = LocalTranslationEngineActions.current?.tryGoogleAgain ?: {}
                    TopBarAssistantOrIssueButton(state, appProblems(state, tryGoogleAgain, onRetry), tryGoogleAgain, onRetry)
                }
            }
        }) { innerPadding ->
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding),
            ) {
                // Single call site on purpose: branching around SingleYouTubePage would
                // leave composition and destroy the persistent WebView on every rotation.
                // Only closing every tab, or opening a tab of another Google account, replaces it.
                Row(
                    Modifier
                        .fillMaxSize()
                        .onSizeChanged { splitContainerWidthPx = it.width.toFloat() },
                ) {
                    val activeTab = state.browserTabs.active
                    val account = effectiveTabAccount(activeTab, differentTabAccounts)
                    if (activeTab == null) {
                        EmptyTabsPage(
                            onOpenNewTab = { tabActions.openNew(MAIN_TAB_ACCOUNT) },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            onOpenSite = { url -> tabActions.openSite(url) },
                        )
                    } else {
                        key(account) {
                            CompositionLocalProvider(LocalBrowserTabId provides activeTab.id) {
                                SingleYouTubePage(
                                    initialUrl = state.browserUrl,
                                    navigationRequestId = state.browserNavigationRequestId,
                                    controller = webController,
                                    onPageChanged = onPageChanged,
                                    onPlaybackSecond = onPlaybackSecond,
                                    onPlaybackPaused = onPlaybackPaused,
                                    liveCaptionCaptureEnabled = liveCaptionCaptureEnabled,
                                    suppressPageCaptions =
                                        shouldSuppressNativeCaptions(
                                            state,
                                            liveCaptionCaptureEnabled,
                                            effectivePlayerMode,
                                        ),
                                    captionTrackTarget = captionTrackTarget(state),
                                    fullscreenOverlay = fullscreenLearningOverlay,
                                    modifier =
                                        Modifier
                                            .weight(if (sideBySide) landscapeVideoFraction else 1f)
                                            .fillMaxHeight()
                                            .testTag("youtube_web_app"),
                                    account = account,
                                    tabActions = pageTabActions,
                                )
                            }
                        }
                    }

                    if (sideBySide) {
                        LandscapeSplitDivider(
                            videoFraction = landscapeVideoFraction,
                            dragState = splitDragState,
                            onDragStopped = {
                                layoutPreferences
                                    .edit()
                                    .putFloat(
                                        LANDSCAPE_VIDEO_FRACTION_PREFERENCE,
                                        landscapeVideoFraction,
                                    ).apply()
                            },
                        )
                        SideSubtitlePanel(
                            state = state,
                            modifier =
                                Modifier
                                    .weight(1f - landscapeVideoFraction)
                                    .fillMaxHeight()
                                    .testTag("subtitle_timeline"),
                            onHide = onHideSubtitles,
                            onSettings = { showQuickSettings = true },
                            onLongPressSettings = openLayoutSettings,
                            onRetry = onRetry,
                            onWordClick = onWordClick,
                            onReplay = { segment ->
                                webController.replayFrom(segment.startMs / 1_000f)
                            },
                        )
                    }
                }

                if (tracksVisible && !nativeDialogVisible && !sideBySide && state.activeVideoId != null && state.subtitlePanelVisible) {
                    val panelContent: @Composable (Modifier) -> Unit = { panelModifier ->
                        SubtitlePanel(
                            state = state,
                            modifier = panelModifier.testTag("subtitle_timeline"),
                            onHide = onHideSubtitles,
                            onSettings = { showQuickSettings = true },
                            onLongPressSettings = openLayoutSettings,
                            onRetry = onRetry,
                            onWordClick = onWordClick,
                            onReplay = { segment ->
                                webController.replayFrom(segment.startMs / 1_000f)
                            },
                        )
                    }
                    if (configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
                        PortraitSubtitlePanelLayout(
                            playerFrame = playerFrame,
                            offsetFraction = state.portraitPanelOffsetFraction,
                            content = panelContent,
                        )
                    } else {
                        panelContent(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .fillMaxHeight(0.60f),
                        )
                    }
                } else if (
                    !nativeDialogVisible && !sideBySide &&
                    state.activeVideoId != null &&
                    effectivePlayerMode == PlayerExperienceMode.TRANSCRIPT_PANEL
                ) {
                    MovableSubtitleFab(onClick = { if (tracksVisible) onShowSubtitles() else showSettings = true })
                }
            }
        }
    }
    TvLayer(
        state = state,
        webController = webController,
        homeShown = tvHomeShown,
        onHomeShownChange = { tvHomeShown = it },
        actions = TvLayerActions(onOpenVideo, tabActions, onShowSubtitles, onVocabulary, onProgress) { showSettings = true },
    )
    }
    if (showQuickSettings && renderPlayer) {
        QuickLanguageSettingsDialog(
            sourcePreference = sourceChoiceSelection(state),
            targetLanguage = state.targetLanguage,
            recentTargetLanguages = state.recentTargetLanguages,
            availableSourceLanguages = state.availableSourceLanguages,
            onSourceChange = onSourceChange,
            onTargetChange = onTargetChange,
            thirdLine = state.thirdLine,
            onThirdLineChange = onThirdLineChange,
            translatedVisibility = state.translatedVisibility,
            onCaptionVisibilityChange = onCaptionVisibilityChange,
            onOpenAllSettings = {
                showQuickSettings = false
                showSettings = true
            },
            onOpenWholeTranscript = openWholeTranscript,
            onDismiss = { showQuickSettings = false },
        )
    }
    if (showWholeTranscript) {
        PlayerWholeTranscript(state, onJump = { segment -> webController.replayFrom(segment.startMs / 1_000f) }) {
            showWholeTranscript = false
        }
    }
    if (showSettings) {
        SubtitleSettingsDialog(
            autoPronounce = state.autoPronounce,
            onAutoPronounceChange = onAutoPronounceChange,
            sourcePreference = sourceChoiceSelection(state),
            targetLanguage = state.targetLanguage,
            recentTargetLanguages = state.recentTargetLanguages,
            availableSourceLanguages = state.availableSourceLanguages,
            fontScale = state.fontScale,
            portraitPanelOffsetFraction = state.portraitPanelOffsetFraction,
            onPortraitPanelOffsetFractionChange = onPortraitPanelOffsetFractionChange,
            onResetPortraitPanelPosition = onResetPortraitPanelPosition,
            landscapeSplitEnabled = state.landscapeSplitEnabled,
            playerMode = playerMode,
            originalColorKey = state.originalColorKey,
            translatedColorKey = state.translatedColorKey,
            highlightColorKey = state.highlightColorKey,
            wordHighlightEnabled = state.wordHighlightEnabled,
            customColorsEnabled = state.customColorsEnabled,
            captionFormat = state.captionFormat,
            translationPosition = state.translationPosition,
            onTranslationPositionChange = onTranslationPositionChange,
            transcriptFollow = state.transcriptFollow,
            onTranscriptFollowChange = onTranscriptFollowChange,
            lockOverlayToVideo = state.lockOverlayToVideo,
            onLockOverlayToVideoChange = onLockOverlayToVideoChange,
            preloadModelsEnabled = state.preloadModelsEnabled,
            onPreloadModelsChange = onPreloadModelsChange,
            naturalSubtitlesEnabled = state.naturalSubtitlesEnabled,
            onNaturalSubtitlesChange = onNaturalSubtitlesChange,
            hideSoundCues = state.hideSoundCues,
            onHideSoundCuesChange = onHideSoundCuesChange,
            onlineTranslation = state.onlineTranslationSettings(),
            wordLearningEnabled = state.wordLearningEnabled,
            onWordLearningChange = onWordLearningChange,
            wordLearningTarget = state.wordLearningTarget,
            onWordLearningTargetChange = onWordLearningTargetChange,
            wordLearningActiveOnly = state.wordLearningActiveOnly,
            onWordLearningActiveOnlyChange = onWordLearningActiveOnlyChange,
            tapToLearnEnabled = state.tapToLearnEnabled,
            onTapToLearnChange = onTapToLearnChange,
            onSourceChange = onSourceChange,
            onTargetChange = onTargetChange,
            thirdLine = state.thirdLine,
            onThirdLineChange = onThirdLineChange,
            onFontScaleChange = onFontScaleChange,
            onLandscapeSplitChange = onLandscapeSplitChange,
            onPlayerModeChange = onPlayerModeChange,
            onOriginalColorChange = onOriginalColorChange,
            onTranslatedColorChange = onTranslatedColorChange,
            onHighlightColorChange = onHighlightColorChange,
            onWordHighlightChange = onWordHighlightChange,
            onCustomColorsChange = onCustomColorsChange,
            onCaptionFormatChange = onCaptionFormatChange,
            onResetSettings = {
                showSettings = false
                settingsJumpSection = null
                onResetSettings()
                if (!renderPlayer) onCloseSettings()
            },
            pageMemory = settingsPageMemory,
            jumpToSection = settingsJumpSection,
            onDismiss = {
                showSettings = false
                settingsJumpSection = null
                if (!renderPlayer) onCloseSettings()
            },
        )
    }
}

/** Runs [open] for each new [requestId] above 0, such as the no-captions card's "Add a free Gemini key" or the word card's Word card settings. */
@Composable
private fun OnSettingsRequest(
    requestId: Long,
    open: () -> Unit,
) {
    LaunchedEffect(requestId) {
        if (requestId > 0L) open()
    }
}

@Composable
private fun SubtitlePanel(
    state: DualSubUiState,
    modifier: Modifier,
    onHide: () -> Unit,
    onSettings: () -> Unit,
    onRetry: () -> Unit,
    onWordClick: (WordTap) -> Unit = {},
    onReplay: (SubtitleSegment) -> Unit,
    onLongPressSettings: () -> Unit = onSettings,
) {
    var panelOffsetY by remember { mutableFloatStateOf(0f) }
    var panelHeightPx by remember { mutableFloatStateOf(0f) }
    val minimumDismissDistancePx = with(LocalDensity.current) { 72.dp.toPx() }
    val scope = rememberCoroutineScope()
    val dragState =
        rememberDraggableState { delta ->
            val maximum = panelHeightPx.takeIf { it > 0f } ?: Float.MAX_VALUE
            panelOffsetY = (panelOffsetY + delta).coerceIn(0f, maximum)
        }
    val headerDragModifier =
        Modifier
            .testTag("subtitle_panel_drag_handle")
            .draggable(
                state = dragState,
                orientation = Orientation.Vertical,
                onDragStopped = { velocity ->
                    val hide =
                        shouldHideSubtitlePanel(
                            dragOffsetPx = panelOffsetY,
                            panelHeightPx = panelHeightPx,
                            velocityPxPerSecond = velocity,
                            minimumDistancePx = minimumDismissDistancePx,
                        )
                    scope.launch {
                        val target = if (hide) panelHeightPx.coerceAtLeast(panelOffsetY) else 0f
                        animate(
                            initialValue = panelOffsetY,
                            targetValue = target,
                            animationSpec = tween(durationMillis = if (hide) 160 else 220),
                        ) { value, _ -> panelOffsetY = value }
                        if (hide) onHide()
                    }
                },
            )

    Surface(
        modifier =
            modifier
                .onSizeChanged { panelHeightPx = it.height.toFloat() }
                .offset { IntOffset(0, panelOffsetY.roundToInt()) }
                .shadow(18.dp, RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)),
        shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        tonalElevation = 8.dp,
    ) {
        Column(Modifier.fillMaxSize()) {
            Column(headerDragModifier) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier =
                            Modifier
                                .width(36.dp)
                                .height(4.dp),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.outline,
                    ) {}
                }

                Row(
                    modifier = Modifier.fillMaxWidth().height(52.dp).padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.ClosedCaption,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        // The logo's gradient (owner pick 2026-11-21); the plain accent for other accents.
                        modifier = Modifier.size(20.dp).brandTint(brandColors()),
                    )
                    Spacer(Modifier.size(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = sourceDescription(state),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = state.statusMessage ?: stringResource(R.string.player_tap_paragraph_to_replay),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ComprehensionChip()
                    PanelSettingsButton(onClick = onSettings, onLongClick = onLongPressSettings, size = 48.dp, iconSize = 24.dp)
                    IconButton(onClick = onHide) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = stringResource(R.string.player_hide_dual_subtitles),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Box(Modifier.fillMaxWidth().weight(1f)) {
                when {
                    state.liveFallback -> LiveSubtitlePanel(state, onRetry, onWordClick)
                    state.errorMessage != null -> CompactErrorPanel(state.errorMessage, onRetry)
                    state.segments.isEmpty() -> CompactLoadingPanel(state.statusMessage ?: stringResource(R.string.player_loading_captions))
                    else -> TimelineWithAiTranscriptBanner(state, onWordClick, onReplay)
                }
            }
        }
    }
}

/** The transcript, with the song lyrics card or the AI transcript's progress above it when there is one. */
@Composable
private fun TimelineWithAiTranscriptBanner(
    state: DualSubUiState,
    onWordClick: (WordTap) -> Unit,
    onReplay: (SubtitleSegment) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        AiTranscriptBanner(state)
        Box(Modifier.fillMaxWidth().weight(1f)) { TranslatedSubtitleTimeline(state, onWordClick, onReplay) }
    }
}

internal fun shouldHideSubtitlePanel(
    dragOffsetPx: Float,
    panelHeightPx: Float,
    velocityPxPerSecond: Float,
    minimumDistancePx: Float,
): Boolean {
    val distanceThreshold = max(minimumDistancePx, panelHeightPx * 0.18f)
    return dragOffsetPx >= distanceThreshold || velocityPxPerSecond >= 1_500f
}

/**
 * Landscape split keeps the persistent WebView beside the dual-subtitle panel.
 * The divider is user-resizable and the chosen video width is remembered.
 */
internal fun shouldUseLandscapeSplit(
    splitEnabled: Boolean,
    subtitlePanelVisible: Boolean,
    hasActiveVideo: Boolean,
    orientation: Int,
): Boolean =
    splitEnabled &&
        subtitlePanelVisible &&
        hasActiveVideo &&
        orientation == Configuration.ORIENTATION_LANDSCAPE

internal const val LANDSCAPE_VIDEO_FRACTION_PREFERENCE = "landscape_video_fraction"
internal const val DEFAULT_LANDSCAPE_VIDEO_FRACTION = 0.75f
internal const val MIN_LANDSCAPE_VIDEO_FRACTION = 0.65f
internal const val MAX_LANDSCAPE_VIDEO_FRACTION = 0.85f

internal fun normalizeLandscapeVideoFraction(value: Float): Float =
    if (value.isFinite()) {
        value.coerceIn(MIN_LANDSCAPE_VIDEO_FRACTION, MAX_LANDSCAPE_VIDEO_FRACTION)
    } else {
        DEFAULT_LANDSCAPE_VIDEO_FRACTION
    }

@Composable
private fun LandscapeSplitDivider(
    videoFraction: Float,
    dragState: androidx.compose.foundation.gestures.DraggableState,
    onDragStopped: () -> Unit,
) {
    val splitState = stringResource(R.string.player_video_split_state, (videoFraction * 100).roundToInt())
    Box(
        modifier =
            Modifier
                .width(12.dp)
                .fillMaxHeight()
                .semantics {
                    stateDescription = splitState
                }.testTag("landscape_split_divider")
                .draggable(
                    state = dragState,
                    orientation = Orientation.Horizontal,
                    onDragStopped = { onDragStopped() },
                ),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.width(3.dp).height(64.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.outline,
        ) {}
    }
}

internal const val SIDE_PANEL_SWIPE_VELOCITY_THRESHOLD = 1_500f

internal fun shouldCollapseSidePanel(
    dragOffsetPx: Float,
    velocityPxPerSecond: Float,
    minimumDistancePx: Float,
): Boolean =
    dragOffsetPx >= minimumDistancePx ||
        velocityPxPerSecond >= SIDE_PANEL_SWIPE_VELOCITY_THRESHOLD

@Composable
private fun SideSubtitlePanel(
    state: DualSubUiState,
    modifier: Modifier,
    onHide: () -> Unit,
    onSettings: () -> Unit,
    onRetry: () -> Unit,
    onWordClick: (WordTap) -> Unit = {},
    onReplay: (SubtitleSegment) -> Unit,
    onLongPressSettings: () -> Unit = onSettings,
) {
    var panelOffsetX by remember { mutableFloatStateOf(0f) }
    var panelWidthPx by remember { mutableFloatStateOf(0f) }
    val minimumDismissDistancePx = with(LocalDensity.current) { 72.dp.toPx() }
    val scope = rememberCoroutineScope()
    val dragState =
        rememberDraggableState { delta ->
            val maximum = panelWidthPx.takeIf { it > 0f } ?: Float.MAX_VALUE
            panelOffsetX = (panelOffsetX + delta).coerceIn(0f, maximum)
        }
    val headerDragModifier =
        Modifier
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                onDragStopped = { velocity ->
                    val hide =
                        shouldCollapseSidePanel(
                            dragOffsetPx = panelOffsetX,
                            velocityPxPerSecond = velocity,
                            minimumDistancePx = minimumDismissDistancePx,
                        )
                    scope.launch {
                        val target = if (hide) panelWidthPx.coerceAtLeast(panelOffsetX) else 0f
                        animate(
                            initialValue = panelOffsetX,
                            targetValue = target,
                            animationSpec = tween(durationMillis = if (hide) 160 else 220),
                        ) { value, _ -> panelOffsetX = value }
                        if (hide) onHide()
                    }
                },
            )

    Surface(
        modifier =
            modifier
                .onSizeChanged { panelWidthPx = it.width.toFloat() }
                .offset { IntOffset(panelOffsetX.roundToInt(), 0) },
        shape = RectangleShape,
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        tonalElevation = 8.dp,
    ) {
        Column(Modifier.fillMaxSize()) {
            Column(headerDragModifier) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(44.dp).padding(start = 10.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.ClosedCaption,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        // The logo's gradient (owner pick 2026-11-21); the plain accent for other accents.
                        modifier = Modifier.size(20.dp).brandTint(brandColors()),
                    )
                    Spacer(Modifier.size(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = sourceDescription(state),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = state.statusMessage ?: stringResource(R.string.player_tap_paragraph_to_replay),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ComprehensionChip()
                    PanelSettingsButton(onClick = onSettings, onLongClick = onLongPressSettings, size = 36.dp, iconSize = 20.dp)
                    IconButton(onClick = onHide, modifier = Modifier.size(36.dp)) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = stringResource(R.string.player_hide_dual_subtitles),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            when {
                state.liveFallback -> LiveSubtitlePanel(state, onRetry, onWordClick)
                state.errorMessage != null -> CompactErrorPanel(state.errorMessage, onRetry)
                state.segments.isEmpty() -> CompactLoadingPanel(state.statusMessage ?: stringResource(R.string.player_loading_captions))
                else -> TimelineWithAiTranscriptBanner(state, onWordClick, onReplay)
            }
        }
    }
}

@Composable
internal fun SubtitleTimeline(
    state: DualSubUiState,
    onWordClick: (WordTap) -> Unit = {},
    onReplay: (SubtitleSegment) -> Unit,
    dictation: DictationState? = null,
) {
    // When the panel is recreated after being closed, start the lazy list at the
    // current transcript row instead of item 0. This prevents long videos from
    // visibly walking through hundreds of rows before catching up.
    val initialItemIndex =
        state.currentIndex
            .coerceAtLeast(0)
            .coerceAtMost(state.segments.lastIndex.coerceAtLeast(0))
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialItemIndex)
    val browsing = rememberLearnerBrowsing(listState)
    val centre = state.transcriptFollow == TranscriptFollow.CENTER
    FollowPlayingRow(listState, state, browsing, centre)

    KeepActiveRowOnScreen(listState, state.currentIndex)
    PrepareUpcomingTokens(
        segments = state.segments,
        currentIndex = state.currentIndex,
        languageCode = state.resolvedSourceLanguage ?: state.sourcePreference,
        enabled = state.wordLearningEnabled,
    )

    // TV layout: OK on a line opens its words (no touch to select them), and text is larger.
    val tvLayout = LocalTvLayout.current
    // Dictation hides each line until it is revealed; on TV (no box to type in) it acts like Listen first.
    val hiding = dictation?.takeIf { !tvLayout && state.dictationInPanel() }
    val showOriginal = if (hiding != null) state.originalVisibility != CaptionVisibility.NEVER else state.showOriginal()
    val showTranslation = if (hiding != null) state.translatedVisibility != CaptionVisibility.NEVER else state.showTranslation()
    val sourceLanguage = state.resolvedSourceLanguage ?: state.sourcePreference
    val activeWordIndex = if (state.wordHighlightEnabled) state.activeWordIndex else -1
    var tvLine by remember { mutableStateOf<SubtitleSegment?>(null) }
    // Study tools → Loop button on the playing line (off by default); not on TV, where OK opens a line's words.
    val lineLoop = LocalLineLoop.current?.takeIf { !tvLayout && rememberStudySettings().value.loopButton }
    val activeRowFocus = remember { FocusRequester() }
    val fontScale = if (tvLayout) state.fontScale * TV_TEXT_SCALE else state.fontScale
    BindTvPanelFocus(tvLayout, activeRowFocus, state.currentIndex)
    val onLight = appThemeIsLight()
    val originalColor = effectiveOriginalColor(state, onLight)
    val translatedColor = effectiveTranslatedColor(state, onLight)
    val highlightColor = effectiveHighlightColor(state, onLight)
    Box(Modifier.fillMaxSize().onFocusChanged { if (tvLayout) TvRemoteKeys.panelFocused = it.hasFocus }) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding =
                androidx.compose.foundation.layout
                    .PaddingValues(6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            itemsIndexed(state.segments, key = { _, segment -> segment.id }) { index, segment ->
                val active = index == state.currentIndex
                val hidden = hiding != null && !hiding.isRevealed(DictationKey(state.activeVideoId, segment.id))
                CompactSubtitleCard(
                    hiddenHint = if (hidden) DictationCheck.hiddenDots(segment.originalText, sourceLanguage) else null,
                    segment = segment,
                    showOriginal = showOriginal,
                    showTranslation = showTranslation,
                    translationPosition = state.translationPosition,
                    active = active,
                    fontScale = fontScale,
                    onReplay = { if (tvLayout) tvLine = segment else onReplay(segment) },
                    focusModifier = if (active) Modifier.focusRequester(activeRowFocus) else Modifier,
                    // Only the active row draws the spoken word. Giving the others a constant lets them
                    // skip recomposition each time the highlighted word moves.
                    activeWordIndex = if (active) activeWordIndex else -1,
                    originalColor = originalColor,
                    translatedColor = translatedColor,
                    highlightColor = highlightColor,
                    wordLearningEnabled = state.wordLearningEnabled,
                    wordLearningTarget = state.wordLearningTarget,
                    wordLearningActiveOnly = state.wordLearningActiveOnly,
                    tapToLearnEnabled = state.tapToLearnEnabled,
                    resolvedSourceLanguage = sourceLanguage,
                    targetLanguage = state.targetLanguage,
                    isDownloadingTranslationModel = state.isDownloadingTranslationModel,
                    translationUnavailable = state.translationError != null,
                    onWordClick = onWordClick,
                    thirdText = if (showTranslation) state.thirdLineFor(segment) else null,
                    loop =
                        lineLoop?.let { loop ->
                            val looping = loop.lineId == segment.id
                            if (active || looping) LineLoopButton(looping) { loop.toggle(segment.id) } else null
                        },
                )
            }
        }
        JumpBackPill(
            listState = listState,
            target = state.currentIndex,
            startMs = state.segments.getOrNull(state.currentIndex)?.startMs,
            modifier = Modifier.align(Alignment.BottomCenter),
            browsing = browsing,
            centre = centre,
        )
    }
    tvLine?.let { TvLineWords(it, state.resolvedSourceLanguage ?: state.sourcePreference, onReplay, onWordClick) { tvLine = null } }
}

/**
 * Scrolls the transcript with playback: in the middle ([TranscriptFollow.CENTER]) every line
 * change, or (the default) only after a seek or once the playing row reaches the bottom.
 */
@Composable
private fun FollowPlayingRow(
    listState: LazyListState,
    state: DualSubUiState,
    browsing: State<Boolean>,
    centre: Boolean,
) {
    val previousIndex = remember { mutableIntStateOf(-1) }
    LaunchedEffect(state.currentIndex, state.segments.firstOrNull()?.id, centre) {
        val target = state.currentIndex
        if (target < 0) return@LaunchedEffect
        // IDs remain global when the local window shifts or jumps hours ahead.
        val globalIndex =
            state.segments
                .getOrNull(target)
                ?.id
                ?.toInt() ?: return@LaunchedEffect
        val lastIndex = previousIndex.intValue
        previousIndex.intValue = globalIndex
        if (listState.isScrollInProgress) {
            snapshotFlow { listState.isScrollInProgress }.first { !it }
        }
        if (listState.isScrollInProgress) return@LaunchedEffect
        val visibleItemIndices =
            snapshotFlow {
                listState.layoutInfo.visibleItemsInfo.map { it.index }
            }.first { it.isNotEmpty() }

        when {
            // First placement after opening/reopening should always be an instant
            // jump. Animating from row 0 is expensive and looks like a full-list
            // scroll on long videos.
            lastIndex < 0 && centre -> listState.centreRow(target, animate = false)
            lastIndex < 0 -> {
                listState.scrollToItem(target)
            }
            // Lyrics style: the playing line stays in the middle, except while the learner browses.
            centre -> {
                if (!browsing.value) {
                    listState.centreRow(target, animate = abs(globalIndex - lastIndex) <= SUBTITLE_INSTANT_SCROLL_DISTANCE)
                }
            }
            shouldFollowPlaybackSeek(lastIndex, globalIndex) -> {
                if (abs(globalIndex - lastIndex) > SUBTITLE_INSTANT_SCROLL_DISTANCE) {
                    listState.scrollToItem(target)
                } else {
                    listState.animateScrollToItem(target)
                }
            }
            shouldPromoteActiveSubtitle(target, visibleItemIndices) -> {
                listState.animateScrollToItem(target)
            }
        }
    }
}

/**
 * Lets the remote's ▼ on the video move focus to the playing line while the panel is shown. While
 * the video plays with focus in the panel, focus follows the playing line, so the panel's scrolling
 * never drops it.
 */
@Composable
private fun BindTvPanelFocus(
    tvLayout: Boolean,
    activeRowFocus: FocusRequester,
    currentIndex: Int,
) {
    if (!tvLayout) return
    DisposableEffect(activeRowFocus) {
        val focus = { runCatching { activeRowFocus.requestFocus() }.isSuccess }
        TvRemoteKeys.focusPanel = focus
        onDispose {
            if (TvRemoteKeys.focusPanel === focus) TvRemoteKeys.focusPanel = null
            TvRemoteKeys.panelFocused = false
        }
    }
    LaunchedEffect(currentIndex) {
        if (TvRemoteKeys.panelFocused) runCatching { activeRowFocus.requestFocus() }
    }
}

/**
 * Keeps the active row on screen when the layout changes under it rather than through a scroll:
 * the panel shrinking, or a pause revealing translations that make the rows above it taller.
 */
@Composable
private fun KeepActiveRowOnScreen(
    listState: LazyListState,
    target: Int,
) {
    LaunchedEffect(listState, target) {
        if (target < 0) return@LaunchedEffect
        var previousViewportHeight = 0
        var activeWasVisible = false
        var activeFitted = false
        snapshotFlow { listState.layoutInfo }.collect { layout ->
            val viewportHeight = layout.viewportSize.height
            val viewportShrank = previousViewportHeight > 0 && viewportHeight < previousViewportHeight
            previousViewportHeight = viewportHeight
            val viewportEnd = layout.viewportEndOffset - layout.afterContentPadding
            val active = layout.visibleItemsInfo.firstOrNull { it.index == target }
            val revealDelta = active?.let { revealScrollDelta(it.offset, it.size, 0, viewportEnd) }
            val scrolling = listState.isScrollInProgress
            // After a correction, act again only if the row fits now. A correction that could not
            // fit it must not answer its own layout change, or the list scrolls forever and the
            // main thread never gets back to drawing.
            when {
                !scrolling && activeFitted && revealDelta != null && revealDelta != 0 -> {
                    listState.scrollBy(revealDelta.toFloat())
                    activeFitted = listState.activeRowFits(target)
                }
                !scrolling && activeFitted && active == null -> {
                    val pushedDown = target > (layout.visibleItemsInfo.lastOrNull()?.index ?: -1)
                    listState.bringBackActiveRow(target, pushedDown, viewportEnd)
                    activeFitted = listState.activeRowFits(target)
                }
                !scrolling && viewportShrank && activeWasVisible && active == null -> {
                    listState.scrollToItem(target)
                    activeWasVisible = true
                }
                else -> {
                    activeWasVisible = active != null
                    activeFitted = revealDelta == 0
                }
            }
        }
    }
}

/**
 * The active row was pushed out in one frame. scrollToItem remeasures at once, so the row's size is
 * known before the next frame draws. A row pushed down then moves into the bottom slot, so the rows
 * above it stay readable.
 */
private suspend fun LazyListState.bringBackActiveRow(
    target: Int,
    pushedDown: Boolean,
    viewportEnd: Int,
) {
    scrollToItem(target)
    val row = layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
    if (pushedDown && row != null && row.size < viewportEnd) {
        val delta = bottomSlotScrollDelta(row.offset, row.size, viewportEnd)
        if (delta != 0) scrollBy(delta.toFloat())
    }
}

/**
 * Pixels to scroll so a row at [offset] with [size] ends at [viewportEnd]; negative moves it down.
 * It starts from where the row really is: scrollToItem puts a row at the top, except among the last
 * rows of the transcript, which cannot scroll that far and are already in the bottom slot.
 */
internal fun bottomSlotScrollDelta(
    offset: Int,
    size: Int,
    viewportEnd: Int,
): Int = offset + size - viewportEnd

/** Whether row [target] is laid out and wholly inside the list's viewport. */
private fun LazyListState.activeRowFits(target: Int): Boolean {
    val layout = layoutInfo
    val row = layout.visibleItemsInfo.firstOrNull { it.index == target } ?: return false
    return revealScrollDelta(row.offset, row.size, 0, layout.viewportEndOffset - layout.afterContentPadding) == 0
}

/**
 * Keeps earlier paragraphs on screen until the active paragraph reaches the
 * bottom-most visible slot. Seeking past the viewport also promotes the active
 * paragraph so playback can recover without leaving it off-screen.
 */
internal fun shouldPromoteActiveSubtitle(
    currentIndex: Int,
    visibleItemIndices: List<Int>,
): Boolean {
    if (currentIndex < 0 || visibleItemIndices.isEmpty()) return false
    return currentIndex >= visibleItemIndices.last()
}

/**
 * Pixels to scroll so a row at [offset] with [size] fits between [viewportStart] and [viewportEnd]:
 * 0 when it already fits, positive to scroll forward. The smallest move wins, so a row clipped at
 * the bottom ends in the bottom slot. A row taller than the viewport aligns its top.
 */
internal fun revealScrollDelta(
    offset: Int,
    size: Int,
    viewportStart: Int,
    viewportEnd: Int,
): Int =
    when {
        offset < viewportStart || size > viewportEnd - viewportStart -> offset - viewportStart
        offset + size > viewportEnd -> offset + size - viewportEnd
        else -> 0
    }

internal const val SUBTITLE_INSTANT_SCROLL_DISTANCE = 40

/**
 * Detects a playback jump (seek bar drag, rewind, replay tap) so the timeline
 * follows the active paragraph immediately instead of waiting for it to reach
 * the bottom of the panel.
 */
internal fun shouldFollowPlaybackSeek(
    previousIndex: Int,
    currentIndex: Int,
): Boolean {
    if (previousIndex < 0 || currentIndex < 0) return false
    return currentIndex < previousIndex || currentIndex - previousIndex > 1
}

@Composable
private fun CompactLoadingPanel(message: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(Modifier.size(34.dp), strokeWidth = 3.dp)
            Spacer(Modifier.height(10.dp))
            Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The transcript; translation problems show in the top-right icon ([TranslationIssueButton]). */
@Composable
internal fun TranslatedSubtitleTimeline(
    state: DualSubUiState,
    onWordClick: (WordTap) -> Unit,
    onReplay: (SubtitleSegment) -> Unit,
) {
    val dictation = (LocalDictation.current ?: remember { DictationState() }).takeIf { state.dictationInPanel() && !LocalTvLayout.current }
    if (dictation == null) {
        SubtitleTimeline(state, onWordClick = onWordClick, onReplay = onReplay)
        return
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
            SubtitleTimeline(state, onWordClick = onWordClick, onReplay = onReplay, dictation = dictation)
        }
        val line = rememberDictationLine(state)
        val next = line?.let { current -> state.segments.getOrNull(state.segments.indexOfFirst { it.id == current.id } + 1) }
        DictationBox(
            dictation = dictation,
            videoId = state.activeVideoId,
            line = line,
            nextLine = next,
            languageCode = state.resolvedSourceLanguage ?: state.sourcePreference,
            onPlayLine = onReplay,
        )
    }
}

@Composable
private fun CompactErrorPanel(
    message: String,
    onRetry: () -> Unit,
) {
    Box(Modifier.fillMaxSize().padding(18.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(message, color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onRetry) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Spacer(Modifier.size(5.dp))
                Text(stringResource(R.string.player_retry_captions))
            }
        }
    }
}

internal data class LanguageChoice(
    val code: String,
    val label: String,
)

@Composable
internal fun LanguagePickerDialog(
    title: String,
    choices: List<LanguageChoice>,
    selectedCode: String,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onChoice: (LanguageChoice) -> Unit,
    onDismiss: () -> Unit,
    testTagPrefix: String,
    recentCodes: List<String> = emptyList(),
) {
    val interfaceLocale = currentInterfaceLocale()
    val shownChoices =
        remember(choices, interfaceLocale) {
            choices.map { it to localizedLanguageLabel(it.code, it.label, interfaceLocale) }
        }
    val filteredChoices = shownChoices.filter { (choice, shown) -> languageChoiceMatches(choice, shown, searchQuery) }
    // Recent picks sit above the A-Z list for a quick switch; a search shows only the matches.
    val recentChoices =
        if (searchQuery.isBlank()) {
            recentCodes.mapNotNull { code ->
                shownChoices.firstOrNull { TranslationLanguages.targetCode(it.first.code) == TranslationLanguages.targetCode(code) }
            }
        } else {
            emptyList()
        }
    val selectedLabel = stringResource(R.string.player_language_selected)
    // On a TV the remote starts on the list: a focused search field would open the keyboard at once.
    val tvLayout = LocalTvLayout.current
    val firstRowFocus = remember { FocusRequester() }
    if (tvLayout) LaunchedEffect(Unit) { runCatching { firstRowFocus.requestFocus() } }

    @Composable
    fun ChoiceRow(
        choice: LanguageChoice,
        shown: String,
        tag: String,
        first: Boolean = false,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(if (tvLayout && first) Modifier.focusRequester(firstRowFocus) else Modifier)
                    .tvFocusRing()
                    .clickable { onChoice(choice) }
                    .testTag(tag)
                    .padding(horizontal = 8.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(shown, modifier = Modifier.weight(1f))
            if (TranslationLanguages.targetCode(choice.code) == TranslationLanguages.targetCode(selectedCode)) {
                Text(selectedLabel, style = MaterialTheme.typography.labelSmall)
            }
        }
    }

    @Composable
    fun GroupHeading(text: String) {
        Text(
            text,
            modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 2.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }

    // A TV remote reaches the Back button more easily than a corner X.
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { if (tvLayout) Text(title) else DialogTitle(title, onClose = onDismiss) },
        text = {
            Column {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    modifier = Modifier.fillMaxWidth().tvArrowsLeave().testTag("language_search"),
                    label = { Text(stringResource(R.string.player_search_languages)) },
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                val listMaxHeight = minOf(360.dp, LocalConfiguration.current.screenHeightDp.dp * 0.45f)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = listMaxHeight)) {
                    if (recentChoices.isNotEmpty()) {
                        item(key = "recent_heading") { GroupHeading(stringResource(R.string.player_recent_languages)) }
                        itemsIndexed(recentChoices, key = { _, item -> "recent_${item.first.code}" }) { index, (choice, shown) ->
                            ChoiceRow(choice, shown, "language_recent_${testTagPrefix}_${choice.code}", first = index == 0)
                        }
                        item(key = "all_heading") { GroupHeading(stringResource(R.string.player_all_languages)) }
                    }
                    itemsIndexed(filteredChoices, key = { _, item -> item.first.code }) { index, (choice, shown) ->
                        ChoiceRow(
                            choice,
                            shown,
                            "language_option_${testTagPrefix}_${choice.code}",
                            first =
                                index == 0 && recentChoices.isEmpty(),
                        )
                    }
                }
            }
        },
        confirmButton = { if (tvLayout) TextButton(onClick = onDismiss) { Text(stringResource(R.string.player_back)) } },
    )
}

/** Matches the shown (possibly localized) name, the English name, or the code, so either language finds it. */
internal fun languageChoiceMatches(
    choice: LanguageChoice,
    shownLabel: String,
    query: String,
): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    return listOfNotNull(shownLabel, choice.label, TranslationLanguages.find(choice.code)?.name, choice.code)
        .any { it.contains(needle, ignoreCase = true) }
}

/** A catalog language name in the interface language; any other label, such as a YouTube track name, stays as is. */
internal fun localizedLanguageLabel(
    code: String,
    label: String,
    interfaceLocale: Locale,
): String = if (label == TranslationLanguages.find(code)?.name) languageDisplayName(code, interfaceLocale) else label

@Composable
private fun sourceDescription(state: DualSubUiState): String {
    val resources = LocalResources.current
    val interfaceLocale = currentInterfaceLocale()
    val source =
        state.resolvedSourceLanguage?.let { resolved ->
            if (state.loadedTrackId == AI_SUBTITLE_TRACK_ID) {
                val label = if (state.loadedLyrics) R.string.ai_transcript_lyrics_track_label else R.string.ai_subtitles_track_label
                return@let stringResource(label, languageDisplayName(resolved, interfaceLocale))
            }
            // YouTube's own name of the loaded track already says when it is auto-generated.
            state.availableSourceLanguages.firstOrNull { state.loadedTrackId.isNotBlank() && it.trackId == state.loadedTrackId }?.name
                ?: run {
                    val sameLanguage =
                        state.availableSourceLanguages.filter {
                            TranslationLanguages.normalize(it.code) == TranslationLanguages.normalize(resolved)
                        }
                    val name =
                        (sameLanguage.firstOrNull { it.generated == state.generatedCaptions } ?: sameLanguage.firstOrNull())?.name
                            ?: TranslationLanguages.displayName(resolved)
                    captionTrackLabel(localizedLanguageLabel(resolved, name, interfaceLocale), state.generatedCaptions) {
                        resources.getString(R.string.player_caption_track_auto_generated, it)
                    }
                }
        } ?: stringResource(R.string.player_finding_captions)
    return stringResource(R.string.player_source_to_target, source, languageDisplayName(state.targetLanguage, interfaceLocale))
}

/**
 * YouTube already names generated tracks "English (auto-generated)", so only add the marker when it is missing.
 * [markGenerated] adds it in the interface language.
 */
internal fun captionTrackLabel(
    name: String,
    generated: Boolean,
    markGenerated: (String) -> String,
): String = if (generated && !name.contains("auto-generated", ignoreCase = true)) markGenerated(name) else name

/** Lets a card sent before its line had played to the end replay that line, so its sound is recorded (see [LineAudioBridge.replayForSound]). */
@Composable
private fun BindLineSoundReplay(
    webController: YouTubeWebController,
    videoId: String?,
) {
    val playing by rememberUpdatedState(videoId)
    DisposableEffect(webController) {
        val token =
            LineAudioBridge.bindReplay { word ->
                val clip = soundReplayClip(word)?.takeIf { it.videoId != null && it.videoId == playing }
                // Silent: the recorder still hears a muted page video (lion737, #81; checked on the emulator 2026-11-16).
                clip?.let { webController.replayClip(it, muted = true) }
                clip != null
            }
        onDispose { LineAudioBridge.unbindReplay(token) }
    }
}
