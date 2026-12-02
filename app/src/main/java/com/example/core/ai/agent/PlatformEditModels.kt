package com.example.core.ai.agent

import com.example.core.media.model.ExportPreset
import com.example.core.model.ClipKind
import com.example.core.model.TimelineClip
import com.example.core.model.TimelineState
import java.time.Instant

enum class PlatformTarget(
  val displayName: String,
  val shortTag: String,
) {
  TIKTOK(displayName = "TikTok", shortTag = "TT"),
  YOUTUBE(displayName = "YouTube", shortTag = "YT"),
  FACEBOOK(displayName = "Facebook", shortTag = "FB"),
}

enum class YouTubeFormatMode(
  val label: String,
  val aspectLabel: String,
) {
  SHORTS_9_16(label = "Shorts 9:16 (máx. 180 s)", aspectLabel = "9:16"),
  STANDARD_16_9(label = "Estándar 16:9 (narrativo)", aspectLabel = "16:9"),
}

enum class FacebookFormatMode(
  val label: String,
  val aspectLabel: String,
) {
  FEED_4_5(label = "Feed 4:5 (máx. 90 s)", aspectLabel = "4:5"),
  REELS_9_16(label = "Reels 9:16 (máx. 90 s)", aspectLabel = "9:16"),
}

/**
 * Explicit platform editing contract read and enforced by
 * [AgentToolName.RHYTHM_AND_CUTS], [AgentToolName.FRAMING_AND_MOTION],
 * [AgentToolName.VISUAL_FX_AND_COLOR], and [AgentToolName.SUBTITLES_AND_AUDIO].
 */
data class PlatformEditProfile(
  val target: PlatformTarget,
  val displayName: String,
  val aspectRatioLabel: String,
  val targetWidth: Int,
  val targetHeight: Int,
  val targetMinDurationMs: Long,
  val targetMaxDurationMs: Long,
  val maxDurationMs: Long,
  val enforceStrictMaxDuration: Boolean,
  val youtubeMode: YouTubeFormatMode = YouTubeFormatMode.SHORTS_9_16,
  val facebookMode: FacebookFormatMode = FacebookFormatMode.FEED_4_5,
  val compactSilencesAggressively: Boolean = true,
  val preserveNarrativeBreathing: Boolean = false,
  val minSilenceDurationMs: Long = 200L,
  val safeZoneTopMarginNormalized: Float = 0.10f,
  val safeZoneBottomMarginNormalized: Float = 0.18f,
  val subtitleVerticalOffsetNormalized: Float = -0.16f,
  val cinemaLookId: String = "look_fuji_velvia_vivid",
  val motionPresetId: String = "motion_zoom_in_dramatic",
  val preferMutedAutoplayContrast: Boolean = false,
  val shortHookCaptions: Boolean = true,
  val reserveManualHookSlotMs: Long = 1_500L,
  val exportPreset: ExportPreset = ExportPreset.SOCIAL_OPTIMIZED_60FPS,
  val targetFps: Int = 60,
  val appliedWinningPatternId: String? = null,
  val appliedWinningPatternTitle: String? = null,
  val winningPatternRationale: String? = null,
) {
  val modeKey: String
    get() =
      when (target) {
        PlatformTarget.TIKTOK -> "TIKTOK_9_16"
        PlatformTarget.YOUTUBE -> "YOUTUBE_${youtubeMode.name}"
        PlatformTarget.FACEBOOK -> "FACEBOOK_${facebookMode.name}"
      }

  companion object {
    const val TIKTOK_MAX_DURATION_MS = 60_000L
    const val YOUTUBE_SHORTS_MAX_DURATION_MS = 180_000L
    const val YOUTUBE_STANDARD_MAX_DURATION_MS = 600_000L
    const val FACEBOOK_MAX_DURATION_MS = 90_000L

    fun forTarget(
      target: PlatformTarget,
      youtubeMode: YouTubeFormatMode = YouTubeFormatMode.SHORTS_9_16,
      facebookMode: FacebookFormatMode = FacebookFormatMode.FEED_4_5,
    ): PlatformEditProfile =
      when (target) {
        PlatformTarget.TIKTOK ->
          PlatformEditProfile(
            target = PlatformTarget.TIKTOK,
            displayName = "TikTok 9:16",
            aspectRatioLabel = "9:16",
            targetWidth = 1080,
            targetHeight = 1920,
            targetMinDurationMs = 15_000L,
            targetMaxDurationMs = 45_000L,
            maxDurationMs = TIKTOK_MAX_DURATION_MS,
            enforceStrictMaxDuration = true,
            youtubeMode = youtubeMode,
            facebookMode = facebookMode,
            compactSilencesAggressively = true,
            preserveNarrativeBreathing = false,
            minSilenceDurationMs = 180L,
            safeZoneTopMarginNormalized = 0.12f,
            safeZoneBottomMarginNormalized = 0.20f,
            subtitleVerticalOffsetNormalized = -0.18f,
            cinemaLookId = "look_fuji_velvia_vivid",
            motionPresetId = "motion_zoom_in_dramatic",
            preferMutedAutoplayContrast = false,
            shortHookCaptions = true,
            reserveManualHookSlotMs = 1_500L,
            exportPreset = ExportPreset.SOCIAL_OPTIMIZED_60FPS,
            targetFps = 60,
          )
        PlatformTarget.YOUTUBE ->
          when (youtubeMode) {
            YouTubeFormatMode.SHORTS_9_16 ->
              PlatformEditProfile(
                target = PlatformTarget.YOUTUBE,
                displayName = "YouTube Shorts 9:16",
                aspectRatioLabel = "9:16",
                targetWidth = 1080,
                targetHeight = 1920,
                targetMinDurationMs = 20_000L,
                targetMaxDurationMs = 50_000L,
                maxDurationMs = YOUTUBE_SHORTS_MAX_DURATION_MS,
                enforceStrictMaxDuration = true,
                youtubeMode = YouTubeFormatMode.SHORTS_9_16,
                facebookMode = facebookMode,
                compactSilencesAggressively = true,
                preserveNarrativeBreathing = false,
                minSilenceDurationMs = 220L,
                safeZoneTopMarginNormalized = 0.11f,
                safeZoneBottomMarginNormalized = 0.19f,
                subtitleVerticalOffsetNormalized = -0.18f,
                cinemaLookId = "look_teal_orange_cine",
                motionPresetId = "motion_zoom_in_dramatic",
                preferMutedAutoplayContrast = false,
                shortHookCaptions = true,
                reserveManualHookSlotMs = 1_500L,
                exportPreset = ExportPreset.SOCIAL_OPTIMIZED_60FPS,
                targetFps = 60,
              )
            YouTubeFormatMode.STANDARD_16_9 ->
              PlatformEditProfile(
                target = PlatformTarget.YOUTUBE,
                displayName = "YouTube 16:9 Estándar",
                aspectRatioLabel = "16:9",
                targetWidth = 1920,
                targetHeight = 1080,
                targetMinDurationMs = 45_000L,
                targetMaxDurationMs = 480_000L,
                maxDurationMs = YOUTUBE_STANDARD_MAX_DURATION_MS,
                enforceStrictMaxDuration = false,
                youtubeMode = YouTubeFormatMode.STANDARD_16_9,
                facebookMode = facebookMode,
                compactSilencesAggressively = false,
                preserveNarrativeBreathing = true,
                minSilenceDurationMs = 650L,
                safeZoneTopMarginNormalized = 0.06f,
                safeZoneBottomMarginNormalized = 0.08f,
                subtitleVerticalOffsetNormalized = -0.08f,
                cinemaLookId = "look_clean_rec709",
                motionPresetId = "motion_ken_burns_soft",
                preferMutedAutoplayContrast = false,
                shortHookCaptions = false,
                reserveManualHookSlotMs = 1_500L,
                exportPreset = ExportPreset.YOUTUBE_MASTER_1080P_HEVC,
                targetFps = 60,
              )
          }
        PlatformTarget.FACEBOOK -> {
          val (w, h, aspect, label) =
            when (facebookMode) {
              FacebookFormatMode.FEED_4_5 -> Quad(1080, 1350, "4:5", "Facebook Feed 4:5")
              FacebookFormatMode.REELS_9_16 -> Quad(1080, 1920, "9:16", "Facebook Reels 9:16")
            }
          PlatformEditProfile(
            target = PlatformTarget.FACEBOOK,
            displayName = label,
            aspectRatioLabel = aspect,
            targetWidth = w,
            targetHeight = h,
            targetMinDurationMs = 15_000L,
            targetMaxDurationMs = 30_000L,
            maxDurationMs = FACEBOOK_MAX_DURATION_MS,
            enforceStrictMaxDuration = true,
            youtubeMode = youtubeMode,
            facebookMode = facebookMode,
            compactSilencesAggressively = true,
            preserveNarrativeBreathing = false,
            minSilenceDurationMs = 200L,
            safeZoneTopMarginNormalized = 0.10f,
            safeZoneBottomMarginNormalized = 0.16f,
            subtitleVerticalOffsetNormalized = -0.14f,
            cinemaLookId = "look_kodak_portra_warm",
            motionPresetId = "motion_ken_burns_soft",
            preferMutedAutoplayContrast = true,
            shortHookCaptions = true,
            reserveManualHookSlotMs = 1_500L,
            exportPreset = ExportPreset.SOCIAL_OPTIMIZED_60FPS,
            targetFps = 60,
          )
        }
      }
  }
}

private data class Quad<A, B, C, D>(
  val first: A,
  val second: B,
  val third: C,
  val fourth: D,
)

/**
 * Audit report produced after each platform-targeted AI orchestration run, verifying:
 * 1) Duration vs platform cap ([withinDurationCap])
 * 2) Tools applied vs skipped ([appliedTools], [skippedTools], [silentOrNoSpeechHandled])
 * 3) Verifiable visible changes in [TimelineState] and [TimelineRenderPlan]
 */
data class PlatformValueAudit(
  val platformTarget: PlatformTarget,
  val formatLabel: String,
  val initialDurationMs: Long,
  val finalDurationMs: Long,
  val maxDurationMs: Long,
  val targetMinDurationMs: Long,
  val targetMaxDurationMs: Long,
  val withinDurationCap: Boolean,
  val withinTargetWindow: Boolean,
  val appliedTools: List<AgentToolName>,
  val skippedTools: List<AgentToolName>,
  val silentOrNoSpeechHandled: Boolean,
  val silentOrNoSpeechNote: String,
  val hasVisibleTimelineChanges: Boolean,
  val renderPlanUpdated: Boolean,
  val manualHookSlotPreserved: Boolean,
  val visibleChangesSummary: List<String>,
  val stateRevisionAfter: Long,
  val auditedAtIso: String = Instant.now().toString(),
  val decisionAuditReport: AiDecisionAuditReport? = null,
)

data class PlatformWorkspaceSummary(
  val target: PlatformTarget,
  val formatLabel: String,
  val durationMs: Long,
  val maxDurationMs: Long,
  val withinDurationCap: Boolean,
  val revision: Long,
  val canUndo: Boolean,
  val canRedo: Boolean,
)

object PlatformAuditBuilder {
  /**
   * Identifies user-placed manual hook clips/overlays/subtitles so AI tools never overwrite
   * or delete the user's custom "fotograma gancho".
   */
  fun isManualHookClip(
    clip: TimelineClip,
    timeline: TimelineState,
  ): Boolean {
    if (clip.appliedByAi) return false
    val track = timeline.tracks.find { it.trackId == clip.trackId }
    val trackName = track?.name.orEmpty()
    val trackIsOverlay = track?.isOverlay == true
    val hasHookName =
      clip.label.contains("gancho", ignoreCase = true) ||
        clip.label.contains("hook", ignoreCase = true) ||
        trackName.contains("gancho", ignoreCase = true) ||
        trackName.contains("hook", ignoreCase = true)
    val isUserOpeningOverlayFrame =
      (trackIsOverlay || clip.videoConfig?.isOverlayContent == true) &&
        clip.timelineStartMs <= 1_800L
    return hasHookName || isUserOpeningOverlayFrame
  }

  fun build(
    profile: PlatformEditProfile,
    beforeState: TimelineEditorState,
    afterState: TimelineEditorState,
    steps: List<AgentExecutionStep>,
    hadAudioTrack: Boolean,
    hadSpeechOrTranscript: Boolean,
    runId: String = "platform_${profile.target.shortTag}",
    contextSnapshot: ClipContextSnapshot? = null,
    stepRationales: Map<String, String> = emptyMap(),
    winningPatternsApplied: List<PlatformWinningPattern> = emptyList(),
    optionalVisualHookSuggestion: String? = null,
    voiceNarrationAudit: VoiceNarrationAuditSummary? = null,
  ): PlatformValueAudit {
    val initialDur = beforeState.timeline.totalDurationMs
    val finalDur = afterState.timeline.totalDurationMs
    val withinCap =
      if (profile.enforceStrictMaxDuration) {
        finalDur <= profile.maxDurationMs
      } else {
        finalDur <= profile.maxDurationMs
      }
    val withinTarget = finalDur in profile.targetMinDurationMs..profile.targetMaxDurationMs

    val appliedTools =
      steps.filter { it.status == AgentStepStatus.EXECUTED }.map { it.toolName }.distinct()
    val skippedTools =
      steps.filter { it.status == AgentStepStatus.SKIPPED }.map { it.toolName }.distinct()

    val silentHandled = !hadAudioTrack || !hadSpeechOrTranscript
    val silentNote =
      when {
        !hadAudioTrack ->
          "Sin pista de audio: mezcla y subtítulos de diálogo omitidos de forma segura; encuadre/color aplicados."
        !hadSpeechOrTranscript ->
          "Audio sin voz/transcripción: mezcla y fades aplicados; subtítulos omitidos (sin inventar diálogos)."
        else ->
          "Audio y habla presentes: mezcla nivelada y subtítulos adaptados a ${profile.displayName}."
      }

    val changes = mutableListOf<String>()
    if (beforeState.canvasSpec != afterState.canvasSpec) {
      changes +=
        "Formato ${afterState.canvasSpec.aspectRatioLabel} (${afterState.canvasSpec.width}x${afterState.canvasSpec.height})"
    }
    if (finalDur != initialDur) {
      changes +=
        "Duración ${formatSec(initialDur)} → ${formatSec(finalDur)} (tope ${formatSec(profile.maxDurationMs)})"
    }
    val beforeVideos = beforeState.timeline.clips.filter { it.kind == ClipKind.VIDEO }
    val afterVideos = afterState.timeline.clips.filter { it.kind == ClipKind.VIDEO }
    if (beforeVideos != afterVideos) {
      val hasColor =
        afterVideos.any {
          val vc = it.videoConfig
          vc?.lutPresetId != null || (vc?.sCurveContrast ?: 0f) > 0.01f || (vc?.sharpen ?: 0f) > 0.01f
        }
      val hasCropOrKf =
        afterVideos.any {
          val vc = it.videoConfig
          vc != null && (vc.cropLeft > 0.001f || vc.cropTop > 0.001f || vc.keyframes.isNotEmpty())
        }
      if (hasCropOrKf) changes += "Reencuadre y movimiento en ${afterVideos.size} clip(s)"
      if (hasColor) changes += "Color/FX (${profile.cinemaLookId}) aplicado en ${afterVideos.size} clip(s)"
    }
    val beforeSubs = beforeState.timeline.clips.filter { it.kind == ClipKind.SUBTITLE }
    val afterSubs = afterState.timeline.clips.filter { it.kind == ClipKind.SUBTITLE }
    if (beforeSubs != afterSubs && afterSubs.isNotEmpty()) {
      changes += "${afterSubs.size} subtítulo(s)/gancho(s) en zona segura"
    }
    if (beforeState.timeline.markers != afterState.timeline.markers) {
      changes += "${afterState.timeline.markers.size} marcador(es) en línea de tiempo"
    }
    if (beforeState.customExportConfig != afterState.customExportConfig) {
      changes +=
        "Export ${afterState.customExportConfig.width}x${afterState.customExportConfig.height}@${afterState.customExportConfig.fps}fps"
    }
    if (voiceNarrationAudit?.spoken == true) {
      changes +=
        "Voz IA (${voiceNarrationAudit.languageCode.uppercase()}: ${voiceNarrationAudit.generatedWordCount} pal.) + ${voiceNarrationAudit.syncedSubtitlesCount} subt."
    }

    val timelineChanged = beforeState.timeline != afterState.timeline
    val canvasChanged = beforeState.canvasSpec != afterState.canvasSpec
    val exportChanged = beforeState.customExportConfig != afterState.customExportConfig
    val hasVisibleChanges = (timelineChanged || canvasChanged || exportChanged) && changes.isNotEmpty()
    val renderPlanUpdated = afterState.latestRenderPlan != null &&
      (afterState.latestRenderPlan != beforeState.latestRenderPlan || afterState.stateRevision > beforeState.stateRevision)

    val beforeManualHooks =
      beforeState.timeline.clips.filter { isManualHookClip(it, beforeState.timeline) }
    val afterClipById = afterState.timeline.clips.associateBy { it.clipId }
    val manualHookPreserved =
      beforeManualHooks.all { hookBefore ->
        val hookAfter = afterClipById[hookBefore.clipId]
        hookAfter != null &&
          hookAfter.timelineStartMs == hookBefore.timelineStartMs &&
          hookAfter.timelineEndMs == hookBefore.timelineEndMs &&
          hookAfter.label == hookBefore.label &&
          !hookAfter.appliedByAi
      }

    val resolvedSnapshot =
      contextSnapshot
        ?: ClipContextAnalyzer.analyze(
          state =
            AgentWorkingState(
              projectName = beforeState.projectName,
              timeline = beforeState.timeline,
              assets = beforeState.assets,
              selectedClipId = beforeState.selectedClipId,
              selectedExportPreset = beforeState.selectedExportPreset,
              customExportConfig = beforeState.customExportConfig,
              detectedSilences = beforeState.detectedSilences,
              canvasSpec = beforeState.canvasSpec,
              platformEditProfile = profile,
            ),
          profile = profile,
        )

    val decisionReport =
      AiDecisionAuditBuilder.build(
        runId = runId,
        profile = profile,
        contextSnapshot = resolvedSnapshot,
        beforeState = beforeState,
        afterState = afterState,
        steps = steps,
        stepRationales = stepRationales,
        winningPatternsApplied = winningPatternsApplied,
        optionalVisualHookSuggestion = optionalVisualHookSuggestion,
        manualHookPreserved = manualHookPreserved,
        voiceNarrationAudit = voiceNarrationAudit,
      )

    return PlatformValueAudit(
      platformTarget = profile.target,
      formatLabel = profile.aspectRatioLabel,
      initialDurationMs = initialDur,
      finalDurationMs = finalDur,
      maxDurationMs = profile.maxDurationMs,
      targetMinDurationMs = profile.targetMinDurationMs,
      targetMaxDurationMs = profile.targetMaxDurationMs,
      withinDurationCap = withinCap,
      withinTargetWindow = withinTarget,
      appliedTools = appliedTools,
      skippedTools = skippedTools,
      silentOrNoSpeechHandled = silentHandled,
      silentOrNoSpeechNote = silentNote,
      hasVisibleTimelineChanges = hasVisibleChanges,
      renderPlanUpdated = renderPlanUpdated,
      manualHookSlotPreserved = manualHookPreserved,
      visibleChangesSummary = changes,
      stateRevisionAfter = afterState.stateRevision,
      decisionAuditReport = decisionReport,
    )
  }

  private fun formatSec(ms: Long): String =
    String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)
}
