package com.example.core.ai.agent

import com.example.core.ai.agent.reactive.AgentTriggerEvent
import com.example.core.ai.agent.reactive.ReactiveAiAgent
import com.example.core.export.SeoExportMetadata
import com.example.core.model.AppliedAiAdjustment
import com.example.core.model.CanvasSpec
import com.example.core.model.ClipKind
import com.example.core.model.ExportConfig
import com.example.core.model.MediaType
import com.example.core.model.OverlayContentKind
import com.example.core.model.TimelineState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

enum class AgentStepStatus {
  EXECUTED,
  SKIPPED,
  FAILED,
  ROLLED_BACK,
}

data class AgentStepProgressUpdate(
  val stepIndex: Int,
  val totalSteps: Int,
  val toolName: AgentToolName,
  val status: AgentStepStatus?,
  val statusLabel: String,
  val completedStepsSnapshot: List<AgentExecutionStep>,
  val updatedWorkingState: AgentWorkingState? = null,
)

data class AgentExecutionStep(
  val callId: String,
  val toolName: AgentToolName,
  val parametersSummary: String,
  val status: AgentStepStatus,
  val summary: String,
  val durationMs: Long,
  val affectedClipIds: List<String> = emptyList(),
)

data class AgentChatMessage(
  val messageId: String = "msg_${UUID.randomUUID().toString().take(8)}",
  val isFromUser: Boolean,
  val text: String,
  val timestampIso: String = Instant.now().toString(),
  val steps: List<AgentExecutionStep> = emptyList(),
  val rolledBack: Boolean = false,
)

data class AgentExecutionReport(
  val runId: String,
  val userPrompt: String,
  val planReasoning: String,
  val backendUsed: LocalLlmBackendKind,
  val usedFallback: Boolean,
  val providerNote: String?,
  val steps: List<AgentExecutionStep>,
  val seoMetadata: SeoExportMetadata?,
  val exportTriggered: Boolean,
  val succeeded: Boolean,
  val rolledBackOnError: Boolean,
  val errorMessage: String? = null,
  val totalDurationMs: Long = 0L,
  val platformAudit: PlatformValueAudit? = null,
  val decisionAuditReport: AiDecisionAuditReport? = null,
)

data class AgentStepTimelineDelta(
  val adjustmentId: String,
  val callId: String,
  val toolName: AgentToolName,
  val beforeTimeline: TimelineState,
  val afterTimeline: TimelineState,
  val affectedClipIds: List<String>,
  val beforeCanvasSpec: CanvasSpec? = null,
  val beforeExportConfig: ExportConfig? = null,
)

data class AgentOrchestrationOutcome(
  val finalState: AgentWorkingState,
  val report: AgentExecutionReport,
  val generatedAdjustments: List<AppliedAiAdjustment>,
  val stepDeltas: List<AgentStepTimelineDelta> = emptyList(),
  val platformAudit: PlatformValueAudit? = null,
  val decisionAuditReport: AiDecisionAuditReport? = null,
)

/**
 * Atomic multi-step agentic orchestrator for FrameLine Studio.
 *
 * Plans and executes the 4 consolidated tools strictly off-main on [workDispatcher],
 * guarded by [orchestrationMutex] + [orchestratingFlag] to prevent reentrancy races,
 * evaluates [ClipContextSnapshot] + isolated [PlatformWinningPatternStore] rules before planning,
 * and commits ALL mutations atomically with idempotency marks and [AiDecisionAuditReport] into [stateStore].
 */
class FrameLineAiOrchestrator(
  private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
  val modelBridge: AiModelBridge = LocalHttpLlmBridge(workDispatcher = workDispatcher),
  private val toolRegistry: EditorToolRegistry = EditorToolRegistry(workDispatcher = workDispatcher),
  val stateStore: TimelineEditorStateStore = toolRegistry.stateStore ?: TimelineEditorStateStore(),
  val winningPatternStore: PlatformWinningPatternStore? = null,
  val voiceNarrationAgent: VoiceNarrationAgent = VoiceNarrationAgent(workDispatcher = workDispatcher),
) : ReactiveAiAgent {

  override val agentName: String = "FrameLineAiOrchestrator"

  override var runCount: Int = 0
    private set

  private val orchestrationMutex = Mutex()
  private val orchestratingFlag = AtomicBoolean(false)
  private val _isOrchestrating = MutableStateFlow(false)
  val isOrchestrating: StateFlow<Boolean> = _isOrchestrating.asStateFlow()

  val editorState: StateFlow<TimelineEditorState> = stateStore.state

  var lastOutcome: AgentOrchestrationOutcome? = null
    private set

  override fun shouldRun(event: AgentTriggerEvent): Boolean =
    event is AgentTriggerEvent.ValidatedPlanReady || event is AgentTriggerEvent.SingleAiAdjustmentReverted

  override suspend fun onEvent(event: AgentTriggerEvent): Boolean {
    if (!shouldRun(event)) return false
    when (event) {
      is AgentTriggerEvent.ValidatedPlanReady -> {
        if (!orchestratingFlag.compareAndSet(false, true)) return false
        _isOrchestrating.value = true
        return try {
          orchestrationMutex.withLock {
            withContext(workDispatcher) {
              runCount++
              val validated = event.validatedPlan
              val plan =
                validated.proposal.planResponse.copy(
                  toolCalls = validated.sanitizedToolCalls,
                )
              val willApplyReframeTool =
                plan.toolCalls.any { it.toolName == AgentToolName.FRAMING_AND_MOTION }
              val seedWorking =
                event.workingState.copy(
                  timeline = validated.validatedTimeline,
                  canvasSpec =
                    if (!willApplyReframeTool && validated.proposal.reframePlan != null) {
                      val ref = validated.proposal.reframePlan
                      event.workingState.canvasSpec.copy(
                        width = ref.targetWidth,
                        height = ref.targetHeight,
                        aspectRatioLabel = ref.aspectLabel,
                      )
                    } else {
                      event.workingState.canvasSpec
                    },
                )
              val digest =
                ValidatedEditPlanDigest(
                  planId = validated.proposal.proposalId,
                  passed = validated.passed,
                  violations = validated.violations,
                  undoRedoCoherent = validated.undoRedoCoherent,
                  abCompareCoherent = validated.abCompareCoherent,
                )
              val outcome =
                if (plan.toolCalls.isEmpty()) {
                  stateStore.commit(bumpRevision = true, rebuildRenderPlan = true, recordUndoStep = true) { prev ->
                    prev.copy(
                      timeline = seedWorking.timeline,
                      canvasSpec = seedWorking.canvasSpec,
                      validatedEditPlan = digest,
                    )
                  }
                  AgentOrchestrationOutcome(
                    finalState = seedWorking,
                    report =
                      AgentExecutionReport(
                        runId = "agent_${UUID.randomUUID().toString().take(8)}",
                        userPrompt = validated.proposal.prompt,
                        planReasoning = validated.proposal.justificationSummary,
                        backendUsed = plan.backendUsed,
                        usedFallback = plan.usedFallback,
                        providerNote = plan.providerNote,
                        steps = emptyList(),
                        seoMetadata = seedWorking.seoMetadata,
                        exportTriggered = false,
                        succeeded = true,
                        rolledBackOnError = false,
                      ),
                    generatedAdjustments = emptyList(),
                  )
                } else {
                  executePlanAtomicallyOffMain(
                    userPrompt = validated.proposal.prompt,
                    plan = plan,
                    initialState = seedWorking,
                    validatedDigest = digest,
                    onStepProgress = event.onStepProgress,
                  )
                }
              lastOutcome = outcome
              true
            }
          }
        } finally {
          orchestratingFlag.set(false)
          _isOrchestrating.value = false
        }
      }
      is AgentTriggerEvent.SingleAiAdjustmentReverted -> {
        runCount++
        when {
          event.revertAction != null -> {
            event.revertAction.invoke()
          }
          event.alreadySyncedToStore -> {
            // Already committed atomically by caller into shared TimelineEditorStateStore
          }
          else -> {
            stateStore.commit(bumpRevision = true, rebuildRenderPlan = true, recordUndoStep = true) { prev ->
              val removedIds =
                prev.appliedAiAdjustments
                  .filter { it.adjustmentId == event.adjustmentId }
                  .mapTo(mutableSetOf()) { it.suggestionId }
              val revertedClipIds =
                prev.appliedAiAdjustments
                  .filter { it.adjustmentId == event.adjustmentId }
                  .mapNotNull { it.targetClipId }
                  .toSet()
              prev.copy(
                appliedAiAdjustments = prev.appliedAiAdjustments.filterNot { it.adjustmentId == event.adjustmentId },
                executedStepMarks =
                  if (revertedClipIds.isEmpty()) {
                    emptyList()
                  } else {
                    TimelineEditorStateStore.filterMarksInvalidatedByClips(prev.executedStepMarks, revertedClipIds)
                  },
                timeline =
                  prev.timeline.copy(
                    clips =
                      prev.timeline.clips.map { clip ->
                        if (clip.aiActionId != null && clip.aiActionId in removedIds) {
                          clip.copy(appliedByAi = false, aiActionId = null, summaryLabel = null)
                        } else {
                          clip
                        }
                      },
                  ),
              )
            }
          }
        }
        return true
      }
      else -> return false
    }
  }

  suspend fun runInstruction(
    userPrompt: String,
    initialState: AgentWorkingState,
    endpointConfig: LocalLlmEndpointConfig = LocalLlmEndpointConfig(),
    triggerExportOnFinish: Boolean = true,
    onStepProgress: (AgentStepProgressUpdate) -> Unit = {},
  ): AgentOrchestrationOutcome {
    val startNs = System.nanoTime()
    val runId = "agent_${UUID.randomUUID().toString().take(8)}"

    val hasEditableClip =
      initialState.timeline.clips.any {
        it.isEnabled && (it.kind == ClipKind.VIDEO || it.kind == ClipKind.AUDIO || it.kind == ClipKind.SUBTITLE)
      }
    if (initialState.timeline.clips.isEmpty() || !hasEditableClip) {
      val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
      return AgentOrchestrationOutcome(
        finalState = initialState,
        report =
          AgentExecutionReport(
            runId = runId,
            userPrompt = userPrompt,
            planReasoning = "El timeline no contiene clips multimedia activos para editar.",
            backendUsed = endpointConfig.backendKind,
            usedFallback = false,
            providerNote = null,
            steps = emptyList(),
            seoMetadata = null,
            exportTriggered = false,
            succeeded = false,
            rolledBackOnError = false,
            errorMessage = "Timeline vacío: añade al menos un clip antes de ejecutar el orquestador.",
            totalDurationMs = totalMs,
          ),
        generatedAdjustments = emptyList(),
      )
    }

    if (!orchestratingFlag.compareAndSet(false, true)) {
      val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
      return AgentOrchestrationOutcome(
        finalState = initialState,
        report =
          AgentExecutionReport(
            runId = runId,
            userPrompt = userPrompt,
            planReasoning = "Orquestación ya en progreso",
            backendUsed = endpointConfig.backendKind,
            usedFallback = false,
            providerNote = null,
            steps = emptyList(),
            seoMetadata = null,
            exportTriggered = false,
            succeeded = false,
            rolledBackOnError = false,
            errorMessage = "Ya hay una orden de IA ejecutándose.",
            totalDurationMs = totalMs,
          ),
        generatedAdjustments = emptyList(),
      )
    }

    _isOrchestrating.value = true
    return try {
      orchestrationMutex.withLock {
        withContext(workDispatcher) {
          val contextSnapshot =
            ClipContextAnalyzer.analyze(
              state = initialState,
              profile = initialState.platformEditProfile,
              transcriptHint = initialState.transcriptHint,
            )

          val planningRequest =
            AgentPlanningRequest(
              userPrompt = userPrompt,
              projectName = initialState.projectName,
              totalDurationMs = contextSnapshot.totalDurationMs,
              videoClipCount = contextSnapshot.videoClipCount,
              audioClipCount = contextSnapshot.audioClipCount,
              subtitleClipCount = contextSnapshot.subtitleClipCount,
              hasExistingSubtitles = contextSnapshot.existingSubtitleCount > 0,
              hardwareTierLabel = initialState.hardwareProfile.effectiveTier.label,
              triggerExportOnFinish = triggerExportOnFinish,
              hasAudioTrack = contextSnapshot.hasAudioTrack,
            )

          val planResult = modelBridge.planToolCalls(planningRequest, endpointConfig)
          val rawPlan =
            planResult.getOrElse { err ->
              val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
              return@withContext AgentOrchestrationOutcome(
                finalState = initialState,
                report =
                  AgentExecutionReport(
                    runId = runId,
                    userPrompt = userPrompt,
                    planReasoning = "No se pudo planificar la orden",
                    backendUsed = endpointConfig.backendKind,
                    usedFallback = false,
                    providerNote = null,
                    steps = emptyList(),
                    seoMetadata = null,
                    exportTriggered = false,
                    succeeded = false,
                    rolledBackOnError = true,
                    errorMessage = err.message ?: "Error al planificar herramientas",
                    totalDurationMs = totalMs,
                  ),
                generatedAdjustments = emptyList(),
              )
            }

          // Enforce technical criterion guards on planned tool calls (e.g. never invent/transcribe on speechless clips)
          val guardedToolCalls =
            rawPlan.toolCalls.map { call ->
              when {
                call.toolName == AgentToolName.SUBTITLES_AND_AUDIO && !contextSnapshot.hasSpeech -> {
                  val guardedArgs = call.arguments.toMutableMap()
                  guardedArgs["translateSubtitles"] = false
                  guardedArgs["hasSpeech"] = false
                  call.copy(arguments = guardedArgs)
                }
                call.toolName == AgentToolName.VISUAL_FX_AND_COLOR -> {
                  val guardedArgs = call.arguments.toMutableMap()
                  guardedArgs["avoidRedundantFx"] = true
                  call.copy(arguments = guardedArgs)
                }
                else -> call
              }
            }
          val plan = rawPlan.copy(toolCalls = guardedToolCalls)
          val stepRationales = buildStepRationales(plan.toolCalls, contextSnapshot, initialState.platformEditProfile, winningPattern = null)

          val beforeStoreSnapshot = stateStore.current
          val baseOutcome =
            executePlanAtomicallyOffMain(
              runId = runId,
              userPrompt = userPrompt,
              plan = plan,
              initialState = initialState,
              startNs = startNs,
              onStepProgress = onStepProgress,
            )
          if (!baseOutcome.report.succeeded) {
            return@withContext baseOutcome
          }

          val afterStoreSnapshot = stateStore.current
          val beforeAuditState =
            if (beforeStoreSnapshot.timeline.clips.isEmpty() && initialState.timeline.clips.isNotEmpty()) {
              TimelineEditorState(
                projectName = initialState.projectName,
                timeline = initialState.timeline,
                assets = initialState.assets,
                selectedClipId = initialState.selectedClipId,
                canvasSpec = initialState.canvasSpec,
                selectedExportPreset = initialState.selectedExportPreset,
                customExportConfig = initialState.customExportConfig,
                detectedSilences = initialState.detectedSilences,
                stateRevision = beforeStoreSnapshot.stateRevision,
                latestRenderPlan = beforeStoreSnapshot.latestRenderPlan,
                canUndo = beforeStoreSnapshot.canUndo,
              )
            } else {
              beforeStoreSnapshot
            }
          val afterAuditState =
            if (afterStoreSnapshot.timeline.clips.isEmpty() && baseOutcome.finalState.timeline.clips.isNotEmpty()) {
              val mutated = baseOutcome.finalState.timeline != initialState.timeline ||
                baseOutcome.finalState.canvasSpec != initialState.canvasSpec ||
                baseOutcome.finalState.customExportConfig != initialState.customExportConfig
              val syntheticState =
                beforeAuditState.copy(
                  timeline = baseOutcome.finalState.timeline,
                  canvasSpec = baseOutcome.finalState.canvasSpec,
                  customExportConfig = baseOutcome.finalState.customExportConfig,
                  stateRevision = beforeAuditState.stateRevision + if (mutated) 1L else 0L,
                  canUndo = mutated || beforeAuditState.canUndo,
                )
              syntheticState.copy(
                latestRenderPlan = TimelineEditorStateStore.buildRenderPlanFor(syntheticState, initialState.projectRootDir),
              )
            } else {
              afterStoreSnapshot
            }

          val decisionAudit =
            AiDecisionAuditBuilder.build(
              runId = runId,
              profile = initialState.platformEditProfile,
              contextSnapshot = contextSnapshot,
              beforeState = beforeAuditState,
              afterState = afterAuditState,
              steps = baseOutcome.report.steps,
              stepRationales = stepRationales,
            )
          if (stateStore.current.timeline.clips.isNotEmpty()) {
            stateStore.updateLastDecisionAuditReport(decisionAudit)
          }

          val auditedOutcome =
            baseOutcome.copy(
              decisionAuditReport = decisionAudit,
              report = baseOutcome.report.copy(decisionAuditReport = decisionAudit),
            )
          lastOutcome = auditedOutcome
          auditedOutcome
        }
      }
    } finally {
      orchestratingFlag.set(false)
      _isOrchestrating.value = false
    }
  }

  /**
   * Executes an isolated platform-targeted edit pipeline ([PlatformTarget.TIKTOK],
   * [PlatformTarget.YOUTUBE], or [PlatformTarget.FACEBOOK]) completely off-Main on
   * [workDispatcher], protected by [orchestrationMutex] + [orchestratingFlag].
   *
   * Seeds or resumes an isolated workspace in [stateStore], runs the 4 consolidated tools
   * governed by [profile], and attaches a verifiable [PlatformValueAudit] report.
   */
  suspend fun runForPlatform(
    target: PlatformTarget,
    profile: PlatformEditProfile = PlatformEditProfile.forTarget(target),
    triggerExportOnFinish: Boolean = false,
    endpointConfig: LocalLlmEndpointConfig = LocalLlmEndpointConfig(),
    transcriptHint: String? = null,
    voiceConfig: PlatformVoiceConfig? = null,
    onStepProgress: (AgentStepProgressUpdate) -> Unit = {},
  ): AgentOrchestrationOutcome {
    val startNs = System.nanoTime()
    val runId = "platform_${target.shortTag}_${UUID.randomUUID().toString().take(8)}"
    val promptLabel = "Edición aislada para ${profile.displayName}"

    if (!orchestratingFlag.compareAndSet(false, true)) {
      val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
      return AgentOrchestrationOutcome(
        finalState = stateStore.toWorkingState().copy(platformEditProfile = profile),
        report =
          AgentExecutionReport(
            runId = runId,
            userPrompt = promptLabel,
            planReasoning = "Orquestación ya en progreso",
            backendUsed = endpointConfig.backendKind,
            usedFallback = false,
            providerNote = null,
            steps = emptyList(),
            seoMetadata = null,
            exportTriggered = false,
            succeeded = false,
            rolledBackOnError = false,
            errorMessage = "Ya hay una edición de IA ejecutándose.",
            totalDurationMs = totalMs,
          ),
        generatedAdjustments = emptyList(),
      )
    }

    _isOrchestrating.value = true
    return try {
      orchestrationMutex.withLock {
        withContext(workDispatcher) {
          runCount++
          val beforeWorkspaceState = stateStore.switchPlatformWorkspace(target, profile)
          val seedWorkingForContext =
            stateStore.toWorkingState(transcriptHint = transcriptHint).copy(
              platformEditProfile = profile,
            )

          val hasEditableClip =
            seedWorkingForContext.timeline.clips.any {
              it.isEnabled && (it.kind == ClipKind.VIDEO || it.kind == ClipKind.AUDIO || it.kind == ClipKind.SUBTITLE)
            }
          if (seedWorkingForContext.timeline.clips.isEmpty() || !hasEditableClip) {
            val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            return@withContext AgentOrchestrationOutcome(
              finalState = seedWorkingForContext,
              report =
                AgentExecutionReport(
                  runId = runId,
                  userPrompt = promptLabel,
                  planReasoning = "El timeline no contiene clips multimedia activos para editar.",
                  backendUsed = endpointConfig.backendKind,
                  usedFallback = false,
                  providerNote = null,
                  steps = emptyList(),
                  seoMetadata = null,
                  exportTriggered = false,
                  succeeded = false,
                  rolledBackOnError = false,
                  errorMessage = "Timeline vacío: importa al menos un clip antes de seleccionar plataforma.",
                  totalDurationMs = totalMs,
                ),
              generatedAdjustments = emptyList(),
            )
          }

          // 1. Inspect clip & timeline state BEFORE building any tool calls
          val initialSnapshot =
            ClipContextAnalyzer.analyze(
              state = seedWorkingForContext,
              profile = profile,
              transcriptHint = transcriptHint,
            )

          // 2. Inject saved winning pattern rules ONLY for this isolated PlatformTarget
          val winningPattern =
            winningPatternStore?.getPreferredPatternForPlatform(target = target, modeKey = profile.modeKey)
          val effectiveProfile =
            winningPatternStore?.applyWinningPatternToProfile(profile, winningPattern) ?: profile
          if (effectiveProfile != profile) {
            stateStore.switchPlatformWorkspace(target, effectiveProfile)
          }
          val contextSnapshot =
            if (effectiveProfile == profile) {
              initialSnapshot
            } else {
              ClipContextAnalyzer.analyze(
                state = seedWorkingForContext,
                profile = effectiveProfile,
                transcriptHint = transcriptHint,
              )
            }
          val resolvedVoiceConfig = voiceConfig ?: beforeWorkspaceState.voiceConfig
          val workingSeed =
            seedWorkingForContext.copy(
              platformEditProfile = effectiveProfile,
              voiceConfig = resolvedVoiceConfig,
            )

          val hasAudioTrack = contextSnapshot.hasAudioTrack
          val hasSpeechOrTranscript = contextSnapshot.hasSpeech

          val isYoutubeStandard =
            target == PlatformTarget.YOUTUBE && effectiveProfile.youtubeMode == YouTubeFormatMode.STANDARD_16_9
          val rhythmArgs =
            buildMap<String, Any?> {
              put("removeSilences", true)
              put("compactSilencesAggressively", effectiveProfile.compactSilencesAggressively)
              put("preserveNarrativeBreathing", effectiveProfile.preserveNarrativeBreathing)
              put("minSilenceDurationMs", effectiveProfile.minSilenceDurationMs)
              put("respectOptimalWindow", true)
              if (winningPattern != null && contextSnapshot.totalDurationMs > effectiveProfile.targetMaxDurationMs) {
                put("maxClipDurationMs", effectiveProfile.targetMaxDurationMs)
              } else if (effectiveProfile.enforceStrictMaxDuration) {
                put("maxClipDurationMs", effectiveProfile.maxDurationMs)
              }
            }
          val framingArgs =
            buildMap<String, Any?> {
              put("targetWidth", effectiveProfile.targetWidth)
              put("targetHeight", effectiveProfile.targetHeight)
              put("reframeAspectLabel", effectiveProfile.aspectRatioLabel)
              put("motionPresetId", effectiveProfile.motionPresetId)
              put("addIntroZoom", !isYoutubeStandard)
              put("addPanMotion", isYoutubeStandard)
              put(
                "transitionType",
                winningPattern?.preferredTransitionType
                  ?: if (isYoutubeStandard) "CROSS_DISSOLVE" else "ZOOM_IN",
              )
              winningPattern?.preferredTransitionDurationMs?.let { put("transitionDurationMs", it) }
              put("splitIfSingleClip", !isYoutubeStandard)
            }
          val colorArgs =
            buildMap<String, Any?> {
              put("cinemaLookId", effectiveProfile.cinemaLookId)
              put("preferMutedAutoplayContrast", effectiveProfile.preferMutedAutoplayContrast)
              winningPattern?.preferredLutPresetId?.let { put("lutPresetId", it) }
              if (winningPattern?.preferredLutPresetId != null) {
                put("lutStrength", winningPattern.preferredLutStrength)
              }
            }
          val shouldGenerateOrTranslateSubs =
            hasSpeechOrTranscript && (effectiveProfile.shortHookCaptions || effectiveProfile.preferMutedAutoplayContrast)
          val shouldConfigureExport =
            triggerExportOnFinish || hasAudioTrack || hasSpeechOrTranscript || resolvedVoiceConfig.enabled
          val subtitleAndAudioArgs =
            buildMap<String, Any?> {
              put("translateSubtitles", shouldGenerateOrTranslateSubs)
              put("hasSpeech", hasSpeechOrTranscript)
              put("splitForShorts", effectiveProfile.shortHookCaptions)
              put("boldViralStyle", effectiveProfile.shortHookCaptions || effectiveProfile.preferMutedAutoplayContrast)
              put("subtitleVerticalOffset", effectiveProfile.subtitleVerticalOffsetNormalized)
              put("mixAudio", true)
              put("enableAutoDucking", hasAudioTrack || resolvedVoiceConfig.enabled)
              winningPattern?.preferredVoiceVolume?.let { put("voiceVolume", it) }
              winningPattern?.preferredMusicVolume?.let { put("musicVolume", it) }
              if (shouldConfigureExport) {
                put("exportPreset", effectiveProfile.exportPreset.name)
                put("targetWidth", effectiveProfile.targetWidth)
                put("targetHeight", effectiveProfile.targetHeight)
                put("fps", effectiveProfile.targetFps)
                put("triggerExport", triggerExportOnFinish)
                put("targetPlatform", effectiveProfile.displayName)
              }
            }

          val modeToken = effectiveProfile.modeKey
          val plannedCalls =
            listOf(
              ToolCallInvocation(
                callId = "${modeToken}_rhythm",
                toolName = AgentToolName.RHYTHM_AND_CUTS,
                arguments = rhythmArgs,
              ),
              ToolCallInvocation(
                callId = "${modeToken}_framing",
                toolName = AgentToolName.FRAMING_AND_MOTION,
                arguments = framingArgs,
              ),
              ToolCallInvocation(
                callId = "${modeToken}_color",
                toolName = AgentToolName.VISUAL_FX_AND_COLOR,
                arguments = colorArgs,
              ),
              ToolCallInvocation(
                callId = "${modeToken}_subs_audio",
                toolName = AgentToolName.SUBTITLES_AND_AUDIO,
                arguments = subtitleAndAudioArgs,
              ),
            )
          val stepRationales =
            buildStepRationales(
              toolCalls = plannedCalls,
              ctx = contextSnapshot,
              profile = effectiveProfile,
              winningPattern = winningPattern,
            )
          val optionalVisualHookSuggestion =
            if (!hasSpeechOrTranscript && !resolvedVoiceConfig.enabled &&
              (effectiveProfile.shortHookCaptions || effectiveProfile.preferMutedAutoplayContrast)
            ) {
              if (contextSnapshot.manualHookClipIds.isNotEmpty()) {
                "Sin pista de voz: fotograma gancho manual respetado (${contextSnapshot.manualHookClipIds.size} clip(s)); " +
                  "puedes añadir manualmente un texto gancho visual editable sin audio si la plataforma lo requiere."
              } else {
                "Sin pista de voz: se sugiere opcionalmente una capa editable de texto/hook visual al inicio sin inventar diálogos, " +
                  "dejando libre tu espacio de fotograma gancho manual."
              }
            } else {
              null
            }

          val reasoningSuffix =
            winningPattern?.let { " · Patrón ganador '${it.title}' inyectado" }.orEmpty()
          val plan =
            AgentPlanResponse(
              planId = "plan_$runId",
              reasoningSummary =
                "Perfil ${effectiveProfile.displayName} (${effectiveProfile.aspectRatioLabel}, tope ${effectiveProfile.maxDurationMs / 1000L}s) " +
                  "con análisis previo (${contextSnapshot.durationRelation.label})$reasoningSuffix preservando fotograma gancho manual.",
              toolCalls = plannedCalls,
              backendUsed = endpointConfig.backendKind,
              usedFallback = false,
              providerNote = "Perfil determinista con criterio técnico (${effectiveProfile.modeKey})$reasoningSuffix",
            )

          var capturedVoiceStage: VoiceNarrationStageResult? = null
          val preSubtitlesHook: (suspend (ToolCallInvocation, AgentWorkingState) -> Pair<ToolCallInvocation, AgentWorkingState>)? =
            if (resolvedVoiceConfig.enabled) {
              { subCall, midState ->
                val postCutContext =
                  ClipContextAnalyzer.analyze(
                    state = midState,
                    profile = effectiveProfile,
                    transcriptHint = transcriptHint,
                  ).copy(
                    hasSpeech = contextSnapshot.hasSpeech,
                    isSilentClip = contextSnapshot.isSilentClip,
                    isAmbientWithoutSpeech = contextSnapshot.isAmbientWithoutSpeech,
                  )
                val stage =
                  voiceNarrationAgent.prepareVoiceStage(
                    target = target,
                    profile = effectiveProfile,
                    contextSnapshot = postCutContext,
                    workingState = midState,
                    voiceConfig = resolvedVoiceConfig,
                    winningPattern = winningPattern,
                  )
                capturedVoiceStage = stage
                if (stage.plan.shouldSpeak && stage.plan.segments.isNotEmpty()) {
                  val nextArgs =
                    subCall.arguments.toMutableMap().apply {
                      put("translateSubtitles", true)
                      put("hasSpeech", true)
                      put("enableAutoDucking", true)
                      put("voiceLanguageCode", stage.plan.language.code)
                      put("voiceSegmentCount", stage.plan.segments.size)
                      put("voiceScriptHash", stage.plan.fullScriptText.hashCode())
                    }
                  val nextWorking =
                    stage.updatedWorkingState.copy(
                      voiceConfig = resolvedVoiceConfig,
                      voiceSubtitleSegments = stage.plan.segments,
                      voiceLanguage = stage.plan.language,
                      voiceTriggerTrackId = stage.voiceTrackId,
                    )
                  subCall.copy(arguments = nextArgs) to nextWorking
                } else {
                  subCall to stage.updatedWorkingState.copy(voiceConfig = resolvedVoiceConfig)
                }
              }
            } else {
              null
            }

          val baseOutcome =
            executePlanAtomicallyOffMain(
              runId = runId,
              userPrompt = promptLabel,
              plan = plan,
              initialState = workingSeed,
              startNs = startNs,
              onStepProgress = onStepProgress,
              preSubtitlesHook = preSubtitlesHook,
            )

          val afterWorkspaceState = stateStore.current
          val voiceStage = capturedVoiceStage
          val syncedVoiceSubtitles =
            if (voiceStage?.plan?.shouldSpeak == true) {
              afterWorkspaceState.timeline.clips.count {
                it.kind == ClipKind.SUBTITLE && it.isEnabled && !PlatformAuditBuilder.isManualHookClip(it, afterWorkspaceState.timeline)
              }
            } else {
              0
            }
          val preliminaryConfirm =
            if (afterWorkspaceState.stateRevision > beforeWorkspaceState.stateRevision) {
              "Voz IA visible en editor (Rev ${afterWorkspaceState.stateRevision}), RenderPlan reconstruido y Undo/Redo listo para ${target.displayName}."
            } else {
              "Estado de voz evaluado sin mutación innecesaria en ${target.displayName}."
            }
          val voiceAudit =
            voiceStage?.let {
              VoiceNarrationAgent.buildAuditSummary(
                stageResult = it,
                syncedSubtitlesCount = syncedVoiceSubtitles,
                editorConfirmationMessage = preliminaryConfirm,
              )
            }
          stateStore.updatePlatformVoiceState(
            voiceConfig = resolvedVoiceConfig,
            voicePlan = voiceStage?.plan,
            voiceAudit = voiceAudit,
          )

          val finalWorkspaceState = stateStore.current
          val audit =
            PlatformAuditBuilder.build(
              profile = effectiveProfile,
              beforeState = beforeWorkspaceState,
              afterState = finalWorkspaceState,
              steps = baseOutcome.report.steps,
              hadAudioTrack = hasAudioTrack || (voiceStage?.plan?.shouldSpeak == true),
              hadSpeechOrTranscript = hasSpeechOrTranscript || (voiceStage?.plan?.shouldSpeak == true),
              runId = runId,
              contextSnapshot = contextSnapshot,
              stepRationales = stepRationales,
              winningPatternsApplied = listOfNotNull(winningPattern),
              optionalVisualHookSuggestion = optionalVisualHookSuggestion,
              voiceNarrationAudit = voiceAudit,
            )
          stateStore.updateLastPlatformAudit(audit)

          val auditedOutcome =
            baseOutcome.copy(
              platformAudit = audit,
              decisionAuditReport = audit.decisionAuditReport,
              report =
                baseOutcome.report.copy(
                  platformAudit = audit,
                  decisionAuditReport = audit.decisionAuditReport,
                ),
            )
          lastOutcome = auditedOutcome
          auditedOutcome
        }
      }
    } finally {
      orchestratingFlag.set(false)
      _isOrchestrating.value = false
    }
  }

  /**
   * Ejecuta exclusivamente el Agente de Voz Inteligente sobre la variante aislada de [target],
   * respetando criterio previo, duración real tras cortes, [ManualHookFrameSpec], auto-ducking,
   * sincronización de subtítulos en `SUBTITLES_AND_AUDIO`, reconstrucción de `latestRenderPlan`
   * e historial Undo/Redo aislado.
   */
  suspend fun runVoiceNarrationForPlatform(
    target: PlatformTarget,
    voiceConfig: PlatformVoiceConfig,
    profile: PlatformEditProfile = PlatformEditProfile.forTarget(target),
    endpointConfig: LocalLlmEndpointConfig = LocalLlmEndpointConfig(),
    transcriptHint: String? = null,
    onStepProgress: (AgentStepProgressUpdate) -> Unit = {},
  ): AgentOrchestrationOutcome {
    val startNs = System.nanoTime()
    val runId = "voice_${target.shortTag}_${UUID.randomUUID().toString().take(8)}"
    val promptLabel = "Agente de Voz IA (${voiceConfig.language.code}) para ${profile.displayName}"

    if (!orchestratingFlag.compareAndSet(false, true)) {
      val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
      return AgentOrchestrationOutcome(
        finalState = stateStore.toWorkingState().copy(platformEditProfile = profile, voiceConfig = voiceConfig),
        report =
          AgentExecutionReport(
            runId = runId,
            userPrompt = promptLabel,
            planReasoning = "Orquestación ya en progreso",
            backendUsed = endpointConfig.backendKind,
            usedFallback = false,
            providerNote = null,
            steps = emptyList(),
            seoMetadata = null,
            exportTriggered = false,
            succeeded = false,
            rolledBackOnError = false,
            errorMessage = "Ya hay una operación de IA ejecutándose.",
            totalDurationMs = totalMs,
          ),
        generatedAdjustments = emptyList(),
      )
    }

    _isOrchestrating.value = true
    return try {
      orchestrationMutex.withLock {
        withContext(workDispatcher) {
          runCount++
          val beforeWorkspaceState = stateStore.switchPlatformWorkspace(target, profile)
          stateStore.updatePlatformVoiceState(voiceConfig = voiceConfig)

          val winningPattern =
            winningPatternStore?.getPreferredPatternForPlatform(target = target, modeKey = profile.modeKey)
          val effectiveProfile =
            winningPatternStore?.applyWinningPatternToProfile(profile, winningPattern) ?: profile

          val seedWorking =
            stateStore.toWorkingState(transcriptHint = transcriptHint).copy(
              platformEditProfile = effectiveProfile,
              voiceConfig = voiceConfig,
            )
          val contextSnapshot =
            ClipContextAnalyzer.analyze(
              state = seedWorking,
              profile = effectiveProfile,
              transcriptHint = transcriptHint,
            )

          val voiceStage =
            voiceNarrationAgent.prepareVoiceStage(
              target = target,
              profile = effectiveProfile,
              contextSnapshot = contextSnapshot,
              workingState = seedWorking,
              voiceConfig = voiceConfig,
              winningPattern = winningPattern,
            )

          if (!voiceStage.plan.shouldSpeak || voiceStage.plan.segments.isEmpty()) {
            val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            val voiceAudit =
              VoiceNarrationAgent.buildAuditSummary(
                stageResult = voiceStage,
                syncedSubtitlesCount = 0,
                editorConfirmationMessage = voiceStage.plan.omissionReason ?: voiceStage.plan.decisionReason,
              )
            val skipStep =
              AgentExecutionStep(
                callId = "${effectiveProfile.modeKey}_voice_subs",
                toolName = AgentToolName.SUBTITLES_AND_AUDIO,
                parametersSummary = "lang=${voiceConfig.language.code} · mode=${voiceConfig.mode.name}",
                status = AgentStepStatus.SKIPPED,
                summary = voiceAudit.decisionOrOmissionReason,
                durationMs = totalMs,
              )
            stateStore.updatePlatformVoiceState(
              voiceConfig = voiceConfig,
              voicePlan = voiceStage.plan,
              voiceAudit = voiceAudit,
            )
            val afterState = stateStore.current
            val audit =
              PlatformAuditBuilder.build(
                profile = effectiveProfile,
                beforeState = beforeWorkspaceState,
                afterState = afterState,
                steps = listOf(skipStep),
                hadAudioTrack = contextSnapshot.hasAudioTrack,
                hadSpeechOrTranscript = contextSnapshot.hasSpeech,
                runId = runId,
                contextSnapshot = contextSnapshot,
                stepRationales = mapOf(skipStep.callId to voiceAudit.decisionOrOmissionReason),
                winningPatternsApplied = listOfNotNull(winningPattern),
                voiceNarrationAudit = voiceAudit,
              )
            stateStore.updateLastPlatformAudit(audit)
            val skippedOutcome =
              AgentOrchestrationOutcome(
                finalState = seedWorking,
                report =
                  AgentExecutionReport(
                    runId = runId,
                    userPrompt = promptLabel,
                    planReasoning = voiceAudit.decisionOrOmissionReason,
                    backendUsed = endpointConfig.backendKind,
                    usedFallback = false,
                    providerNote = "Agente de voz omitido por criterio contextual",
                    steps = listOf(skipStep),
                    seoMetadata = seedWorking.seoMetadata,
                    exportTriggered = false,
                    succeeded = true,
                    rolledBackOnError = false,
                    totalDurationMs = totalMs,
                    platformAudit = audit,
                    decisionAuditReport = audit.decisionAuditReport,
                  ),
                generatedAdjustments = emptyList(),
                platformAudit = audit,
                decisionAuditReport = audit.decisionAuditReport,
              )
            lastOutcome = skippedOutcome
            return@withContext skippedOutcome
          }

          val subCall =
            ToolCallInvocation(
              callId = "${effectiveProfile.modeKey}_voice_subs_${voiceConfig.language.code}",
              toolName = AgentToolName.SUBTITLES_AND_AUDIO,
              arguments =
                buildMap {
                  put("translateSubtitles", true)
                  put("hasSpeech", true)
                  put("splitForShorts", effectiveProfile.shortHookCaptions)
                  put("boldViralStyle", effectiveProfile.shortHookCaptions || effectiveProfile.preferMutedAutoplayContrast)
                  put("subtitleVerticalOffset", effectiveProfile.subtitleVerticalOffsetNormalized)
                  put("mixAudio", true)
                  put("enableAutoDucking", true)
                  put("voiceLanguageCode", voiceStage.plan.language.code)
                  put("voiceSegmentCount", voiceStage.plan.segments.size)
                  put("voiceScriptHash", voiceStage.plan.fullScriptText.hashCode())
                  winningPattern?.preferredVoiceVolume?.let { put("voiceVolume", it) }
                  winningPattern?.preferredMusicVolume?.let { put("musicVolume", it) }
                },
            )
          val plan =
            AgentPlanResponse(
              planId = "vplan_${voiceStage.plan.planId}",
              reasoningSummary = voiceStage.plan.decisionReason,
              toolCalls = listOf(subCall),
              backendUsed = endpointConfig.backendKind,
              usedFallback = false,
              providerNote = "Agente de Voz (${voiceStage.plan.language.code}) + SUBTITLES_AND_AUDIO",
            )
          val voiceWorkingSeed =
            voiceStage.updatedWorkingState.copy(
              voiceConfig = voiceConfig,
              voiceSubtitleSegments = voiceStage.plan.segments,
              voiceLanguage = voiceStage.plan.language,
              voiceTriggerTrackId = voiceStage.voiceTrackId,
            )

          val baseOutcome =
            executePlanAtomicallyOffMain(
              runId = runId,
              userPrompt = promptLabel,
              plan = plan,
              initialState = seedWorking,
              startNs = startNs,
              onStepProgress = onStepProgress,
              preSubtitlesHook = { call, _ -> call to voiceWorkingSeed },
            )

          val afterState = stateStore.current
          val syncedVoiceSubtitles =
            afterState.timeline.clips.count {
              it.kind == ClipKind.SUBTITLE && it.isEnabled && !PlatformAuditBuilder.isManualHookClip(it, afterState.timeline)
            }
          val confirmMsg =
            if (afterState.stateRevision > beforeWorkspaceState.stateRevision) {
              "Voz IA (${voiceStage.plan.language.code}) aplicada en ${target.displayName}: ${voiceStage.addedVoiceClipIds.size} segmento(s), " +
                "$syncedVoiceSubtitles subtítulo(s), RenderPlan reconstruido (Rev ${afterState.stateRevision}) y Undo/Redo listo."
            } else {
              "Estado de voz verificado por idempotencia en ${target.displayName}."
            }
          val voiceAudit =
            VoiceNarrationAgent.buildAuditSummary(
              stageResult = voiceStage,
              syncedSubtitlesCount = syncedVoiceSubtitles,
              editorConfirmationMessage = confirmMsg,
            )
          stateStore.updatePlatformVoiceState(
            voiceConfig = voiceConfig,
            voicePlan = voiceStage.plan,
            voiceAudit = voiceAudit,
          )
          val updatedAfterState = stateStore.current
          val audit =
            PlatformAuditBuilder.build(
              profile = effectiveProfile,
              beforeState = beforeWorkspaceState,
              afterState = updatedAfterState,
              steps = baseOutcome.report.steps,
              hadAudioTrack = true,
              hadSpeechOrTranscript = true,
              runId = runId,
              contextSnapshot = contextSnapshot,
              stepRationales = mapOf(subCall.callId to voiceStage.plan.decisionReason),
              winningPatternsApplied = listOfNotNull(winningPattern),
              voiceNarrationAudit = voiceAudit,
            )
          stateStore.updateLastPlatformAudit(audit)

          val finalOutcome =
            baseOutcome.copy(
              platformAudit = audit,
              decisionAuditReport = audit.decisionAuditReport,
              report =
                baseOutcome.report.copy(
                  platformAudit = audit,
                  decisionAuditReport = audit.decisionAuditReport,
                ),
            )
          lastOutcome = finalOutcome
          finalOutcome
        }
      }
    } finally {
      orchestratingFlag.set(false)
      _isOrchestrating.value = false
    }
  }

  private fun buildStepRationales(
    toolCalls: List<ToolCallInvocation>,
    ctx: ClipContextSnapshot,
    profile: PlatformEditProfile?,
    winningPattern: PlatformWinningPattern?,
  ): Map<String, String> {
    val label = profile?.displayName ?: "Estudio"
    val durSec = String.format(java.util.Locale.US, "%.1fs", ctx.totalDurationMs / 1000.0)
    val patNote =
      winningPattern?.let { " (regla patrón ganador '${it.title}')" }.orEmpty()
    return toolCalls.associate { call ->
      val rationale =
        when (call.toolName) {
          AgentToolName.RHYTHM_AND_CUTS ->
            when {
              winningPattern != null && ctx.totalDurationMs > (profile?.targetMaxDurationMs ?: ctx.totalDurationMs) ->
                "Duración actual ($durSec) supera objetivo del patrón ganador '${winningPattern.title}' " +
                  "(${(profile?.targetMaxDurationMs ?: winningPattern.preferredDurationMs) / 1000L}s) en $label; se recorta respetando tope."
              !ctx.alreadyMeetsDurationCap && ctx.maxDurationMs != null ->
                "Duración actual ($durSec) excede el tope de $label (${ctx.maxDurationMs / 1000L}s); se recorta sin sacrificar el gancho manual."
              ctx.realSilenceSegmentsCount > 0 ->
                "Duración dentro de tope ($durSec) con ${ctx.realSilenceSegmentsCount} pausa(s) muerta(s) real(es); solo se limpian silencios reales."
              else ->
                "Duración actual ($durSec) ya cumple $label (${ctx.durationRelation.label}) sin pausas muertas reales; se evita sobre-cortar tomas válidas."
            }
          AgentToolName.FRAMING_AND_MOTION ->
            "Encuadre ${ctx.existingAspectRatioLabel} → ${profile?.aspectRatioLabel ?: "objetivo"} " +
              "y movimiento ${profile?.motionPresetId ?: "dinámico"} para $label$patNote."
          AgentToolName.VISUAL_FX_AND_COLOR ->
            if (ctx.existingLutIds.isNotEmpty()) {
              "Se detectaron LUTs previos (${ctx.existingLutIds.joinToString(", ")}); se valida gradación $label$patNote sin duplicar efectos."
            } else {
              "Se propone look ${profile?.cinemaLookId ?: "estudio"} para $label$patNote" +
                if (profile?.preferMutedAutoplayContrast == true) " con refuerzo de contraste para autoplay mudo." else "."
            }
          AgentToolName.SUBTITLES_AND_AUDIO ->
            when {
              ctx.isSilentClip ->
                "Clip mudo sin pista de audio ni diálogo: no se intenta transcribir silencio ni se inventan subtítulos; gancho manual libre."
              ctx.isAmbientWithoutSpeech ->
                "Audio ambiental/música sin pista de voz ni transcripción: se nivela mezcla sin inventar diálogos ni transcribir silencio."
              else ->
                "Pista con voz/diálogo detectada: subtítulos en zona segura (${profile?.subtitleVerticalOffsetNormalized ?: -0.14f}) " +
                  "y mezcla optimizada para $label$patNote."
            }
        }
      call.callId to rationale
    }
  }

  /**
   * Off-Main suspend entry point executing every tool in [workDispatcher]/[ioDispatcher].
   */
  suspend fun executePlanAtomicallyOffMain(
    runId: String = "agent_${UUID.randomUUID().toString().take(8)}",
    userPrompt: String,
    plan: AgentPlanResponse,
    initialState: AgentWorkingState,
    startNs: Long = System.nanoTime(),
    validatedDigest: ValidatedEditPlanDigest? = null,
    onStepProgress: (AgentStepProgressUpdate) -> Unit = {},
    preSubtitlesHook: (suspend (ToolCallInvocation, AgentWorkingState) -> Pair<ToolCallInvocation, AgentWorkingState>)? = null,
  ): AgentOrchestrationOutcome =
    withContext(workDispatcher) {
      executePlanInternal(
        runId = runId,
        userPrompt = userPrompt,
        plan = plan,
        initialState = initialState,
        startNs = startNs,
        validatedDigest = validatedDigest,
        onStepProgress = onStepProgress,
        preSubtitlesHook = preSubtitlesHook,
        stepExecutor = { call, ws -> toolRegistry.executeOffMain(call, ws, syncToStore = false) },
      )
    }

  /**
   * Executes a pre-built or strict-JSON-parsed list of [ToolCallInvocation]s atomically.
   * Preserved synchronously for unit tests; coroutine callers should prefer [executePlanAtomicallyOffMain].
   */
  fun executePlanAtomically(
    runId: String = "agent_${UUID.randomUUID().toString().take(8)}",
    userPrompt: String,
    plan: AgentPlanResponse,
    initialState: AgentWorkingState,
    startNs: Long = System.nanoTime(),
    validatedDigest: ValidatedEditPlanDigest? = null,
    onStepProgress: (AgentStepProgressUpdate) -> Unit = {},
  ): AgentOrchestrationOutcome {
    var workingState = initialState
    val completedSteps = mutableListOf<AgentExecutionStep>()
    val adjustments = mutableListOf<AppliedAiAdjustment>()
    val stepDeltas = mutableListOf<AgentStepTimelineDelta>()
    val nowIso = Instant.now().toString()
    val totalSteps = plan.toolCalls.size.coerceAtLeast(1)

    for ((index, call) in plan.toolCalls.withIndex()) {
      onStepProgress(
        AgentStepProgressUpdate(
          stepIndex = index + 1,
          totalSteps = totalSteps,
          toolName = call.toolName,
          status = null,
          statusLabel = "Paso ${index + 1}/$totalSteps · Ejecutando ${call.toolName.displayName}…",
          completedStepsSnapshot = completedSteps.toList(),
        ),
      )
      val stepStartNs = System.nanoTime()
      val beforeStepTimeline = workingState.timeline
      val beforeStepCanvas = workingState.canvasSpec
      val beforeStepExportConfig = workingState.customExportConfig
      val res = toolRegistry.execute(call, workingState, syncToStore = false)
      val stepMs = ((System.nanoTime() - stepStartNs) / 1_000_000L).coerceAtLeast(1L)

      val outcome = res.getOrNull()
      if (outcome == null) {
        return handleStepFailure(
          runId = runId,
          userPrompt = userPrompt,
          plan = plan,
          initialState = initialState,
          startNs = startNs,
          completedSteps = completedSteps,
          call = call,
          index = index,
          totalSteps = totalSteps,
          stepMs = stepMs,
          err = res.exceptionOrNull(),
          onStepProgress = onStepProgress,
        )
      }

      workingState = outcome.updatedState
      val stepStatus = if (outcome.skipped) AgentStepStatus.SKIPPED else AgentStepStatus.EXECUTED
      val stepEntry =
        AgentExecutionStep(
          callId = call.callId,
          toolName = call.toolName,
          parametersSummary = outcome.parametersSummary,
          status = stepStatus,
          summary = outcome.summary,
          durationMs = stepMs,
          affectedClipIds = outcome.affectedClipIds,
        )
      completedSteps += stepEntry
      onStepProgress(
        AgentStepProgressUpdate(
          stepIndex = index + 1,
          totalSteps = totalSteps,
          toolName = call.toolName,
          status = stepStatus,
          statusLabel = "Paso ${index + 1}/$totalSteps · ${call.toolName.displayName}: ${outcome.summary}",
          completedStepsSnapshot = completedSteps.toList(),
          updatedWorkingState = workingState,
        ),
      )

      if (!outcome.skipped) {
        val adjId = "agent_adj_${UUID.randomUUID().toString().take(6)}"
        adjustments +=
          AppliedAiAdjustment(
            adjustmentId = adjId,
            suggestionId = call.callId,
            category = outcome.category,
            title = call.toolName.displayName,
            rationale = outcome.summary,
            targetClipId = outcome.affectedClipIds.firstOrNull(),
            parametersSummary = outcome.parametersSummary,
            appliedAtIso = nowIso,
            modeLabel = "Orquestador Agéntico · ${plan.backendUsed.name}",
            appliedByAi = true,
            aiActionId = call.callId,
            summaryLabel = outcome.summary,
          )
        stepDeltas +=
          AgentStepTimelineDelta(
            adjustmentId = adjId,
            callId = call.callId,
            toolName = call.toolName,
            beforeTimeline = beforeStepTimeline,
            afterTimeline = outcome.updatedState.timeline,
            affectedClipIds = outcome.affectedClipIds,
            beforeCanvasSpec = beforeStepCanvas,
            beforeExportConfig = beforeStepExportConfig,
          )
      }
    }

    return commitAndBuildSuccessOutcome(
      runId = runId,
      userPrompt = userPrompt,
      plan = plan,
      initialState = initialState,
      workingState = workingState,
      startNs = startNs,
      validatedDigest = validatedDigest,
      completedSteps = completedSteps,
      adjustments = adjustments,
      stepDeltas = stepDeltas,
    )
  }

  private suspend inline fun executePlanInternal(
    runId: String,
    userPrompt: String,
    plan: AgentPlanResponse,
    initialState: AgentWorkingState,
    startNs: Long,
    validatedDigest: ValidatedEditPlanDigest?,
    crossinline onStepProgress: (AgentStepProgressUpdate) -> Unit,
    noinline preSubtitlesHook: (suspend (ToolCallInvocation, AgentWorkingState) -> Pair<ToolCallInvocation, AgentWorkingState>)? = null,
    crossinline stepExecutor: suspend (ToolCallInvocation, AgentWorkingState) -> Result<ToolExecutionResult>,
  ): AgentOrchestrationOutcome {
    var workingState = initialState
    val completedSteps = mutableListOf<AgentExecutionStep>()
    val adjustments = mutableListOf<AppliedAiAdjustment>()
    val stepDeltas = mutableListOf<AgentStepTimelineDelta>()
    val nowIso = Instant.now().toString()
    val totalSteps = plan.toolCalls.size.coerceAtLeast(1)

    for ((index, rawCall) in plan.toolCalls.withIndex()) {
      val (call, preparedWorkingState) =
        if (rawCall.toolName == AgentToolName.SUBTITLES_AND_AUDIO && preSubtitlesHook != null) {
          preSubtitlesHook(rawCall, workingState)
        } else {
          rawCall to workingState
        }
      workingState = preparedWorkingState

      onStepProgress(
        AgentStepProgressUpdate(
          stepIndex = index + 1,
          totalSteps = totalSteps,
          toolName = call.toolName,
          status = null,
          statusLabel = "Paso ${index + 1}/$totalSteps · Ejecutando ${call.toolName.displayName}…",
          completedStepsSnapshot = completedSteps.toList(),
        ),
      )
      val stepStartNs = System.nanoTime()
      val beforeStepTimeline = workingState.timeline
      val beforeStepCanvas = workingState.canvasSpec
      val beforeStepExportConfig = workingState.customExportConfig
      val res = stepExecutor(call, workingState)
      val stepMs = ((System.nanoTime() - stepStartNs) / 1_000_000L).coerceAtLeast(1L)

      val outcome = res.getOrNull()
      if (outcome == null) {
        return handleStepFailure(
          runId = runId,
          userPrompt = userPrompt,
          plan = plan,
          initialState = initialState,
          startNs = startNs,
          completedSteps = completedSteps,
          call = call,
          index = index,
          totalSteps = totalSteps,
          stepMs = stepMs,
          err = res.exceptionOrNull(),
          onStepProgress = onStepProgress,
        )
      }

      workingState = outcome.updatedState
      val stepStatus = if (outcome.skipped) AgentStepStatus.SKIPPED else AgentStepStatus.EXECUTED
      val stepEntry =
        AgentExecutionStep(
          callId = call.callId,
          toolName = call.toolName,
          parametersSummary = outcome.parametersSummary,
          status = stepStatus,
          summary = outcome.summary,
          durationMs = stepMs,
          affectedClipIds = outcome.affectedClipIds,
        )
      completedSteps += stepEntry
      onStepProgress(
        AgentStepProgressUpdate(
          stepIndex = index + 1,
          totalSteps = totalSteps,
          toolName = call.toolName,
          status = stepStatus,
          statusLabel = "Paso ${index + 1}/$totalSteps · ${call.toolName.displayName}: ${outcome.summary}",
          completedStepsSnapshot = completedSteps.toList(),
          updatedWorkingState = workingState,
        ),
      )

      if (!outcome.skipped) {
        val adjId = "agent_adj_${UUID.randomUUID().toString().take(6)}"
        adjustments +=
          AppliedAiAdjustment(
            adjustmentId = adjId,
            suggestionId = call.callId,
            category = outcome.category,
            title = call.toolName.displayName,
            rationale = outcome.summary,
            targetClipId = outcome.affectedClipIds.firstOrNull(),
            parametersSummary = outcome.parametersSummary,
            appliedAtIso = nowIso,
            modeLabel = "Orquestador Agéntico · ${plan.backendUsed.name}",
            appliedByAi = true,
            aiActionId = call.callId,
            summaryLabel = outcome.summary,
          )
        stepDeltas +=
          AgentStepTimelineDelta(
            adjustmentId = adjId,
            callId = call.callId,
            toolName = call.toolName,
            beforeTimeline = beforeStepTimeline,
            afterTimeline = outcome.updatedState.timeline,
            affectedClipIds = outcome.affectedClipIds,
            beforeCanvasSpec = beforeStepCanvas,
            beforeExportConfig = beforeStepExportConfig,
          )
      }
    }

    return commitAndBuildSuccessOutcome(
      runId = runId,
      userPrompt = userPrompt,
      plan = plan,
      initialState = initialState,
      workingState = workingState,
      startNs = startNs,
      validatedDigest = validatedDigest,
      completedSteps = completedSteps,
      adjustments = adjustments,
      stepDeltas = stepDeltas,
    )
  }

  private inline fun handleStepFailure(
    runId: String,
    userPrompt: String,
    plan: AgentPlanResponse,
    initialState: AgentWorkingState,
    startNs: Long,
    completedSteps: List<AgentExecutionStep>,
    call: ToolCallInvocation,
    index: Int,
    totalSteps: Int,
    stepMs: Long,
    err: Throwable?,
    onStepProgress: (AgentStepProgressUpdate) -> Unit,
  ): AgentOrchestrationOutcome {
    val rolledBackSteps =
      completedSteps.map { it.copy(status = AgentStepStatus.ROLLED_BACK) } +
        AgentExecutionStep(
          callId = call.callId,
          toolName = call.toolName,
          parametersSummary = call.arguments.entries.joinToString(", ") { "${it.key}=${it.value}" },
          status = AgentStepStatus.FAILED,
          summary = err?.message ?: "Fallo al ejecutar ${call.toolName.toolId}",
          durationMs = stepMs,
        )
    onStepProgress(
      AgentStepProgressUpdate(
        stepIndex = index + 1,
        totalSteps = totalSteps,
        toolName = call.toolName,
        status = AgentStepStatus.FAILED,
        statusLabel = "Paso ${index + 1}/$totalSteps falló · Rollback atómico ejecutado",
        completedStepsSnapshot = rolledBackSteps,
        updatedWorkingState = initialState,
      ),
    )
    val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
    val failedOutcome =
      AgentOrchestrationOutcome(
        finalState = initialState,
        report =
          AgentExecutionReport(
            runId = runId,
            userPrompt = userPrompt,
            planReasoning = plan.reasoningSummary,
            backendUsed = plan.backendUsed,
            usedFallback = plan.usedFallback,
            providerNote = plan.providerNote,
            steps = rolledBackSteps,
            seoMetadata = null,
            exportTriggered = false,
            succeeded = false,
            rolledBackOnError = true,
            errorMessage = "Rollback atómico activado en ${call.toolName.toolId}: ${err?.message ?: "error"}",
            totalDurationMs = totalMs,
          ),
        generatedAdjustments = emptyList(),
      )
    lastOutcome = failedOutcome
    return failedOutcome
  }

  private fun commitAndBuildSuccessOutcome(
    runId: String,
    userPrompt: String,
    plan: AgentPlanResponse,
    initialState: AgentWorkingState,
    workingState: AgentWorkingState,
    startNs: Long,
    validatedDigest: ValidatedEditPlanDigest?,
    completedSteps: List<AgentExecutionStep>,
    adjustments: List<AppliedAiAdjustment>,
    stepDeltas: List<AgentStepTimelineDelta>,
  ): AgentOrchestrationOutcome {
    val didMutate = adjustments.isNotEmpty() || workingState.timeline != initialState.timeline
    if (didMutate) {
      stateStore.applyWorkingState(
        working = workingState,
        addedAdjustments = adjustments,
        replaceAdjustments = false,
        bumpRevision = true,
        recordUndoStep = true,
        rootDir = workingState.projectRootDir,
        validatedPlanDigest = validatedDigest,
        updatedExecutedStepMarks = workingState.executedStepMarks,
      )
    }

    val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
    val outcome =
      AgentOrchestrationOutcome(
        finalState = workingState,
        report =
          AgentExecutionReport(
            runId = runId,
            userPrompt = userPrompt,
            planReasoning = plan.reasoningSummary,
            backendUsed = plan.backendUsed,
            usedFallback = plan.usedFallback,
            providerNote = plan.providerNote,
            steps = completedSteps,
            seoMetadata = workingState.seoMetadata,
            exportTriggered = workingState.pendingExportDispatch?.triggerImmediately == true,
            succeeded = true,
            rolledBackOnError = false,
            totalDurationMs = totalMs,
          ),
        generatedAdjustments = adjustments,
        stepDeltas = stepDeltas,
      )
    lastOutcome = outcome
    return outcome
  }
}
