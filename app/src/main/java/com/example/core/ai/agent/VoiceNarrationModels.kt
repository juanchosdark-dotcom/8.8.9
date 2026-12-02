package com.example.core.ai.agent

import java.time.Instant

/**
 * Idiomas soportados para la locución inteligente multiplataforma.
 */
enum class VoiceLanguage(
  val code: String,
  val displayName: String,
  val shortTag: String,
) {
  SPANISH(code = "es", displayName = "Español", shortTag = "ES"),
  ENGLISH(code = "en", displayName = "English", shortTag = "EN"),
  PORTUGUESE(code = "pt", displayName = "Português", shortTag = "PT"),
  FRENCH(code = "fr", displayName = "Français", shortTag = "FR"),
  ;

  companion object {
    fun fromCode(raw: String?): VoiceLanguage {
      val norm = raw?.trim()?.lowercase().orEmpty()
      return entries.firstOrNull { it.code == norm || it.name.equals(norm, ignoreCase = true) }
        ?: SPANISH
    }
  }
}

/**
 * Estilo vocal y cadencia natural de habla (palabras/segundo) calibrados por plataforma.
 */
enum class VoiceStyle(
  val displayName: String,
  val wordsPerSecond: Float,
  val basePitchHz: Double,
  val cadenceSyllableRateHz: Double,
) {
  ENERGETIC_HOOK(
    displayName = "Dinámico Gancho",
    wordsPerSecond = 2.60f,
    basePitchHz = 188.0,
    cadenceSyllableRateHz = 4.6,
  ),
  CLEAR_SOCIAL(
    displayName = "Claro Social",
    wordsPerSecond = 2.35f,
    basePitchHz = 168.0,
    cadenceSyllableRateHz = 3.9,
  ),
  NARRATIVE_CALM(
    displayName = "Narrativo Pro",
    wordsPerSecond = 2.05f,
    basePitchHz = 148.0,
    cadenceSyllableRateHz = 3.2,
  ),
  MINIMAL_BRIDGE(
    displayName = "Puente Breve",
    wordsPerSecond = 2.00f,
    basePitchHz = 160.0,
    cadenceSyllableRateHz = 3.0,
  ),
  ;

  companion object {
    fun defaultFor(
      target: PlatformTarget,
      profile: PlatformEditProfile? = null,
    ): VoiceStyle =
      when (target) {
        PlatformTarget.TIKTOK -> ENERGETIC_HOOK
        PlatformTarget.FACEBOOK -> CLEAR_SOCIAL
        PlatformTarget.YOUTUBE ->
          if (profile?.youtubeMode == YouTubeFormatMode.STANDARD_16_9 || profile?.preserveNarrativeBreathing == true) {
            NARRATIVE_CALM
          } else {
            ENERGETIC_HOOK
          }
      }
  }
}

/**
 * Criterio del agente frente a pistas con diálogo original preexistente.
 */
enum class VoiceNarrationMode(val displayName: String) {
  /** Respeta diálogo original claro; solo narra en clips mudos, ambientales o sin voz principal. */
  AUTO_CONTEXT("Auto (Criterio)"),

  /** Doblaje o narración explícita: habla incluso si hay audio previo aplicando auto-ducking. */
  EXPLICIT_NARRATION("Narración / Doblaje"),

  /** Desactivado para esta plataforma. */
  DISABLED("Desactivado"),
}

/**
 * Configuración 100% aislada por plataforma ([PlatformTarget]) para el Agente de Voz.
 */
data class PlatformVoiceConfig(
  val enabled: Boolean = false,
  val language: VoiceLanguage = VoiceLanguage.SPANISH,
  val style: VoiceStyle? = null,
  val mode: VoiceNarrationMode = VoiceNarrationMode.AUTO_CONTEXT,
  val duckingAttenuationFactor: Float = 0.25f,
) {
  fun resolvedStyle(
    target: PlatformTarget,
    profile: PlatformEditProfile? = null,
  ): VoiceStyle = style ?: VoiceStyle.defaultFor(target, profile)
}

/**
 * Especificación del fotograma/ranura gancho manual colocado por el usuario.
 * El Agente de Voz y `SUBTITLES_AND_AUDIO` deben respetarlo intacto sin desplazarlo ni pisarlo.
 */
data class ManualHookFrameSpec(
  val hookClipIds: List<String> = emptyList(),
  val reservedStartMs: Long = 0L,
  val reservedEndMs: Long = 0L,
  val labelSummary: String? = null,
) {
  val hasManualHook: Boolean
    get() = hookClipIds.isNotEmpty()
}

enum class VoiceSegmentRole(val displayName: String) {
  HOOK("Gancho"),
  DEVELOPMENT("Desarrollo"),
  CLOSING("Cierre"),
}

/**
 * Segmento breve de guion alineado con los cortes activos y disponible para subtítulos exactos.
 */
data class VoiceScriptSegment(
  val segmentId: String,
  val role: VoiceSegmentRole,
  val text: String,
  val wordCount: Int,
  val startMs: Long,
  val endMs: Long,
  val alignedVideoClipId: String? = null,
) {
  val durationMs: Long
    get() = (endMs - startMs).coerceAtLeast(0L)
}

/**
 * Presupuesto calculado en función de duración útil (post-cortes, fuera de gancho manual)
 * y ritmo de locución natural para evitar guiones extensos que se corten.
 */
data class VoiceWordBudget(
  val effectiveDurationMs: Long,
  val speechWindowStartMs: Long,
  val speechWindowEndMs: Long,
  val wordsPerSecond: Float,
  val maxWords: Int,
  val cutSafeIntervalsMs: List<LongRange>,
)

/**
 * Plan determinista generado por [VoiceScriptPlanner] antes de sintetizar o mutar el timeline.
 */
data class VoiceNarrationPlan(
  val planId: String,
  val platformTarget: PlatformTarget,
  val shouldSpeak: Boolean,
  val decisionReason: String,
  val omissionReason: String? = null,
  val language: VoiceLanguage,
  val style: VoiceStyle,
  val mode: VoiceNarrationMode,
  val wordBudget: VoiceWordBudget,
  val generatedWordCount: Int,
  val fullScriptText: String,
  val segments: List<VoiceScriptSegment>,
  val estimatedDurationMs: Long,
  val manualHookPreserved: Boolean,
  val appliedWinningPatternTitle: String? = null,
  val createdAtIso: String = Instant.now().toString(),
)

/**
 * Resumen auditable de la ejecución del Agente de Voz integrado dentro de [AiDecisionAuditReport].
 */
data class VoiceNarrationAuditSummary(
  val platformTarget: PlatformTarget,
  val languageCode: String,
  val languageDisplayName: String,
  val styleDisplayName: String,
  val modeDisplayName: String,
  val spoken: Boolean,
  val wasOmitted: Boolean,
  val decisionOrOmissionReason: String,
  val budgetedMaxWords: Int,
  val generatedWordCount: Int,
  val effectiveSpeechWindowMs: Long,
  val fullScriptText: String,
  val segments: List<VoiceScriptSegment>,
  val autoDuckingApplied: Boolean,
  val duckingAttenuationFactor: Float,
  val duckedTargetTrackIds: List<String>,
  val voiceTrackId: String?,
  val voiceClipIds: List<String>,
  val syncedSubtitlesCount: Int,
  val manualHookPreserved: Boolean,
  val editorConfirmationMessage: String,
)
