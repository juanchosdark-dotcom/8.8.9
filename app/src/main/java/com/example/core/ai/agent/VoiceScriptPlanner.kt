package com.example.core.ai.agent

import com.example.core.model.ClipKind
import com.example.core.model.TimelineClip
import com.example.core.model.TimelineState
import java.util.Locale
import java.util.UUID
import kotlin.math.floor
import kotlin.math.min

/**
 * Planificador determinista de guiones y presupuesto real de palabras para [VoiceNarrationAgent].
 *
 * Evalúa:
 *  - [PlatformTarget] y [PlatformEditProfile] (ritmo, ventanas de duración, zona segura).
 *  - [ClipContextSnapshot] (presencia de habla previa, audio ambiental, cortes activos y [ManualHookFrameSpec]).
 *  - [PlatformWinningPattern] aislado para esa plataforma.
 *  - [PlatformVoiceConfig] (idioma `es`, `en`, etc., estilo y modo).
 */
class VoiceScriptPlanner {

  fun plan(
    target: PlatformTarget,
    profile: PlatformEditProfile,
    contextSnapshot: ClipContextSnapshot,
    timeline: TimelineState,
    voiceConfig: PlatformVoiceConfig,
    winningPattern: PlatformWinningPattern? = null,
    projectName: String = "FrameLine",
  ): VoiceNarrationPlan {
    val planId = "vplan_${target.shortTag}_${UUID.randomUUID().toString().take(8)}"
    val effectiveStyle = voiceConfig.resolvedStyle(target, profile)
    val manualHook = contextSnapshot.manualHookSpec

    val activeCutIntervals = resolveActiveCutSafeIntervals(timeline, profile, manualHook)
    val totalSafeMs = activeCutIntervals.sumOf { (it.last - it.first).coerceAtLeast(0L) }
    val windowStart = activeCutIntervals.firstOrNull()?.first ?: manualHook.reservedEndMs
    val windowEnd = activeCutIntervals.lastOrNull()?.last ?: timeline.totalDurationMs

    val rawMaxWords =
      floor((totalSafeMs / 1000.0) * effectiveStyle.wordsPerSecond * BUDGET_SAFETY_FACTOR).toInt()
    val maxWords = rawMaxWords.coerceAtLeast(if (totalSafeMs >= MIN_SPEAKABLE_MS) MIN_BUDGET_WORDS else 0)
    val wordBudget =
      VoiceWordBudget(
        effectiveDurationMs = totalSafeMs,
        speechWindowStartMs = windowStart,
        speechWindowEndMs = windowEnd,
        wordsPerSecond = effectiveStyle.wordsPerSecond,
        maxWords = maxWords,
        cutSafeIntervalsMs = activeCutIntervals,
      )

    if (!voiceConfig.enabled || voiceConfig.mode == VoiceNarrationMode.DISABLED) {
      val reason = "Agente de voz desactivado para ${profile.displayName}."
      return omittedPlan(
        planId = planId,
        target = target,
        reason = reason,
        voiceConfig = voiceConfig,
        style = effectiveStyle,
        wordBudget = wordBudget,
        winningPattern = winningPattern,
      )
    }

    if (contextSnapshot.hasSpeech && voiceConfig.mode == VoiceNarrationMode.AUTO_CONTEXT) {
      val reason =
        "Diálogo original claro detectado: se omite voz IA en modo Auto para no pisar el habla original " +
          "(cambia a '${VoiceNarrationMode.EXPLICIT_NARRATION.displayName}' si deseas doblaje o narración superpuesta)."
      return omittedPlan(
        planId = planId,
        target = target,
        reason = reason,
        voiceConfig = voiceConfig,
        style = effectiveStyle,
        wordBudget = wordBudget,
        winningPattern = winningPattern,
      )
    }

    if (totalSafeMs < MIN_SPEAKABLE_MS || maxWords < MIN_BUDGET_WORDS || activeCutIntervals.isEmpty()) {
      val reason =
        "Duración útil insuficiente (${formatSec(totalSafeMs)}) tras respetar cortes y gancho manual " +
          "para locutar sin atropellar el ritmo."
      return omittedPlan(
        planId = planId,
        target = target,
        reason = reason,
        voiceConfig = voiceConfig,
        style = effectiveStyle,
        wordBudget = wordBudget,
        winningPattern = winningPattern,
      )
    }

    val overlayIds = timeline.tracks.filter { it.isOverlay }.mapTo(mutableSetOf()) { it.trackId }
    val primaryClips =
      timeline.clips
        .filter {
          it.kind == ClipKind.VIDEO &&
            it.isEnabled &&
            it.trackId !in overlayIds &&
            it.videoConfig?.isOverlayContent != true &&
            !PlatformAuditBuilder.isManualHookClip(it, timeline)
        }
        .sortedBy { it.timelineStartMs }

    val subjectPhrase = sanitizeProjectSubject(projectName, voiceConfig.language)
    val templateSegments =
      composeRoleCandidates(
        target = target,
        profile = profile,
        language = voiceConfig.language,
        style = effectiveStyle,
        subject = subjectPhrase,
        totalSafeMs = totalSafeMs,
        hasManualHook = manualHook.hasManualHook,
        winningPattern = winningPattern,
        isDubbingOverOriginal = contextSnapshot.hasSpeech,
      )

    val budgetedCandidates = enforceWordBudget(templateSegments, maxWords)
    val timedSegments =
      allocateSegmentsWithinCuts(
        candidates = budgetedCandidates,
        intervals = activeCutIntervals,
        primaryClips = primaryClips,
        wordsPerSecond = effectiveStyle.wordsPerSecond,
      )

    if (timedSegments.isEmpty()) {
      val reason =
        "No fue posible ajustar segmentos dentro de los tramos activos sin invadir cortes de ritmo o el gancho manual."
      return omittedPlan(
        planId = planId,
        target = target,
        reason = reason,
        voiceConfig = voiceConfig,
        style = effectiveStyle,
        wordBudget = wordBudget,
        winningPattern = winningPattern,
      )
    }

    val fullScript = timedSegments.joinToString(" ") { it.text }
    val actualWordCount = timedSegments.sumOf { it.wordCount }
    val estimatedDurationMs =
      (timedSegments.last().endMs - timedSegments.first().startMs).coerceAtLeast(0L)

    val contextTag =
      when {
        contextSnapshot.hasSpeech -> "modo doblaje/narración explícita con auto-ducking"
        contextSnapshot.isAmbientWithoutSpeech -> "audio ambiental sin diálogo previo"
        else -> "clip sin diálogo previo"
      }
    val hookNote =
      if (manualHook.hasManualHook) {
        ", respetando gancho manual (${formatSec(manualHook.reservedStartMs)}–${formatSec(manualHook.reservedEndMs)})"
      } else {
        ""
      }
    val patternNote =
      winningPattern?.let { " · patrón ganador '${it.title}'" }.orEmpty()
    val decisionReason =
      "Guion ${voiceConfig.language.displayName} (${voiceConfig.language.code}) ajustado a $actualWordCount/$maxWords palabras " +
        "en ${formatSec(totalSafeMs)} útiles ($contextTag$hookNote$patternNote)."

    return VoiceNarrationPlan(
      planId = planId,
      platformTarget = target,
      shouldSpeak = true,
      decisionReason = decisionReason,
      omissionReason = null,
      language = voiceConfig.language,
      style = effectiveStyle,
      mode = voiceConfig.mode,
      wordBudget = wordBudget,
      generatedWordCount = actualWordCount,
      fullScriptText = fullScript,
      segments = timedSegments,
      estimatedDurationMs = estimatedDurationMs,
      manualHookPreserved = true,
      appliedWinningPatternTitle = winningPattern?.title,
    )
  }

  private fun omittedPlan(
    planId: String,
    target: PlatformTarget,
    reason: String,
    voiceConfig: PlatformVoiceConfig,
    style: VoiceStyle,
    wordBudget: VoiceWordBudget,
    winningPattern: PlatformWinningPattern?,
  ): VoiceNarrationPlan =
    VoiceNarrationPlan(
      planId = planId,
      platformTarget = target,
      shouldSpeak = false,
      decisionReason = reason,
      omissionReason = reason,
      language = voiceConfig.language,
      style = style,
      mode = voiceConfig.mode,
      wordBudget = wordBudget,
      generatedWordCount = 0,
      fullScriptText = "",
      segments = emptyList(),
      estimatedDurationMs = 0L,
      manualHookPreserved = true,
      appliedWinningPatternTitle = winningPattern?.title,
    )

  /**
   * Calcula tramos seguros alineados con los clips activos de vídeo, evitando el rango reservado
   * por [ManualHookFrameSpec] y dejando márgenes de seguridad en los límites de cada corte.
   */
  private fun resolveActiveCutSafeIntervals(
    timeline: TimelineState,
    profile: PlatformEditProfile,
    manualHook: ManualHookFrameSpec,
  ): List<LongRange> {
    val overlayIds = timeline.tracks.filter { it.isOverlay }.mapTo(mutableSetOf()) { it.trackId }
    val activeVideos =
      timeline.clips
        .filter {
          it.kind == ClipKind.VIDEO &&
            it.isEnabled &&
            it.trackId !in overlayIds &&
            it.videoConfig?.isOverlayContent != true &&
            !PlatformAuditBuilder.isManualHookClip(it, timeline)
        }
        .sortedBy { it.timelineStartMs }

    if (activeVideos.isEmpty()) return emptyList()

    val hookFloorMs =
      if (manualHook.hasManualHook) {
        (manualHook.reservedEndMs + HOOK_CLEARANCE_MS).coerceAtLeast(0L)
      } else {
        OPENING_BREATH_MS
      }
    val platformTailCeilingMs =
      (timeline.totalDurationMs.coerceAtMost(profile.maxDurationMs) - TAIL_CLEARANCE_MS).coerceAtLeast(hookFloorMs)

    val rawIntervals = mutableListOf<LongRange>()
    for ((idx, clip) in activeVideos.withIndex()) {
      val cutInMargin = if (idx == 0) hookFloorMs else clip.timelineStartMs + CUT_BOUNDARY_MARGIN_MS
      val start = maxOf(clip.timelineStartMs + CUT_BOUNDARY_MARGIN_MS, cutInMargin, hookFloorMs)
      val end = minOf(clip.timelineEndMs - CUT_BOUNDARY_MARGIN_MS, platformTailCeilingMs)
      if (end - start >= MIN_SEGMENT_INTERVAL_MS) {
        rawIntervals += start..end
      }
    }
    return rawIntervals
  }

  private fun composeRoleCandidates(
    target: PlatformTarget,
    profile: PlatformEditProfile,
    language: VoiceLanguage,
    style: VoiceStyle,
    subject: String,
    totalSafeMs: Long,
    hasManualHook: Boolean,
    winningPattern: PlatformWinningPattern?,
    isDubbingOverOriginal: Boolean,
  ): List<Pair<VoiceSegmentRole, String>> {
    val isShortWindow = totalSafeMs < 7_000L
    val isStandardYoutube = target == PlatformTarget.YOUTUBE && profile.youtubeMode == YouTubeFormatMode.STANDARD_16_9
    val patternHint =
      winningPattern?.title?.takeIf { it.isNotBlank() }?.let { "clave" }.orEmpty()

    return when (language) {
      VoiceLanguage.ENGLISH -> {
        val hook =
          when {
            hasManualHook -> "Look closely at what happens next in $subject."
            target == PlatformTarget.TIKTOK -> "Wait for this detail in $subject right now."
            isStandardYoutube -> "Let us walk through the key moment in $subject."
            target == PlatformTarget.FACEBOOK -> "Here is the key takeaway from $subject today."
            else -> "Watch how $subject transforms in seconds."
          }
        val dev =
          when {
            style == VoiceStyle.NARRATIVE_CALM ->
              "Each transition keeps clean pacing, balanced framing, and clear visual focus from start to finish."
            isDubbingOverOriginal ->
              "Follow every visual beat while this concise voiceover highlights the main shift cleanly."
            target == PlatformTarget.FACEBOOK ->
              "Notice the crisp contrast, steady framing, and clear story designed to hold attention."
            else ->
              "Check how every cut locks right onto the beat with sharp framing and clean contrast."
          }
        val closing =
          when {
            target == PlatformTarget.TIKTOK -> "Save this look and try it next."
            target == PlatformTarget.YOUTUBE -> "Subscribe for the full breakdown ahead."
            else -> "Share your take in the comments."
          }
        if (isShortWindow) {
          listOf(VoiceSegmentRole.HOOK to hook, VoiceSegmentRole.CLOSING to closing)
        } else {
          listOf(
            VoiceSegmentRole.HOOK to hook,
            VoiceSegmentRole.DEVELOPMENT to dev,
            VoiceSegmentRole.CLOSING to closing,
          )
        }
      }

      VoiceLanguage.PORTUGUESE -> {
        val hook =
          if (hasManualHook) {
            "Veja o detalhe principal em $subject agora."
          } else {
            "Repare nesta transformação em $subject passo a passo."
          }
        val dev = "Cada corte acompanha o ritmo visual com enquadramento limpo e contraste firme."
        val closing = "Salve esta ideia e comente o que achou."
        if (isShortWindow) {
          listOf(VoiceSegmentRole.HOOK to hook, VoiceSegmentRole.CLOSING to closing)
        } else {
          listOf(
            VoiceSegmentRole.HOOK to hook,
            VoiceSegmentRole.DEVELOPMENT to dev,
            VoiceSegmentRole.CLOSING to closing,
          )
        }
      }

      VoiceLanguage.FRENCH -> {
        val hook =
          if (hasManualHook) {
            "Regardez la suite de $subject en détail."
          } else {
            "Découvrez comment $subject évolue image par image."
          }
        val dev = "Chaque coupe suit le rythme avec un cadrage précis et une lumière équilibrée."
        val closing = "Enregistrez ce montage pour votre prochain projet."
        if (isShortWindow) {
          listOf(VoiceSegmentRole.HOOK to hook, VoiceSegmentRole.CLOSING to closing)
        } else {
          listOf(
            VoiceSegmentRole.HOOK to hook,
            VoiceSegmentRole.DEVELOPMENT to dev,
            VoiceSegmentRole.CLOSING to closing,
          )
        }
      }

      VoiceLanguage.SPANISH -> {
        val hook =
          when {
            hasManualHook -> "Mira cómo sigue este plano en $subject."
            target == PlatformTarget.TIKTOK -> "Fíjate en este giro visual de $subject ahora."
            isStandardYoutube -> "Analicemos paso a paso la escena principal de $subject."
            target == PlatformTarget.FACEBOOK -> "Esto es lo más destacado que debes ver en $subject."
            else -> "Observa cómo cambia $subject en pocos segundos."
          }
        val dev =
          when {
            style == VoiceStyle.NARRATIVE_CALM ->
              "Cada plano respira con ritmo narrativo, encuadre limpio y color equilibrado en todo el recorrido."
            isDubbingOverOriginal ->
              "Esta narración guía cada corte ${if (patternHint.isNotEmpty()) "con enfoque directo " else ""}para resaltar el mensaje visual."
            target == PlatformTarget.FACEBOOK ->
              "El encuadre nítido y los cortes precisos mantienen la atención incluso sin sonido inicial."
            else ->
              "Cada corte entra al ritmo exacto con encuadre dinámico y color listo para retener."
          }
        val closing =
          when {
            target == PlatformTarget.TIKTOK -> "Guárdalo para aplicarlo hoy."
            target == PlatformTarget.YOUTUBE -> "Suscríbete para ver más ediciones."
            else -> "Cuéntanos qué te pareció."
          }
        if (isShortWindow) {
          listOf(VoiceSegmentRole.HOOK to hook, VoiceSegmentRole.CLOSING to closing)
        } else {
          listOf(
            VoiceSegmentRole.HOOK to hook,
            VoiceSegmentRole.DEVELOPMENT to dev,
            VoiceSegmentRole.CLOSING to closing,
          )
        }
      }
    }
  }

  private fun enforceWordBudget(
    candidates: List<Pair<VoiceSegmentRole, String>>,
    maxWords: Int,
  ): List<Pair<VoiceSegmentRole, String>> {
    if (maxWords <= 0 || candidates.isEmpty()) return emptyList()
    val totalWords = candidates.sumOf { countWords(it.second) }
    if (totalWords <= maxWords) {
      return candidates
    }

    // Allocate budget proportionally prioritizing HOOK > CLOSING > DEVELOPMENT
    val weights =
      candidates.map { (role, text) ->
        val raw = countWords(text)
        val priority =
          when (role) {
            VoiceSegmentRole.HOOK -> 1.15f
            VoiceSegmentRole.CLOSING -> 1.0f
            VoiceSegmentRole.DEVELOPMENT -> 0.90f
          }
        raw to priority
      }
    val totalWeighted = weights.sumOf { (w, p) -> (w * p).toDouble() }.coerceAtLeast(1.0)

    var remaining = maxWords
    val trimmed = mutableListOf<Pair<VoiceSegmentRole, String>>()
    candidates.forEachIndexed { idx, (role, text) ->
      if (remaining <= 0) return@forEachIndexed
      val rawWords = splitWords(text)
      val share =
        if (idx == candidates.lastIndex) {
          remaining
        } else {
          val proportional =
            floor(maxWords * ((rawWords.size * weights[idx].second) / totalWeighted)).toInt()
          proportional.coerceIn(if (remaining >= 3) 3 else 1, remaining)
        }
      val cap = min(rawWords.size, share.coerceAtMost(remaining))
      if (cap > 0) {
        val clippedText = finalizeClause(rawWords.take(cap).joinToString(" "))
        trimmed += role to clippedText
        remaining -= cap
      }
    }
    return trimmed
  }

  private fun allocateSegmentsWithinCuts(
    candidates: List<Pair<VoiceSegmentRole, String>>,
    intervals: List<LongRange>,
    primaryClips: List<TimelineClip>,
    wordsPerSecond: Float,
  ): List<VoiceScriptSegment> {
    if (candidates.isEmpty() || intervals.isEmpty()) return emptyList()

    val flatIntervals = intervals.toMutableList()
    val result = mutableListOf<VoiceScriptSegment>()
    val totalAvailableMs = flatIntervals.sumOf { (it.last - it.first).coerceAtLeast(0L) }
    val totalWords = candidates.sumOf { countWords(it.second) }.coerceAtLeast(1)

    var intervalIdx = 0
    var cursorMs = flatIntervals[0].first

    for ((idx, pair) in candidates.withIndex()) {
      val (role, text) = pair
      val words = countWords(text)
      if (words <= 0) continue

      while (intervalIdx < flatIntervals.size &&
        (flatIntervals[intervalIdx].last - cursorMs) < MIN_SEGMENT_INTERVAL_MS
      ) {
        intervalIdx++
        if (intervalIdx < flatIntervals.size) {
          cursorMs = flatIntervals[intervalIdx].first
        }
      }
      if (intervalIdx >= flatIntervals.size) break

      val activeInterval = flatIntervals[intervalIdx]
      val naturalMs = ((words / wordsPerSecond.coerceAtLeast(1.5f)) * 1_000f).toLong() + SEGMENT_BREATH_MS
      val proportionalMs = (totalAvailableMs * words) / totalWords
      val desiredMs = maxOf(naturalMs, proportionalMs, MIN_SEGMENT_INTERVAL_MS)
      val remainingInInterval = (activeInterval.last - cursorMs).coerceAtLeast(0L)

      val segDuration =
        if (idx == candidates.lastIndex) {
          min(desiredMs, remainingInInterval).coerceAtLeast(MIN_SEGMENT_INTERVAL_MS)
        } else {
          min(desiredMs, remainingInInterval - INTER_SEGMENT_GAP_MS)
            .coerceAtLeast(min(remainingInInterval, MIN_SEGMENT_INTERVAL_MS))
        }
      val segStart = cursorMs
      val segEnd = (segStart + segDuration).coerceAtMost(activeInterval.last)
      if (segEnd - segStart < MIN_USABLE_SEGMENT_MS) continue

      val alignedClipId =
        primaryClips.firstOrNull { clip ->
          clip.timelineEndMs > segStart && clip.timelineStartMs < segEnd
        }?.clipId

      result +=
        VoiceScriptSegment(
          segmentId = "vseg_${role.name.lowercase(Locale.ROOT)}_$idx",
          role = role,
          text = text,
          wordCount = words,
          startMs = segStart,
          endMs = segEnd,
          alignedVideoClipId = alignedClipId,
        )

      cursorMs = segEnd + INTER_SEGMENT_GAP_MS
    }

    return result
  }

  private fun sanitizeProjectSubject(
    projectName: String,
    language: VoiceLanguage,
  ): String {
    val cleaned =
      projectName
        .replace(Regex("[_\\-]+"), " ")
        .trim()
        .takeIf { it.isNotBlank() && !it.equals("FrameLine Project", ignoreCase = true) && !it.equals("FrameLine Demo", ignoreCase = true) }
    if (cleaned != null && splitWords(cleaned).size <= 3) {
      return cleaned
    }
    return when (language) {
      VoiceLanguage.ENGLISH -> "this clip"
      VoiceLanguage.PORTUGUESE -> "este clipe"
      VoiceLanguage.FRENCH -> "ce plan"
      VoiceLanguage.SPANISH -> "esta toma"
    }
  }

  private fun splitWords(text: String): List<String> =
    text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }

  private fun countWords(text: String): Int = splitWords(text).size

  private fun finalizeClause(raw: String): String {
    val trimmed = raw.trim().trimEnd(',', ';', ':')
    if (trimmed.isEmpty()) return ""
    return if (trimmed.endsWith('.') || trimmed.endsWith('!') || trimmed.endsWith('?')) {
      trimmed
    } else {
      "$trimmed."
    }
  }

  private fun formatSec(ms: Long): String =
    String.format(Locale.US, "%.1fs", ms / 1000.0)

  companion object {
    private const val BUDGET_SAFETY_FACTOR = 0.88f
    private const val MIN_BUDGET_WORDS = 3
    private const val MIN_SPEAKABLE_MS = 1_500L
    private const val MIN_SEGMENT_INTERVAL_MS = 850L
    private const val MIN_USABLE_SEGMENT_MS = 650L
    private const val HOOK_CLEARANCE_MS = 120L
    private const val OPENING_BREATH_MS = 220L
    private const val TAIL_CLEARANCE_MS = 180L
    private const val CUT_BOUNDARY_MARGIN_MS = 120L
    private const val INTER_SEGMENT_GAP_MS = 90L
    private const val SEGMENT_BREATH_MS = 180L
  }
}
