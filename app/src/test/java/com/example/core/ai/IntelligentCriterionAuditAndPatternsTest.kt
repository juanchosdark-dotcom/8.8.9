package com.example.core.ai

import com.example.core.ai.agent.AgentStepStatus
import com.example.core.ai.agent.AgentToolName
import com.example.core.ai.agent.ClipContextAnalyzer
import com.example.core.ai.agent.DurationWindowRelation
import com.example.core.ai.agent.EditorToolRegistry
import com.example.core.ai.agent.FacebookFormatMode
import com.example.core.ai.agent.FrameLineAiOrchestrator
import com.example.core.ai.agent.PlatformEditProfile
import com.example.core.ai.agent.PlatformTarget
import com.example.core.ai.agent.PlatformWinningPatternStore
import com.example.core.ai.agent.TimelineEditorState
import com.example.core.ai.agent.TimelineEditorStateStore
import com.example.core.ai.agent.YouTubeFormatMode
import com.example.core.model.BuiltInLutPresets
import com.example.core.model.CanvasSpec
import com.example.core.model.ClipKind
import com.example.core.model.ClipTransition
import com.example.core.model.MediaAsset
import com.example.core.model.MediaFingerprint
import com.example.core.model.MediaType
import com.example.core.model.OverlayContentKind
import com.example.core.model.SubtitleClipConfig
import com.example.core.model.TimelineClip
import com.example.core.model.TimelineState
import com.example.core.model.Track
import com.example.core.model.TrackType
import com.example.core.model.TransitionType
import com.example.core.model.VideoClipConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class IntelligentCriterionAuditAndPatternsTest {

  private fun buildClipTimeline(
    durationMs: Long,
    hasAudio: Boolean,
    includeManualHook: Boolean = false,
  ): Pair<TimelineState, MediaAsset> {
    val asset =
      MediaAsset(
        assetId = "asset_crit_${durationMs}_$hasAudio",
        type = MediaType.VIDEO,
        displayName = "Clip_${durationMs}.mp4",
        relativePath = "media/clip_${durationMs}.mp4",
        fingerprint =
          MediaFingerprint(
            byteSize = 4_096L,
            durationMs = durationMs,
            partialSha256 = "sha_$durationMs",
            mimeType = "video/mp4",
            width = 1920,
            height = 1080,
            fps = 30f,
            hasAudio = hasAudio,
          ),
      )

    val clips = mutableListOf(
      TimelineClip(
        clipId = "clip_main_v1",
        trackId = "t_vid",
        kind = ClipKind.VIDEO,
        label = asset.displayName,
        assetId = asset.assetId,
        timelineStartMs = 0L,
        timelineEndMs = durationMs,
        sourceInMs = 0L,
        sourceOutMs = durationMs,
        videoConfig = VideoClipConfig(),
      ),
    )

    if (includeManualHook) {
      clips +=
        TimelineClip(
          clipId = "manual_hook_ovl",
          trackId = "t_ovl",
          kind = ClipKind.VIDEO,
          label = "Fotograma Gancho",
          assetId = asset.assetId,
          timelineStartMs = 0L,
          timelineEndMs = 1_500L,
          sourceInMs = 0L,
          sourceOutMs = 1_500L,
          videoConfig = VideoClipConfig(overlayKind = OverlayContentKind.IMAGE),
          appliedByAi = false,
        )
    }

    val timeline =
      TimelineState(
        tracks =
          listOf(
            Track("t_adj", TrackType.ADJUSTMENT, 0, "Ajuste"),
            Track("t_ovl", TrackType.VIDEO, 1, "Fotograma Gancho", isOverlay = true),
            Track("t_sub", TrackType.SUBTITLE, 2, "Subtítulos"),
            Track("t_vid", TrackType.VIDEO, 3, "Video 1"),
            Track("t_aud", TrackType.AUDIO, 4, "Audio A1"),
          ),
        clips = clips,
      )
    return timeline to asset
  }

  @Test
  fun criterionSkipsSubtitlesOnSilentAndAmbientClipsWithoutInventingDialogueWhileGeneratingForSpeechClip() =
    runBlocking {
      val root = Files.createTempDirectory("criterion_speech_test_").toFile()
      try {
        // 1. Mute clip (hasAudio = false) + manual hook frame slot
        val (silentTl, silentAsset) =
          buildClipTimeline(durationMs = 25_000L, hasAudio = false, includeManualHook = true)
        val silentStore =
          TimelineEditorStateStore(
            initialState = TimelineEditorState(timeline = silentTl, assets = listOf(silentAsset)),
            projectRootDir = root,
          )
        val silentOrch =
          FrameLineAiOrchestrator(
            toolRegistry = EditorToolRegistry(stateStore = silentStore),
            stateStore = silentStore,
          )

        val silentPre =
          ClipContextAnalyzer.analyze(
            state = silentStore.toWorkingState(),
            profile = PlatformEditProfile.forTarget(PlatformTarget.TIKTOK),
          )
        assertTrue(silentPre.isSilentClip)
        assertFalse(silentPre.hasAudioTrack)
        assertFalse(silentPre.hasSpeech)
        assertEquals(DurationWindowRelation.WITHIN_OPTIMAL_WINDOW, silentPre.durationRelation)
        assertTrue(silentPre.manualHookClipIds.contains("manual_hook_ovl"))

        val silentOutcome = silentOrch.runForPlatform(target = PlatformTarget.TIKTOK)
        assertTrue(silentOutcome.report.succeeded)
        // Must NOT invent subtitles on mute video and must NOT cut valid 25s clip unnecessarily
        val subSteps = silentOutcome.report.steps.first { it.toolName == AgentToolName.SUBTITLES_AND_AUDIO }
        val rhythmStep = silentOutcome.report.steps.first { it.toolName == AgentToolName.RHYTHM_AND_CUTS }
        assertEquals(AgentStepStatus.SKIPPED, subSteps.status)
        assertEquals(AgentStepStatus.SKIPPED, rhythmStep.status)
        assertEquals(25_000L, silentStore.current.timeline.totalDurationMs)
        assertTrue(silentStore.current.timeline.clips.none { it.kind == ClipKind.SUBTITLE })
        val manualHook = silentStore.current.timeline.clips.first { it.clipId == "manual_hook_ovl" }
        assertEquals(0L, manualHook.timelineStartMs)
        assertEquals(1_500L, manualHook.timelineEndMs)
        assertFalse(manualHook.appliedByAi)

        val silentReport = silentOutcome.decisionAuditReport!!
        assertTrue(silentReport.skippedActions.any { it.toolName == AgentToolName.SUBTITLES_AND_AUDIO })
        assertTrue(silentReport.skippedActions.any { it.toolName == AgentToolName.RHYTHM_AND_CUTS })
        assertNotNull(silentReport.optionalVisualHookSuggestion)

        // 2. Ambient clip (hasAudio = true, NO speech/transcript) -> keeps audio mix safe, never invents dialogue
        val (ambientTl, ambientAsset) = buildClipTimeline(durationMs = 26_000L, hasAudio = true)
        val ambientStore =
          TimelineEditorStateStore(
            initialState = TimelineEditorState(timeline = ambientTl, assets = listOf(ambientAsset)),
            projectRootDir = root,
          )
        val ambientOrch =
          FrameLineAiOrchestrator(
            toolRegistry = EditorToolRegistry(stateStore = ambientStore),
            stateStore = ambientStore,
          )
        val ambientOutcome = ambientOrch.runForPlatform(target = PlatformTarget.TIKTOK, transcriptHint = null)
        assertTrue(ambientOutcome.report.succeeded)
        val ambientAudit = ambientOutcome.decisionAuditReport!!
        assertTrue(ambientAudit.contextSnapshot.isAmbientWithoutSpeech)
        assertFalse(ambientAudit.contextSnapshot.hasSpeech)
        assertTrue(
          "Ambient clip without speech must NOT invent AI subtitle clips",
          ambientStore.current.timeline.clips.none { it.kind == ClipKind.SUBTITLE && it.appliedByAi },
        )
        assertTrue(
          "Audit report must log skipped subtitles for ambient-no-speech clip",
          ambientAudit.skippedActions.any { it.toolName == AgentToolName.SUBTITLES_AND_AUDIO },
        )

        // 3. Speech-bearing clip (hasAudio = true + real transcript) -> generates safe-zone subtitles after hook
        val (speechTl, speechAsset) =
          buildClipTimeline(durationMs = 28_000L, hasAudio = true, includeManualHook = true)
        val speechStore =
          TimelineEditorStateStore(
            initialState = TimelineEditorState(timeline = speechTl, assets = listOf(speechAsset)),
            projectRootDir = root,
          )
        val speechOrch =
          FrameLineAiOrchestrator(
            toolRegistry = EditorToolRegistry(stateStore = speechStore),
            stateStore = speechStore,
          )
        val speechOutcome =
          speechOrch.runForPlatform(
            target = PlatformTarget.TIKTOK,
            transcriptHint = "Aprende este flujo en FrameLine Studio hoy",
          )
        assertTrue(speechOutcome.report.succeeded)
        assertTrue(speechOutcome.decisionAuditReport!!.contextSnapshot.hasSpeech)
        val aiSubs = speechStore.current.timeline.clips.filter { it.kind == ClipKind.SUBTITLE && it.appliedByAi }
        assertTrue("Speech clip must generate AI subtitles", aiSubs.isNotEmpty())
        assertTrue("AI subtitles must leave manual hook slot untouched", aiSubs.all { it.timelineStartMs >= 1_500L })
      } finally {
        root.deleteRecursively()
      }
    }

  @Test
  fun completeAiDecisionAuditReportExplainsDurationCapTrimSkippedActionsAndEditorUndoVisibility() =
    runBlocking {
      val root = Files.createTempDirectory("audit_report_complete_test_").toFile()
      try {
        val (overCapTl, overCapAsset) = buildClipTimeline(durationMs = 74_000L, hasAudio = false)
        val store =
          TimelineEditorStateStore(
            initialState =
              TimelineEditorState(
                timeline = overCapTl,
                assets = listOf(overCapAsset),
                selectedClipId = "clip_main_v1",
                canvasSpec = CanvasSpec(width = 1920, height = 1080, aspectRatioLabel = "16:9", fps = 30),
              ),
            projectRootDir = root,
          )
        val orchestrator =
          FrameLineAiOrchestrator(
            toolRegistry = EditorToolRegistry(stateStore = store),
            stateStore = store,
          )

        val revBefore = store.current.stateRevision
        val outcome = orchestrator.runForPlatform(target = PlatformTarget.TIKTOK)
        assertTrue(outcome.report.succeeded)

        val audit = outcome.platformAudit!!
        val report = audit.decisionAuditReport!!
        assertEquals(PlatformTarget.TIKTOK, report.platformTarget)
        assertEquals(DurationWindowRelation.EXCEEDS_PLATFORM_CAP, report.contextSnapshot.durationRelation)
        assertTrue(report.contextSnapshot.isSilentClip)
        assertTrue(store.current.timeline.totalDurationMs <= PlatformEditProfile.TIKTOK_MAX_DURATION_MS)

        // Check applied changes contain RHYTHM_AND_CUTS, FRAMING_AND_MOTION, VISUAL_FX_AND_COLOR with rationale + params
        val appliedToolNames = report.appliedChanges.map { it.toolName }.toSet()
        assertTrue(AgentToolName.RHYTHM_AND_CUTS in appliedToolNames)
        assertTrue(AgentToolName.FRAMING_AND_MOTION in appliedToolNames)
        assertTrue(AgentToolName.VISUAL_FX_AND_COLOR in appliedToolNames)
        assertTrue(report.appliedChanges.all { it.rationale.isNotBlank() && it.parametersSummary.isNotBlank() })

        // Check skipped action explains silent clip without inventing dialogue
        val subSkip = report.skippedActions.first { it.toolName == AgentToolName.SUBTITLES_AND_AUDIO }
        assertTrue(subSkip.skipReason.isNotBlank())
        assertTrue(
          subSkip.rationale.contains("mudo", ignoreCase = true) ||
            subSkip.rationale.contains("voz", ignoreCase = true),
        )

        // Check explicit editor visibility confirmation + Undo/Redo sync
        val vis = report.editorVisibilityConfirmation
        assertTrue(vis.timelineChanged)
        assertTrue(vis.renderPlanUpdated)
        assertTrue(vis.recordedInUndoHistory)
        assertTrue(vis.canUndoAfter)
        assertTrue(vis.stateRevisionAfter > revBefore)
        assertTrue(vis.confirmationMessage.contains("TikTok", ignoreCase = true))
        assertNotNull(store.current.lastDecisionAuditReport)

        // Repeat run -> idempotent skip with clean audit and unchanged revision
        val revBeforeRepeat = store.current.stateRevision
        val repeat = orchestrator.runForPlatform(target = PlatformTarget.TIKTOK)
        val repeatReport = repeat.decisionAuditReport!!
        assertTrue(repeatReport.appliedChanges.isEmpty())
        assertEquals(4, repeatReport.skippedActions.size)
        assertTrue(repeatReport.skippedActions.all { it.isIdempotentSkip || it.toolName == AgentToolName.SUBTITLES_AND_AUDIO })
        assertEquals(revBeforeRepeat, store.current.stateRevision)

        // Reversibility: Undo reverts TikTok changes cleanly, Redo restores
        assertTrue(store.undo())
        assertEquals(74_000L, store.current.timeline.totalDurationMs)
        assertEquals("16:9", store.current.canvasSpec.aspectRatioLabel)
        assertTrue(store.redo())
        assertTrue(store.current.timeline.totalDurationMs <= PlatformEditProfile.TIKTOK_MAX_DURATION_MS)
        assertEquals("9:16", store.current.canvasSpec.aspectRatioLabel)
      } finally {
        root.deleteRecursively()
      }
    }

  @Test
  fun winningPatternSavedOnTikTokPersistsInjectsIntoNextTikTokEditAndRemainsIsolatedFromYouTubeAndFacebook() =
    runBlocking {
      val root = Files.createTempDirectory("winning_pattern_isolation_test_").toFile()
      try {
        val storeDir = Files.createTempDirectory("winning_pattern_store_").toFile()
        try {
          val patternStore =
            PlatformWinningPatternStore(
              storageDir = storeDir,
              ioDispatcher = Dispatchers.IO,
            )

          // 1. User finishes a real TikTok edit, tunes LUT + SLIDE_LEFT transition + 28s trim, and marks it as Winning Pattern
          val (tl1, asset1) = buildClipTimeline(durationMs = 28_000L, hasAudio = true)
          val store1 =
            TimelineEditorStateStore(
              initialState =
                TimelineEditorState(
                  timeline = tl1,
                  assets = listOf(asset1),
                  selectedClipId = "clip_main_v1",
                ),
              projectRootDir = root,
            )
          val orch1 =
            FrameLineAiOrchestrator(
              toolRegistry = EditorToolRegistry(stateStore = store1),
              stateStore = store1,
              winningPatternStore = patternStore,
            )

          val initialTikTok = orch1.runForPlatform(PlatformTarget.TIKTOK, transcriptHint = "Gancho directo")
          assertTrue(initialTikTok.report.succeeded)

          // Simulate creator fine-tuning the TikTok timeline with custom Noir LUT + SLIDE_LEFT transition
          val tunedProfile = PlatformEditProfile.forTarget(PlatformTarget.TIKTOK)
          val tunedClips =
            store1.current.timeline.clips.map { clip ->
              if (clip.kind == ClipKind.VIDEO) {
                val cfg = clip.videoConfig ?: VideoClipConfig()
                clip.copy(
                  videoConfig =
                    cfg.copy(
                      lutPresetId = BuiltInLutPresets.TEAL_ORANGE.id,
                      lutStrength = 0.94f,
                      transitionIn = ClipTransition(type = TransitionType.SLIDE_LEFT, durationMs = 420L),
                    ),
                )
              } else {
                clip
              }
            }
          val tunedState =
            store1.current.copy(
              timeline = store1.current.timeline.copy(clips = tunedClips),
            )
          val savedPattern =
            patternStore.saveFromTimelineState(
              target = PlatformTarget.TIKTOK,
              editorState = tunedState,
              profile = tunedProfile,
              performanceNote = "Retención 71%, 14% guardados",
              retentionPercent = 71f,
              engagementRatePercent = 14f,
              customTitle = "TikTok Ganador Teal 28s",
            )
          assertEquals(PlatformTarget.TIKTOK, savedPattern.platformTarget)
          assertEquals(BuiltInLutPresets.TEAL_ORANGE.id, savedPattern.preferredLutPresetId)
          assertEquals(TransitionType.SLIDE_LEFT.name, savedPattern.preferredTransitionType)
          assertTrue(patternStore.patternsFile.exists())

          // 2. Reload store from disk to verify persistence & platform isolation
          val reloadedPatternStore =
            PlatformWinningPatternStore(
              storageDir = storeDir,
              ioDispatcher = Dispatchers.IO,
            )
          assertEquals(1, reloadedPatternStore.getPatternsForPlatform(PlatformTarget.TIKTOK).size)
          assertTrue(reloadedPatternStore.getPatternsForPlatform(PlatformTarget.YOUTUBE).isEmpty())
          assertTrue(reloadedPatternStore.getPatternsForPlatform(PlatformTarget.FACEBOOK).isEmpty())

          // 3. New project (55s) using reloadedPatternStore -> TikTok automatically injects winning pattern rules
          val (newTl, newAsset) = buildClipTimeline(durationMs = 55_000L, hasAudio = true)
          val store2 =
            TimelineEditorStateStore(
              initialState =
                TimelineEditorState(
                  timeline = newTl,
                  assets = listOf(newAsset),
                  selectedClipId = "clip_main_v1",
                  canvasSpec = CanvasSpec(width = 1920, height = 1080, aspectRatioLabel = "16:9", fps = 30),
                ),
              projectRootDir = root,
            )
          val orch2 =
            FrameLineAiOrchestrator(
              toolRegistry = EditorToolRegistry(stateStore = store2),
              stateStore = store2,
              winningPatternStore = reloadedPatternStore,
            )

          val nextTikTok =
            orch2.runForPlatform(
              target = PlatformTarget.TIKTOK,
              transcriptHint = "Segundo video para validar patrón",
            )
          assertTrue(nextTikTok.report.succeeded)
          val ttAuditReport = nextTikTok.decisionAuditReport!!
          assertEquals(listOf(savedPattern.patternId), ttAuditReport.appliedWinningPatternIds)
          assertNotNull(ttAuditReport.winningPatternSummary)
          assertTrue(ttAuditReport.winningPatternSummary!!.contains("Retención 71%"))
          assertTrue(
            "New TikTok edit must adapt to winning pattern target duration <= 28s, got ${store2.current.timeline.totalDurationMs}",
            store2.current.timeline.totalDurationMs <= 28_000L,
          )
          val ttPrimaryVideo = store2.current.timeline.clips.first { it.kind == ClipKind.VIDEO }
          assertEquals(BuiltInLutPresets.TEAL_ORANGE.id, ttPrimaryVideo.videoConfig?.lutPresetId)
          val hasSlideLeft =
            store2.current.timeline.clips.any {
              it.kind == ClipKind.VIDEO &&
                (it.videoConfig?.transitionIn?.type == TransitionType.SLIDE_LEFT ||
                  it.videoConfig?.transitionOut?.type == TransitionType.SLIDE_LEFT)
            }
          assertTrue("Winning pattern transition SLIDE_LEFT must apply on TikTok", hasSlideLeft)

          // 4. Run YouTube 16:9 and Facebook 4:5 on the SAME project & store -> ZERO leakage from TikTok pattern!
          val ytOutcome =
            orch2.runForPlatform(
              target = PlatformTarget.YOUTUBE,
              profile = PlatformEditProfile.forTarget(PlatformTarget.YOUTUBE, youtubeMode = YouTubeFormatMode.STANDARD_16_9),
              transcriptHint = "Segundo video para validar patrón",
            )
          assertTrue(ytOutcome.report.succeeded)
          val ytAudit = ytOutcome.decisionAuditReport!!
          assertTrue(
            "YouTube must NOT inherit TikTok winning patterns",
            ytAudit.appliedWinningPatternIds.isEmpty(),
          )
          assertNull(ytAudit.winningPatternSummary)
          assertEquals(
            "YouTube Standard 16:9 must preserve full 55s clip without TikTok's 28s winning-pattern cap",
            55_000L,
            store2.current.timeline.totalDurationMs,
          )
          assertEquals("16:9", store2.current.canvasSpec.aspectRatioLabel)

          val fbOutcome =
            orch2.runForPlatform(
              target = PlatformTarget.FACEBOOK,
              profile = PlatformEditProfile.forTarget(PlatformTarget.FACEBOOK, facebookMode = FacebookFormatMode.FEED_4_5),
              transcriptHint = "Segundo video para validar patrón",
            )
          assertTrue(fbOutcome.report.succeeded)
          val fbAudit = fbOutcome.decisionAuditReport!!
          assertTrue(
            "Facebook must NOT inherit TikTok winning patterns",
            fbAudit.appliedWinningPatternIds.isEmpty(),
          )
          assertNull(fbAudit.winningPatternSummary)
          assertEquals("4:5", store2.current.canvasSpec.aspectRatioLabel)
          assertEquals(55_000L, store2.current.timeline.totalDurationMs)
        } finally {
          storeDir.deleteRecursively()
        }
      } finally {
        root.deleteRecursively()
      }
    }
}
