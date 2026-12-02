package com.example.core.ai

import com.example.core.ai.agent.ClipContextAnalyzer
import com.example.core.ai.agent.EditorToolRegistry
import com.example.core.ai.agent.FacebookFormatMode
import com.example.core.ai.agent.FrameLineAiOrchestrator
import com.example.core.ai.agent.PlatformEditProfile
import com.example.core.ai.agent.PlatformTarget
import com.example.core.ai.agent.PlatformVoiceConfig
import com.example.core.ai.agent.PlatformWinningPatternStore
import com.example.core.ai.agent.TimelineEditorState
import com.example.core.ai.agent.TimelineEditorStateStore
import com.example.core.ai.agent.VoiceLanguage
import com.example.core.ai.agent.VoiceNarrationAgent
import com.example.core.ai.agent.VoiceNarrationMode
import com.example.core.ai.agent.VoiceScriptPlanner
import com.example.core.ai.agent.VoiceSegmentRole
import com.example.core.ai.agent.VoiceStyle
import com.example.core.ai.agent.YouTubeFormatMode
import com.example.core.media.audio.AudioTrackMixer
import com.example.core.model.AudioClipConfig
import com.example.core.model.ClipKind
import com.example.core.model.MediaAsset
import com.example.core.model.MediaFingerprint
import com.example.core.model.MediaType
import com.example.core.model.OverlayContentKind
import com.example.core.model.TimelineClip
import com.example.core.model.TimelineState
import com.example.core.model.Track
import com.example.core.model.TrackType
import com.example.core.model.VideoClipConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class VoiceNarrationAgentTest {

  private fun buildTestProjectTimeline(
    durationMs: Long = 18_000L,
    hasVideoAudio: Boolean = true,
    includeMusicTrack: Boolean = true,
    includeManualHook: Boolean = false,
  ): Pair<TimelineState, List<MediaAsset>> {
    val videoAsset =
      MediaAsset(
        assetId = "vid_src_$durationMs",
        type = MediaType.VIDEO,
        displayName = "Ciudad_Noche.mp4",
        relativePath = "media/ciudad_noche.mp4",
        fingerprint =
          MediaFingerprint(
            byteSize = 8_192L,
            durationMs = durationMs,
            partialSha256 = "sha_v_$durationMs",
            mimeType = "video/mp4",
            width = 1920,
            height = 1080,
            fps = 30f,
            hasAudio = hasVideoAudio,
          ),
      )
    val assets = mutableListOf(videoAsset)
    val clips =
      mutableListOf(
        TimelineClip(
          clipId = "clip_v1",
          trackId = "t_vid",
          kind = ClipKind.VIDEO,
          label = "Toma Principal",
          assetId = videoAsset.assetId,
          timelineStartMs = 0L,
          timelineEndMs = durationMs,
          sourceInMs = 0L,
          sourceOutMs = durationMs,
          videoConfig = VideoClipConfig(),
        ),
      )

    if (includeMusicTrack) {
      val musicAsset =
        MediaAsset(
          assetId = "aud_bgm_$durationMs",
          type = MediaType.AUDIO,
          displayName = "Ambient_Beat.wav",
          relativePath = "media/ambient_beat.wav",
          fingerprint =
            MediaFingerprint(
              byteSize = 2_048L,
              durationMs = durationMs,
              partialSha256 = "sha_a_$durationMs",
              mimeType = "audio/wav",
              hasAudio = true,
            ),
        )
      assets += musicAsset
      clips +=
        TimelineClip(
          clipId = "clip_music_1",
          trackId = "t_aud",
          kind = ClipKind.AUDIO,
          label = "Música Ambiente",
          assetId = musicAsset.assetId,
          timelineStartMs = 0L,
          timelineEndMs = durationMs,
          sourceInMs = 0L,
          sourceOutMs = durationMs,
          audioConfig = AudioClipConfig(volume = 0.75f),
        )
    }

    if (includeManualHook) {
      clips +=
        TimelineClip(
          clipId = "manual_hook_frame",
          trackId = "t_ovl",
          kind = ClipKind.VIDEO,
          label = "Fotograma Gancho",
          assetId = videoAsset.assetId,
          timelineStartMs = 0L,
          timelineEndMs = 1_500L,
          sourceInMs = 0L,
          sourceOutMs = 1_500L,
          videoConfig = VideoClipConfig(overlayKind = OverlayContentKind.IMAGE),
          appliedByAi = false,
        )
    }

    val tl =
      TimelineState(
        tracks =
          listOf(
            Track("t_adj", TrackType.ADJUSTMENT, 0, "Ajuste"),
            Track("t_ovl", TrackType.VIDEO, 1, "Fotograma Gancho", isOverlay = true),
            Track("t_sub", TrackType.SUBTITLE, 2, "Subtítulos"),
            Track("t_vid", TrackType.VIDEO, 3, "Video 1"),
            Track("t_aud", TrackType.AUDIO, 4, "Música A1"),
          ),
        clips = clips,
      )
    return tl to assets
  }

  @Test
  fun englishAndSpanishScriptPlanningRespectsRealWordBudgetAndCutBoundaries() {
    val planner = VoiceScriptPlanner()

    // Short 4.5s clip: budget is tight, must never exceed maxWords or timeline bounds
    val (shortTl, shortAssets) = buildTestProjectTimeline(durationMs = 4_500L, hasVideoAudio = false, includeMusicTrack = false)
    val shortState = TimelineEditorStateStore(TimelineEditorState(timeline = shortTl, assets = shortAssets)).toWorkingState()
    val tikTokProfile = PlatformEditProfile.forTarget(PlatformTarget.TIKTOK)
    val shortContext = ClipContextAnalyzer.analyze(shortState, tikTokProfile)

    val enShortPlan =
      planner.plan(
        target = PlatformTarget.TIKTOK,
        profile = tikTokProfile,
        contextSnapshot = shortContext,
        timeline = shortTl,
        voiceConfig = PlatformVoiceConfig(enabled = true, language = VoiceLanguage.ENGLISH, style = VoiceStyle.ENERGETIC_HOOK),
        projectName = "CityNight",
      )
    assertTrue(enShortPlan.shouldSpeak)
    assertEquals(VoiceLanguage.ENGLISH, enShortPlan.language)
    assertTrue(enShortPlan.generatedWordCount in 3..enShortPlan.wordBudget.maxWords)
    assertTrue(enShortPlan.segments.isNotEmpty())
    assertTrue(enShortPlan.segments.last().endMs <= 4_500L)

    // Longer 22s clip in Spanish for YouTube Standard
    val (longTl, longAssets) = buildTestProjectTimeline(durationMs = 22_000L, hasVideoAudio = false, includeMusicTrack = true)
    val longState = TimelineEditorStateStore(TimelineEditorState(timeline = longTl, assets = longAssets)).toWorkingState()
    val ytProfile = PlatformEditProfile.forTarget(PlatformTarget.YOUTUBE, youtubeMode = YouTubeFormatMode.STANDARD_16_9)
    val longContext = ClipContextAnalyzer.analyze(longState, ytProfile)

    val esLongPlan =
      planner.plan(
        target = PlatformTarget.YOUTUBE,
        profile = ytProfile,
        contextSnapshot = longContext,
        timeline = longTl,
        voiceConfig = PlatformVoiceConfig(enabled = true, language = VoiceLanguage.SPANISH, style = VoiceStyle.NARRATIVE_CALM),
        projectName = "Ciudad Nocturna",
      )
    assertTrue(esLongPlan.shouldSpeak)
    assertEquals(VoiceLanguage.SPANISH, esLongPlan.language)
    assertTrue(esLongPlan.generatedWordCount <= esLongPlan.wordBudget.maxWords)
    assertTrue(esLongPlan.wordBudget.maxWords > enShortPlan.wordBudget.maxWords)
    assertTrue(esLongPlan.segments.any { it.role == VoiceSegmentRole.HOOK })
    assertTrue(esLongPlan.segments.any { it.role == VoiceSegmentRole.DEVELOPMENT })
    assertTrue(esLongPlan.segments.any { it.role == VoiceSegmentRole.CLOSING })
  }

  @Test
  fun respectsExistingSpeechInAutoModeAndAllowsExplicitDubbingWithAutoDucking() =
    runBlocking {
      val root = Files.createTempDirectory("voice_speech_criterion_").toFile()
      try {
        val (tl, assets) = buildTestProjectTimeline(durationMs = 16_000L, hasVideoAudio = true, includeMusicTrack = true)
        val store =
          TimelineEditorStateStore(
            initialState = TimelineEditorState(projectName = "ProductoDemo", timeline = tl, assets = assets),
            projectRootDir = root,
          )
        val orchestrator =
          FrameLineAiOrchestrator(
            workDispatcher = Dispatchers.Default,
            toolRegistry = EditorToolRegistry(stateStore = store, workDispatcher = Dispatchers.Default),
            stateStore = store,
            voiceNarrationAgent = VoiceNarrationAgent(workDispatcher = Dispatchers.Default, ioDispatcher = Dispatchers.IO),
          )

        // 1. AUTO_CONTEXT with clear existing speech -> must omit cleanly without speaking over original dialogue
        val autoOutcome =
          orchestrator.runVoiceNarrationForPlatform(
            target = PlatformTarget.TIKTOK,
            voiceConfig =
              PlatformVoiceConfig(
                enabled = true,
                language = VoiceLanguage.ENGLISH,
                mode = VoiceNarrationMode.AUTO_CONTEXT,
              ),
            transcriptHint = "Hola hoy probamos este lente nuevo con iluminación real",
          )
        val autoVoiceAudit = autoOutcome.decisionAuditReport?.voiceNarrationAudit
        assertNotNull(autoVoiceAudit)
        assertFalse(autoVoiceAudit!!.spoken)
        assertTrue(autoVoiceAudit.wasOmitted)
        assertTrue(autoVoiceAudit.decisionOrOmissionReason.contains("Diálogo original", ignoreCase = true))
        assertTrue(store.current.timeline.clips.none { it.trackId == VoiceNarrationAgent.voiceTrackIdFor(PlatformTarget.TIKTOK) })

        // 2. EXPLICIT_NARRATION mode -> speaks in English, adds voice track, enables auto-ducking, syncs subtitles
        val explicitOutcome =
          orchestrator.runVoiceNarrationForPlatform(
            target = PlatformTarget.TIKTOK,
            voiceConfig =
              PlatformVoiceConfig(
                enabled = true,
                language = VoiceLanguage.ENGLISH,
                mode = VoiceNarrationMode.EXPLICIT_NARRATION,
                duckingAttenuationFactor = 0.22f,
              ),
            transcriptHint = "Hola hoy probamos este lente nuevo con iluminación real",
          )
        assertTrue(explicitOutcome.report.succeeded)
        val explicitAudit = explicitOutcome.decisionAuditReport?.voiceNarrationAudit!!
        assertTrue(explicitAudit.spoken)
        assertFalse(explicitAudit.wasOmitted)
        assertTrue(explicitAudit.autoDuckingApplied)
        assertTrue("t_aud" in explicitAudit.duckedTargetTrackIds)
        assertTrue("t_vid" in explicitAudit.duckedTargetTrackIds)

        val duckWindows = AudioTrackMixer.computeDuckingWindows(store.current.timeline)
        assertTrue(duckWindows.isNotEmpty())
        assertTrue(store.current.timeline.duckingConfig.enabled)
        assertEquals(VoiceNarrationAgent.voiceTrackIdFor(PlatformTarget.TIKTOK), store.current.timeline.duckingConfig.triggerTrackId)
      } finally {
        root.deleteRecursively()
      }
    }

  @Test
  fun preservesManualHookFrameSpecAcrossVoiceTrackAndSyncedSubtitles() =
    runBlocking {
      val root = Files.createTempDirectory("voice_manual_hook_").toFile()
      try {
        val (tl, assets) =
          buildTestProjectTimeline(
            durationMs = 20_000L,
            hasVideoAudio = false,
            includeMusicTrack = true,
            includeManualHook = true,
          )
        val store =
          TimelineEditorStateStore(
            initialState = TimelineEditorState(projectName = "ReelStudio", timeline = tl, assets = assets),
            projectRootDir = root,
          )
        val orchestrator =
          FrameLineAiOrchestrator(
            workDispatcher = Dispatchers.Default,
            toolRegistry = EditorToolRegistry(stateStore = store, workDispatcher = Dispatchers.Default),
            stateStore = store,
            voiceNarrationAgent = VoiceNarrationAgent(workDispatcher = Dispatchers.Default, ioDispatcher = Dispatchers.IO),
          )

        val outcome =
          orchestrator.runForPlatform(
            target = PlatformTarget.TIKTOK,
            voiceConfig =
              PlatformVoiceConfig(
                enabled = true,
                language = VoiceLanguage.ENGLISH,
                style = VoiceStyle.ENERGETIC_HOOK,
              ),
          )
        assertTrue(outcome.report.succeeded)
        val report = outcome.decisionAuditReport!!
        val voiceAudit = report.voiceNarrationAudit!!
        assertTrue(voiceAudit.spoken)
        assertTrue(voiceAudit.manualHookPreserved)
        assertTrue(report.editorVisibilityConfirmation.manualHookPreserved)

        val afterTl = store.current.timeline
        val manualHook = afterTl.clips.first { it.clipId == "manual_hook_frame" }
        assertEquals(0L, manualHook.timelineStartMs)
        assertEquals(1_500L, manualHook.timelineEndMs)
        assertFalse(manualHook.appliedByAi)

        val voiceClips = afterTl.clips.filter { it.trackId == VoiceNarrationAgent.voiceTrackIdFor(PlatformTarget.TIKTOK) }
        assertTrue(voiceClips.isNotEmpty())
        assertTrue("AI voice clips must start after manual hook 0..1500ms", voiceClips.all { it.timelineStartMs >= 1_500L })

        val aiSubs = afterTl.clips.filter { it.kind == ClipKind.SUBTITLE && it.appliedByAi }
        assertTrue(aiSubs.isNotEmpty())
        assertTrue("Synced subtitles must start after manual hook 0..1500ms", aiSubs.all { it.timelineStartMs >= 1_500L })
      } finally {
        root.deleteRecursively()
      }
    }

  @Test
  fun fullPipelineSyncsSpanishSubtitlesRebuildsRenderPlanAndRevertsCleanlyWithUndoRedo() =
    runBlocking {
      val root = Files.createTempDirectory("voice_sync_undo_").toFile()
      try {
        val (tl, assets) = buildTestProjectTimeline(durationMs = 18_000L, hasVideoAudio = false, includeMusicTrack = true)
        val store =
          TimelineEditorStateStore(
            initialState = TimelineEditorState(projectName = "ViajeNorte", timeline = tl, assets = assets),
            projectRootDir = root,
          )
        val orchestrator =
          FrameLineAiOrchestrator(
            workDispatcher = Dispatchers.Default,
            toolRegistry = EditorToolRegistry(stateStore = store, workDispatcher = Dispatchers.Default),
            stateStore = store,
            voiceNarrationAgent = VoiceNarrationAgent(workDispatcher = Dispatchers.Default, ioDispatcher = Dispatchers.IO),
          )

        val outcome =
          orchestrator.runForPlatform(
            target = PlatformTarget.YOUTUBE,
            profile = PlatformEditProfile.forTarget(PlatformTarget.YOUTUBE, youtubeMode = YouTubeFormatMode.STANDARD_16_9),
            voiceConfig =
              PlatformVoiceConfig(
                enabled = true,
                language = VoiceLanguage.SPANISH,
                style = VoiceStyle.NARRATIVE_CALM,
              ),
          )
        assertTrue(outcome.report.succeeded)
        val voiceAudit = outcome.decisionAuditReport?.voiceNarrationAudit!!
        assertTrue(voiceAudit.spoken)
        assertEquals("es", voiceAudit.languageCode)
        assertTrue(voiceAudit.generatedWordCount in 4..voiceAudit.budgetedMaxWords)
        assertTrue(voiceAudit.syncedSubtitlesCount > 0)
        assertTrue(voiceAudit.autoDuckingApplied)

        val voiceTrackId = VoiceNarrationAgent.voiceTrackIdFor(PlatformTarget.YOUTUBE)
        val voiceClip = store.current.timeline.clips.first { it.trackId == voiceTrackId }
        val voiceAsset = store.current.assets.first { it.assetId == voiceClip.assetId }
        val wavFile = File(root, voiceAsset.relativePath)
        assertTrue("Synthesized WAV must exist on disk", wavFile.exists() && wavFile.length() > 44L)

        // Subtitles preserve Spanish text directly without translating to English
        val aiSubs = store.current.timeline.clips.filter { it.kind == ClipKind.SUBTITLE && it.appliedByAi }
        assertTrue(aiSubs.isNotEmpty())
        val joinedCaps = aiSubs.joinToString(" ") { it.subtitleConfig?.text.orEmpty() }
        assertEquals(voiceAudit.fullScriptText, joinedCaps)

        // RenderPlan reflects voice track + ducking on background music
        val renderPlan = store.current.latestRenderPlan!!
        val bgTrackPlan = renderPlan.audioTracks.first { it.trackId == "t_aud" }
        assertTrue(bgTrackPlan.segments.any { it.duckingWindows.isNotEmpty() })
        assertTrue(renderPlan.audioTracks.any { it.trackId == voiceTrackId && it.segments.isNotEmpty() })

        // Undo removes AI voice clips, synced subtitles & AI ducking; Redo restores everything cleanly
        assertTrue(store.canUndo)
        assertTrue(store.undo())
        assertTrue(store.current.timeline.clips.none { it.trackId == voiceTrackId })
        assertTrue(store.current.timeline.clips.none { it.kind == ClipKind.SUBTITLE && it.appliedByAi })
        assertFalse(store.current.timeline.duckingConfig.enabled)
        assertNotNull(store.current.latestRenderPlan)

        assertTrue(store.canRedo)
        assertTrue(store.redo())
        assertTrue(store.current.timeline.clips.any { it.trackId == voiceTrackId })
        assertTrue(store.current.timeline.clips.any { it.kind == ClipKind.SUBTITLE && it.appliedByAi })
        assertTrue(store.current.timeline.duckingConfig.enabled)
      } finally {
        root.deleteRecursively()
      }
    }

  @Test
  fun isolatesVoiceLanguageTracksAuditPatternsAndUndoBetweenTikTokYouTubeAndFacebook() =
    runBlocking {
      val root = Files.createTempDirectory("voice_platform_isolation_").toFile()
      try {
        val (tl, assets) = buildTestProjectTimeline(durationMs = 20_000L, hasVideoAudio = false, includeMusicTrack = true)
        val store =
          TimelineEditorStateStore(
            initialState = TimelineEditorState(projectName = "CafeCraft", timeline = tl, assets = assets),
            projectRootDir = root,
          )
        val patternStore = PlatformWinningPatternStore(storageDir = root, ioDispatcher = Dispatchers.IO)
        val orchestrator =
          FrameLineAiOrchestrator(
            workDispatcher = Dispatchers.Default,
            toolRegistry = EditorToolRegistry(stateStore = store, workDispatcher = Dispatchers.Default),
            stateStore = store,
            winningPatternStore = patternStore,
            voiceNarrationAgent = VoiceNarrationAgent(workDispatcher = Dispatchers.Default, ioDispatcher = Dispatchers.IO),
          )

        // 1. TikTok -> English voice narration
        val ttOutcome =
          orchestrator.runForPlatform(
            target = PlatformTarget.TIKTOK,
            voiceConfig = PlatformVoiceConfig(enabled = true, language = VoiceLanguage.ENGLISH),
          )
        assertEquals("en", ttOutcome.decisionAuditReport?.voiceNarrationAudit?.languageCode)
        val ttSavedPattern =
          patternStore.saveFromTimelineState(
            target = PlatformTarget.TIKTOK,
            editorState = store.current,
            performanceNote = "68% retention",
          )
        assertEquals("en", ttSavedPattern.preferredVoiceLanguageCode)

        // 2. YouTube -> Spanish voice narration (must NOT leak TikTok's voice clip or English script)
        val ytOutcome =
          orchestrator.runForPlatform(
            target = PlatformTarget.YOUTUBE,
            profile = PlatformEditProfile.forTarget(PlatformTarget.YOUTUBE, youtubeMode = YouTubeFormatMode.STANDARD_16_9),
            voiceConfig = PlatformVoiceConfig(enabled = true, language = VoiceLanguage.SPANISH),
          )
        assertEquals("es", ytOutcome.decisionAuditReport?.voiceNarrationAudit?.languageCode)
        val ytClips = store.current.timeline.clips
        assertTrue(ytClips.any { it.trackId == VoiceNarrationAgent.voiceTrackIdFor(PlatformTarget.YOUTUBE) })
        assertTrue(ytClips.none { it.trackId == VoiceNarrationAgent.voiceTrackIdFor(PlatformTarget.TIKTOK) })
        assertTrue(patternStore.getPatternsForPlatform(PlatformTarget.YOUTUBE).isEmpty())

        // 3. Facebook -> Voice agent disabled (must NOT carry over voice from TikTok or YouTube)
        val fbOutcome =
          orchestrator.runForPlatform(
            target = PlatformTarget.FACEBOOK,
            profile = PlatformEditProfile.forTarget(PlatformTarget.FACEBOOK, facebookMode = FacebookFormatMode.FEED_4_5),
          )
        assertEquals(null, fbOutcome.decisionAuditReport?.voiceNarrationAudit)
        assertTrue(store.current.timeline.clips.none { it.trackId.startsWith("t_voice_") })

        // Verify snapshots remain 100% isolated
        val ttSnap = store.getPlatformWorkspaceSnapshot(PlatformTarget.TIKTOK)!!
        val ytSnap = store.getPlatformWorkspaceSnapshot(PlatformTarget.YOUTUBE)!!
        val fbSnap = store.getPlatformWorkspaceSnapshot(PlatformTarget.FACEBOOK)!!
        assertEquals(VoiceLanguage.ENGLISH, ttSnap.voiceConfig.language)
        assertEquals("en", ttSnap.lastVoiceNarrationAudit?.languageCode)
        assertEquals(VoiceLanguage.SPANISH, ytSnap.voiceConfig.language)
        assertEquals("es", ytSnap.lastVoiceNarrationAudit?.languageCode)
        assertFalse(fbSnap.voiceConfig.enabled)
        assertEquals(null, fbSnap.lastVoiceNarrationAudit)
      } finally {
        root.deleteRecursively()
      }
    }
}
