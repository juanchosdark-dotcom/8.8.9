package com.example.core.ai

import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.ai.agent.EditorToolRegistry
import com.example.core.ai.agent.FrameLineAiOrchestrator
import com.example.core.ai.agent.PlatformTarget
import com.example.core.ai.agent.TimelineEditorState
import com.example.core.ai.agent.TimelineEditorStateStore
import com.example.core.ai.agent.VoiceLanguage
import com.example.core.ai.agent.VoiceNarrationAgent
import com.example.core.ai.api.DeviceProfile
import com.example.core.ai.api.LocalAiSettings
import com.example.core.ai.api.ResourceGuard
import com.example.core.ai.api.ResourceSnapshot
import com.example.core.ai.local.LocalEditAssistant
import com.example.core.media.playback.VideoThumbnailCache
import com.example.core.model.AudioClipConfig
import com.example.core.model.ClipKind
import com.example.core.model.MediaAsset
import com.example.core.model.MediaFingerprint
import com.example.core.model.MediaType
import com.example.core.model.TimelineClip
import com.example.core.model.TimelineState
import com.example.core.model.Track
import com.example.core.model.TrackType
import com.example.core.model.VideoClipConfig
import com.example.core.project.ProjectRepository
import com.example.core.storage.TempCacheStorageManager
import com.example.ui.ai.AiAssistantScreen
import com.example.ui.editor.TimelineSkeletonViewModel
import com.example.ui.theme.FrameLineTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class VoiceNarrationUiAndIsolationTest {

  @get:Rule
  val composeRule = createComposeRule()

  private fun fakeResourceGuard(): ResourceGuard =
    object : ResourceGuard {
      private val snap =
        MutableStateFlow(
          ResourceSnapshot(
            availableRamMb = 2_048L,
            isLowMemory = false,
            batteryPercent = 95,
            isPowerSaveMode = false,
            canRunInference = true,
            blockReason = null,
          ),
        )
      private val profile = MutableStateFlow(DeviceProfile())
      override val snapshot: StateFlow<ResourceSnapshot> = snap.asStateFlow()
      override val deviceProfile: StateFlow<DeviceProfile> = profile.asStateFlow()
      override fun refreshNow(settings: LocalAiSettings): ResourceSnapshot = snap.value
      override fun resolveDeviceProfile(settings: LocalAiSettings): DeviceProfile = profile.value
      override fun startMonitoring(settings: LocalAiSettings) {}
      override fun stopMonitoring() {}
    }

  @Test
  fun composeVoiceControlsIsolateLanguagesRunOffMainAndSupportPerPlatformUndoRedo() {
    val root = Files.createTempDirectory("voice_ui_isolation_").toFile()
    try {
      val durationMs = 18_000L
      val vidAsset =
        MediaAsset(
          assetId = "vid_ui_1",
          type = MediaType.VIDEO,
          displayName = "Demo.mp4",
          relativePath = "media/demo.mp4",
          fingerprint = MediaFingerprint(4_096L, durationMs, "sha_ui", "video/mp4", 1920, 1080, 30f, hasAudio = false),
        )
      val bgAsset =
        MediaAsset(
          assetId = "aud_ui_1",
          type = MediaType.AUDIO,
          displayName = "Bed.wav",
          relativePath = "media/bed.wav",
          fingerprint = MediaFingerprint(2_048L, durationMs, "sha_aud_ui", "audio/wav", hasAudio = true),
        )
      val tl =
        TimelineState(
          tracks =
            listOf(
              Track("t_adj", TrackType.ADJUSTMENT, 0, "Ajuste"),
              Track("t_sub", TrackType.SUBTITLE, 1, "Subtítulos"),
              Track("t_vid", TrackType.VIDEO, 2, "Video 1"),
              Track("t_aud", TrackType.AUDIO, 3, "Audio A1"),
            ),
          clips =
            listOf(
              TimelineClip(
                clipId = "clip_v1",
                trackId = "t_vid",
                kind = ClipKind.VIDEO,
                label = "Demo",
                assetId = vidAsset.assetId,
                timelineStartMs = 0L,
                timelineEndMs = durationMs,
                sourceInMs = 0L,
                sourceOutMs = durationMs,
                videoConfig = VideoClipConfig(),
              ),
              TimelineClip(
                clipId = "clip_a1",
                trackId = "t_aud",
                kind = ClipKind.AUDIO,
                label = "Bed",
                assetId = bgAsset.assetId,
                timelineStartMs = 0L,
                timelineEndMs = durationMs,
                sourceInMs = 0L,
                sourceOutMs = durationMs,
                audioConfig = AudioClipConfig(volume = 0.7f),
              ),
            ),
        )
      val store =
        TimelineEditorStateStore(
          initialState = TimelineEditorState(projectName = "UiVoiceTest", timeline = tl, assets = listOf(vidAsset, bgAsset), selectedClipId = "clip_v1"),
          projectRootDir = root,
        )
      val orchestrator =
        FrameLineAiOrchestrator(
          workDispatcher = Dispatchers.Default,
          toolRegistry = EditorToolRegistry(stateStore = store, workDispatcher = Dispatchers.Default),
          stateStore = store,
          voiceNarrationAgent = VoiceNarrationAgent(workDispatcher = Dispatchers.Default, ioDispatcher = Dispatchers.IO),
        )
      val guard = fakeResourceGuard()
      val vm =
        TimelineSkeletonViewModel(
          projectRootDir = root,
          thumbnailCache = VideoThumbnailCache(),
          resourceGuard = guard,
          localEditAssistant = LocalEditAssistant(guard),
          projectRepository = ProjectRepository(root),
          tempCacheStorageManager = TempCacheStorageManager(root, root),
          aiOrchestrator = orchestrator,
          workDispatcher = Dispatchers.Default,
        )
      vm.setLocalAiEnabled(true)

      composeRule.setContent {
        FrameLineTheme {
          val uiState by vm.uiState.collectAsStateWithLifecycle()
          Box(modifier = Modifier.size(480.dp, 960.dp)) {
            AiAssistantScreen(
              uiState = uiState,
              isOfflineSpeechSupported = false,
              onRefreshResources = {},
              onToggleEnabled = vm::setLocalAiEnabled,
              onSelectProfile = vm::selectLocalModelProfile,
              onToggleBatterySaverAllowed = vm::setAllowOnBatterySaver,
              onAnalyzeClipEdits = {},
              onApplySuggestion = {},
              onDismissSuggestion = {},
              onUndo = vm::undo,
              onRedo = vm::redo,
              onAnalyzeRhythmAndSilences = {},
              onCreateBeatMarkers = {},
              onRemoveSilences = {},
              onStartOfflineDictation = {},
              onSelectAndEditPlatform = { target -> vm.selectAndEditForPlatform(target) },
              onSwitchPlatformWorkspace = vm::switchPlatformWorkspace,
              onSelectYouTubeFormatMode = vm::setYouTubeFormatMode,
              onSelectFacebookFormatMode = vm::setFacebookFormatMode,
              onTogglePlatformVoiceEnabled = vm::setPlatformVoiceEnabled,
              onSelectPlatformVoiceLanguage = vm::setPlatformVoiceLanguage,
              onSelectPlatformVoiceMode = vm::setPlatformVoiceMode,
              onSelectPlatformVoiceStyle = vm::setPlatformVoiceStyle,
              onRunPlatformVoiceAgent = vm::runVoiceAgentForPlatform,
            )
          }
        }
      }
      composeRule.waitForIdle()

      // 1. Activate TikTok workspace
      composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("platform_action_TIKTOK"))
      composeRule.onNodeWithTag("platform_action_TIKTOK").performClick()
      composeRule.waitUntil(timeoutMillis = 5_000L) {
        shadowOf(Looper.getMainLooper()).idle()
        !vm.uiState.value.isOrchestrating && vm.uiState.value.activePlatformTarget == PlatformTarget.TIKTOK
      }

      // Select English voice for TikTok and generate voice + synced subtitles
      composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("voice_lang_TIKTOK_en"))
      composeRule.onNodeWithTag("voice_lang_TIKTOK_en").performClick()
      composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("voice_generate_button_TIKTOK"))
      composeRule.onNodeWithTag("voice_generate_button_TIKTOK").performClick()
      composeRule.waitUntil(timeoutMillis = 5_000L) {
        shadowOf(Looper.getMainLooper()).idle()
        !vm.uiState.value.isOrchestrating && vm.uiState.value.lastVoiceNarrationAudit?.languageCode == "en"
      }
      composeRule.waitForIdle()

      composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("voice_audit_section"))
      composeRule.onNodeWithTag("voice_audit_section").assertIsDisplayed()
      val ttVoiceTrack = VoiceNarrationAgent.voiceTrackIdFor(PlatformTarget.TIKTOK)
      assertTrue(vm.uiState.value.timeline.clips.any { it.trackId == ttVoiceTrack })
      assertTrue(vm.uiState.value.timeline.duckingConfig.enabled)
      assertNotNull(vm.uiState.value.latestRenderPlan)

      // 2. Switch/edit YouTube in Spanish -> TikTok's English config & voice clip stay isolated
      composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("platform_action_YOUTUBE"))
      composeRule.onNodeWithTag("platform_action_YOUTUBE").performClick()
      composeRule.waitUntil(timeoutMillis = 5_000L) {
        shadowOf(Looper.getMainLooper()).idle()
        !vm.uiState.value.isOrchestrating && vm.uiState.value.activePlatformTarget == PlatformTarget.YOUTUBE
      }
      assertEquals(VoiceLanguage.SPANISH, vm.uiState.value.voiceConfigFor(PlatformTarget.YOUTUBE).language)
      assertEquals(VoiceLanguage.ENGLISH, vm.uiState.value.voiceConfigFor(PlatformTarget.TIKTOK).language)
      assertTrue(vm.uiState.value.timeline.clips.none { it.trackId == ttVoiceTrack })

      // 3. Switch back to TikTok and verify Undo/Redo reverses voice track cleanly
      vm.switchPlatformWorkspace(PlatformTarget.TIKTOK)
      composeRule.waitUntil(timeoutMillis = 5_000L) {
        shadowOf(Looper.getMainLooper()).idle()
        !vm.uiState.value.isOrchestrating && vm.uiState.value.activePlatformTarget == PlatformTarget.TIKTOK
      }
      assertTrue(vm.uiState.value.timeline.clips.any { it.trackId == ttVoiceTrack })
      assertTrue(vm.uiState.value.canUndo)
      vm.undo()
      assertFalse(vm.uiState.value.timeline.clips.any { it.trackId == ttVoiceTrack })
      assertTrue(vm.uiState.value.canRedo)
      vm.redo()
      assertTrue(vm.uiState.value.timeline.clips.any { it.trackId == ttVoiceTrack })
    } finally {
      root.deleteRecursively()
    }
  }
}
