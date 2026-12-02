package com.example.core.ai.agent

import com.example.core.model.BuiltInLutPresets
import com.example.core.model.ClipKind
import com.example.core.model.MediaType
import com.example.core.model.OverlayContentKind
import com.example.core.model.TimelineClip
import com.example.core.model.TimelineState
import com.example.core.model.TrackType
import java.time.Instant
import java.util.Locale
import kotlin.math.abs

enum class DurationWindowRelation(val label: String) {
  UNDER_TARGET_MIN("Por debajo de ventana óptima"),
  WITHIN_OPTIMAL_WINDOW("Dentro de ventana óptima"),
  ABOVE_OPTIMAL_WITHIN_CAP("Dentro del tope (sobre ventana óptima)"),
  EXCEEDS_PLATFORM_CAP("Excede el tope máximo de plataforma"),
}

/**
 * Structured pre-planning snapshot of the real clip and active timeline state.
 * Inspected before building tool calls so the planner enforces technical editorial criterion.
 */
data class ClipContextSnapshot(
  val totalDurationMs: Long,
  val videoClipCount: Int,
  val audioClipCount: Int,
  val subtitleClipCount: Int,
  val hasAudioTrack: Boolean,
  val hasSpeech: Boolean,
  val isSilentClip: Boolean,
  val isAmbientWithoutSpeech: Boolean,
  val platformTarget: PlatformTarget?,
  val maxDurationMs: Long?,
  val targetMinDurationMs: Long?,
  val targetMaxDurationMs: Long?,
  val durationRelation: DurationWindowRelation,
  val alreadyMeetsDurationCap: Boolean,
  val alreadyInOptimalWindow: Boolean,
  val existingLutIds: List<String>,
  val existingAspectRatioLabel: String,
  val existingCanvasWidth: Int,
  val existingCanvasHeight: Int,
  val existingTransitionCount: Int,
  val existingMotionKeyframeCount: Int,
  val existingSubtitleCount: Int,
  val manualHookClipIds: List<String>,
  val realSilenceSegmentsCount: Int,
  val realSilenceTotalMs: Long,
  val activeEffectsSummary: List<String>,
  val summaryText: String,
  val manualHookSpec: ManualHookFrameSpec = ManualHookFrameSpec(),
)

data class AuditedToolDecision(
  val toolName: AgentToolName,
  val executed: Boolean,
  val rationale: String,
  val parametersSummary: String,
  val outcomeDetail: String,
  val affectedClipIds: List<String> = emptyList(),
  val isIdempotentSkip: Boolean = false,
)

data class AuditedAppliedChange(
  val toolName: AgentToolName,
  val rationale: String,
  val parametersSummary: String,
  val resultSummary: String,
  val affectedClipIds: List<String>,
)

data class AuditedSkippedAction(
  val toolName: AgentToolName,
  val rationale: String,
  val skipReason: String,
  val isIdempotentSkip: Boolean = false,
)

data class EditorVisibilityConfirmation(
  val timelineChanged: Boolean,
  val renderPlanUpdated: Boolean,
  val recordedInUndoHistory: Boolean,
  val canUndoAfter: Boolean,
  val stateRevisionBefore: Long,
  val stateRevisionAfter: Long,
  val manualHookPreserved: Boolean,
  val confirmationMessage: String,
)

/**
 * Auditable, human-readable Spanish report explaining:
 * 1) Why each action was proposed (`rationale` tied to clip metrics and platform target),
 * 2) What was applied vs. skipped (`appliedChanges` vs `skippedActions`),
 * 3) Explicit confirmation that the active timeline, `latestRenderPlan`, and Undo/Redo history updated.
 */
data class AiDecisionAuditReport(
  val runId: String,
  val platformTarget: PlatformTarget?,
  val platformLabel: String,
  val contextSnapshot: ClipContextSnapshot,
  val appliedWinningPatternIds: List<String> = emptyList(),
  val winningPatternSummary: String? = null,
  val decisions: List<AuditedToolDecision>,
  val appliedChanges: List<AuditedAppliedChange>,
  val skippedActions: List<AuditedSkippedAction>,
  val optionalVisualHookSuggestion: String? = null,
  val editorVisibilityConfirmation: EditorVisibilityConfirmation,
  val auditedAtIso: String = Instant.now().toString(),
  val voiceNarrationAudit: VoiceNarrationAuditSummary? = null,
)

object ClipContextAnalyzer {
  fun analyze(
    state: AgentWorkingState,
    profile: PlatformEditProfile? = state.platformEditProfile,
    transcriptHint: String? = state.transcriptHint,
  ): ClipContextSnapshot {
    val tl = state.timeline
    val assetById = state.assets.associateBy { it.assetId }
    val overlayTrackIds = tl.tracks.filter { it.isOverlay }.mapTo(mutableSetOf()) { it.trackId }

    val primaryVideos =
      tl.clips.filter {
        it.kind == ClipKind.VIDEO &&
          it.isEnabled &&
          it.trackId !in overlayTrackIds &&
          it.videoConfig?.isOverlayContent != true
      }
    val audioClips = tl.clips.filter { it.kind == ClipKind.AUDIO && it.isEnabled }
    val nonHookSubs =
      tl.clips.filter {
        it.kind == ClipKind.SUBTITLE &&
          it.isEnabled &&
          !PlatformAuditBuilder.isManualHookClip(it, tl)
      }

    val isAudioCapableVideo: (TimelineClip) -> Boolean = { clip ->
      val vc = clip.videoConfig
      val isNonAudioOverlay =
        vc?.overlayKind == OverlayContentKind.IMAGE ||
          vc?.overlayKind == OverlayContentKind.STICKER ||
          vc?.overlayKind == OverlayContentKind.LOGO ||
          !vc?.stickerId.isNullOrBlank() ||
          clip.assetId?.let { id -> assetById[id]?.type == MediaType.IMAGE } == true
      !isNonAudioOverlay && (clip.assetId?.let { id -> assetById[id]?.fingerprint?.hasAudio } != false)
    }

    val hasAudioTrack = audioClips.isNotEmpty() || primaryVideos.any { isAudioCapableVideo(it) }
    val hasVoiceoverClip =
      audioClips.any { clip ->
        clip.label.contains("voz", ignoreCase = true) ||
          clip.label.contains("voice", ignoreCase = true) ||
          clip.label.contains("speech", ignoreCase = true) ||
          clip.label.contains("dialog", ignoreCase = true) ||
          clip.label.contains("locuc", ignoreCase = true)
      }
    val hasSpeech =
      hasAudioTrack &&
        (!transcriptHint.isNullOrBlank() || nonHookSubs.isNotEmpty() || hasVoiceoverClip)

    val totalDur = tl.totalDurationMs
    val maxDur = profile?.maxDurationMs
    val targetMin = profile?.targetMinDurationMs
    val targetMax = profile?.targetMaxDurationMs

    val durationRelation =
      when {
        maxDur != null && totalDur > maxDur -> DurationWindowRelation.EXCEEDS_PLATFORM_CAP
        targetMax != null && totalDur > targetMax -> DurationWindowRelation.ABOVE_OPTIMAL_WITHIN_CAP
        targetMin != null && totalDur < targetMin -> DurationWindowRelation.UNDER_TARGET_MIN
        else -> DurationWindowRelation.WITHIN_OPTIMAL_WINDOW
      }
    val alreadyMeetsCap = maxDur == null || totalDur <= maxDur
    val alreadyOptimal =
      alreadyMeetsCap &&
        (targetMin == null || totalDur >= targetMin) &&
        (targetMax == null || totalDur <= targetMax)

    val existingLuts =
      tl.clips
        .mapNotNull { it.videoConfig?.lutPresetId ?: it.adjustmentConfig?.lutPresetId }
        .filter { it.isNotBlank() && it != BuiltInLutPresets.ID_NONE }
        .distinct()

    val transitionCount =
      tl.clips.count { it.kind == ClipKind.VIDEO && (it.videoConfig?.transitionIn != null || it.videoConfig?.transitionOut != null) }
    val motionKfCount =
      primaryVideos.sumOf { it.videoConfig?.keyframes?.size ?: 0 }
    val manualHookClips =
      tl.clips.filter { PlatformAuditBuilder.isManualHookClip(it, tl) }
    val manualHookIds = manualHookClips.map { it.clipId }
    val manualHookSpec =
      ManualHookFrameSpec(
        hookClipIds = manualHookIds,
        reservedStartMs = manualHookClips.minOfOrNull { it.timelineStartMs } ?: 0L,
        reservedEndMs = manualHookClips.maxOfOrNull { it.timelineEndMs } ?: 0L,
        labelSummary = manualHookClips.joinToString(", ") { it.label }.takeIf { it.isNotBlank() },
      )

    val realSilences =
      state.detectedSilences.filter { seg ->
        val minMs = profile?.minSilenceDurationMs ?: 200L
        (seg.endMs - seg.startMs) >= minMs
      }
    val realSilenceTotalMs = realSilences.sumOf { (it.endMs - it.startMs).coerceAtLeast(0L) }

    val effectsSummary =
      buildList {
        if (existingLuts.isNotEmpty()) add("LUT: ${existingLuts.joinToString(", ")}")
        if (transitionCount > 0) add("$transitionCount transición(es)")
        if (motionKfCount > 0) add("$motionKfCount keyframe(s) de cámara")
        if (nonHookSubs.isNotEmpty()) add("${nonHookSubs.size} subtítulo(s)")
        if (manualHookIds.isNotEmpty()) add("${manualHookIds.size} gancho(s) manual(es)")
      }

    val audioLabel =
      when {
        !hasAudioTrack -> "clip mudo (sin audio)"
        !hasSpeech -> "audio ambiental/música sin voz"
        else -> "pista con voz/transcripción"
      }
    val durLabel =
      if (maxDur != null) {
        "${formatSec(totalDur)} / tope ${formatSec(maxDur)} (${durationRelation.label})"
      } else {
        formatSec(totalDur)
      }
    val summary =
      "Contexto: ${primaryVideos.size} vídeo(s) · $durLabel · $audioLabel · formato ${state.canvasSpec.aspectRatioLabel}" +
        if (effectsSummary.isNotEmpty()) " · previo: ${effectsSummary.joinToString(", ")}" else ""

    return ClipContextSnapshot(
      totalDurationMs = totalDur,
      videoClipCount = primaryVideos.size,
      audioClipCount = audioClips.size,
      subtitleClipCount = nonHookSubs.size,
      hasAudioTrack = hasAudioTrack,
      hasSpeech = hasSpeech,
      isSilentClip = !hasAudioTrack,
      isAmbientWithoutSpeech = hasAudioTrack && !hasSpeech,
      platformTarget = profile?.target,
      maxDurationMs = maxDur,
      targetMinDurationMs = targetMin,
      targetMaxDurationMs = targetMax,
      durationRelation = durationRelation,
      alreadyMeetsDurationCap = alreadyMeetsCap,
      alreadyInOptimalWindow = alreadyOptimal,
      existingLutIds = existingLuts,
      existingAspectRatioLabel = state.canvasSpec.aspectRatioLabel,
      existingCanvasWidth = state.canvasSpec.width,
      existingCanvasHeight = state.canvasSpec.height,
      existingTransitionCount = transitionCount,
      existingMotionKeyframeCount = motionKfCount,
      existingSubtitleCount = tl.clips.count { it.kind == ClipKind.SUBTITLE && it.isEnabled },
      manualHookClipIds = manualHookIds,
      realSilenceSegmentsCount = realSilences.size,
      realSilenceTotalMs = realSilenceTotalMs,
      activeEffectsSummary = effectsSummary,
      summaryText = summary,
      manualHookSpec = manualHookSpec,
    )
  }

  private fun formatSec(ms: Long): String =
    String.format(Locale.US, "%.1fs", ms / 1000.0)
}

object AiDecisionAuditBuilder {
  fun build(
    runId: String,
    profile: PlatformEditProfile?,
    contextSnapshot: ClipContextSnapshot,
    beforeState: TimelineEditorState,
    afterState: TimelineEditorState,
    steps: List<AgentExecutionStep>,
    stepRationales: Map<String, String> = emptyMap(),
    winningPatternsApplied: List<PlatformWinningPattern> = emptyList(),
    optionalVisualHookSuggestion: String? = null,
    manualHookPreserved: Boolean = true,
    voiceNarrationAudit: VoiceNarrationAuditSummary? = null,
  ): AiDecisionAuditReport {
    val platformLabel = profile?.displayName ?: "Estudio General"
    val decisions =
      steps.map { step ->
        val rationale =
          stepRationales[step.callId]
            ?: defaultRationaleForStep(step, profile, contextSnapshot)
        val executed = step.status == AgentStepStatus.EXECUTED
        val isIdempotent =
          step.status == AgentStepStatus.SKIPPED &&
            (step.summary.contains("idempotencia", ignoreCase = true) ||
              step.summary.contains("ya aplicado", ignoreCase = true) ||
              step.summary.contains("ya configurados", ignoreCase = true) ||
              step.summary.contains("ya cumple", ignoreCase = true))
        AuditedToolDecision(
          toolName = step.toolName,
          executed = executed,
          rationale = rationale,
          parametersSummary = step.parametersSummary,
          outcomeDetail = step.summary,
          affectedClipIds = step.affectedClipIds,
          isIdempotentSkip = isIdempotent,
        )
      }

    val appliedChanges =
      decisions.filter { it.executed }.map { d ->
        AuditedAppliedChange(
          toolName = d.toolName,
          rationale = d.rationale,
          parametersSummary = d.parametersSummary,
          resultSummary = d.outcomeDetail,
          affectedClipIds = d.affectedClipIds,
        )
      }

    val skippedActions =
      decisions.filter { !it.executed }.map { d ->
        AuditedSkippedAction(
          toolName = d.toolName,
          rationale = d.rationale,
          skipReason = d.outcomeDetail,
          isIdempotentSkip = d.isIdempotentSkip,
        )
      }.toMutableList()
    if (!contextSnapshot.hasSpeech && (voiceNarrationAudit == null || !voiceNarrationAudit.spoken)) {
      val subDecision = decisions.firstOrNull { it.toolName == AgentToolName.SUBTITLES_AND_AUDIO }
      if (subDecision != null && subDecision.executed &&
        skippedActions.none { it.toolName == AgentToolName.SUBTITLES_AND_AUDIO }
      ) {
        skippedActions +=
          AuditedSkippedAction(
            toolName = AgentToolName.SUBTITLES_AND_AUDIO,
            rationale =
              if (contextSnapshot.isSilentClip) {
                "Clip mudo sin pista de audio ni diálogo: no se transcribe silencio ni se inventan subtítulos."
              } else {
                "Audio ambiental/música sin voz ni transcripción: no se transcriben silencios ni se inventan diálogos."
              },
            skipReason =
              "Subtítulos omitidos limpiamente (sin pista de voz detectada; solo mezcla/configuración segura)",
            isIdempotentSkip = false,
          )
      }
    }

    val timelineChanged = beforeState.timeline != afterState.timeline ||
      beforeState.canvasSpec != afterState.canvasSpec ||
      beforeState.customExportConfig != afterState.customExportConfig
    val renderPlanUpdated =
      afterState.latestRenderPlan != null &&
        (afterState.latestRenderPlan != beforeState.latestRenderPlan || afterState.stateRevision > beforeState.stateRevision)
    val revisionBumped = afterState.stateRevision > beforeState.stateRevision
    val recordedInUndo = if (timelineChanged) afterState.canUndo else true

    val scopeName = profile?.target?.displayName ?: "editor"
    val confirmationMessage =
      when {
        appliedChanges.isEmpty() && skippedActions.isNotEmpty() ->
          "Sin mutaciones en $scopeName (Rev ${afterState.stateRevision}): todas las herramientas evaluadas se omitieron de forma segura."
        timelineChanged && renderPlanUpdated && afterState.canUndo ->
          "Confirmado en editor (Rev ${beforeState.stateRevision} → ${afterState.stateRevision}): timeline actualizado, RenderPlan reconstruido y registrado en Undo/Redo de $scopeName."
        timelineChanged && renderPlanUpdated ->
          "Confirmado en editor (Rev ${beforeState.stateRevision} → ${afterState.stateRevision}): timeline y RenderPlan actualizados en $scopeName."
        else ->
          "Estado revisado en $scopeName (Rev ${afterState.stateRevision})."
      }

    val winningSummary =
      winningPatternsApplied.takeIf { it.isNotEmpty() }?.joinToString(" · ") { pat ->
        val metric = pat.performanceNote.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        "${pat.title}$metric"
      }

    return AiDecisionAuditReport(
      runId = runId,
      platformTarget = profile?.target,
      platformLabel = platformLabel,
      contextSnapshot = contextSnapshot,
      appliedWinningPatternIds = winningPatternsApplied.map { it.patternId },
      winningPatternSummary = winningSummary,
      decisions = decisions,
      appliedChanges = appliedChanges,
      skippedActions = skippedActions,
      optionalVisualHookSuggestion = optionalVisualHookSuggestion,
      editorVisibilityConfirmation =
        EditorVisibilityConfirmation(
          timelineChanged = timelineChanged,
          renderPlanUpdated = renderPlanUpdated,
          recordedInUndoHistory = recordedInUndo && (revisionBumped || !timelineChanged),
          canUndoAfter = afterState.canUndo,
          stateRevisionBefore = beforeState.stateRevision,
          stateRevisionAfter = afterState.stateRevision,
          manualHookPreserved = manualHookPreserved,
          confirmationMessage = confirmationMessage,
        ),
      voiceNarrationAudit = voiceNarrationAudit,
    )
  }

  private fun defaultRationaleForStep(
    step: AgentExecutionStep,
    profile: PlatformEditProfile?,
    ctx: ClipContextSnapshot,
  ): String {
    val targetLabel = profile?.displayName ?: "la edición actual"
    return when (step.toolName) {
      AgentToolName.RHYTHM_AND_CUTS ->
        when {
          !ctx.alreadyMeetsDurationCap && ctx.maxDurationMs != null ->
            "Duración inicial (${formatSec(ctx.totalDurationMs)}) excede tope de $targetLabel (${formatSec(ctx.maxDurationMs)}); ajuste necesario para cumplir la plataforma."
          ctx.realSilenceSegmentsCount > 0 ->
            "Se detectaron ${ctx.realSilenceSegmentsCount} pausa(s) muerta(s) real(es) (${formatSec(ctx.realSilenceTotalMs)}); se prioriza limpiar solo pausas muertas."
          else ->
            "Evaluación de ritmo y duración para $targetLabel (${formatSec(ctx.totalDurationMs)}) evitando sobre-cortar tomas válidas."
        }
      AgentToolName.FRAMING_AND_MOTION ->
        "Adaptación de lienzo desde ${ctx.existingAspectRatioLabel} hacia ${profile?.aspectRatioLabel ?: "encuadre objetivo"} y movimiento de cámara para $targetLabel."
      AgentToolName.VISUAL_FX_AND_COLOR ->
        if (ctx.existingLutIds.isNotEmpty()) {
          "Revisión de color/FX para $targetLabel evitando duplicar LUTs previos (${ctx.existingLutIds.joinToString(", ")})."
        } else {
          "Gradación de color y FX optimizada para reproducción en $targetLabel."
        }
      AgentToolName.SUBTITLES_AND_AUDIO ->
        when {
          ctx.isSilentClip ->
            "Clip mudo sin pista de audio ni diálogo: no se inventan subtítulos ni se intenta transcribir silencio."
          ctx.isAmbientWithoutSpeech ->
            "Audio sin voz/diálogo detectado: nivelación de mezcla sin transcribir ni inventar diálogos."
          else ->
            "Pista con voz/subtítulos detectada: adaptación de subtítulos en zona segura y mezcla de audio para $targetLabel."
        }
    }
  }

  private fun formatSec(ms: Long): String =
    String.format(Locale.US, "%.1fs", ms / 1000.0)
}
