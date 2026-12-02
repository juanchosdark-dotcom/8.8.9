package com.example.core.ai.agent

import com.example.core.model.BuiltInLutPresets
import com.example.core.model.ClipKind
import com.example.core.model.SubtitleAnimation
import com.example.core.model.TrackType
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * Real-world validated editing pattern saved for a specific [PlatformTarget].
 * Isolated per platform (`TIKTOK`, `YOUTUBE`, `FACEBOOK`) and injected deterministically
 * as priority planning context without modifying any model weights.
 */
@JsonClass(generateAdapter = true)
data class PlatformWinningPattern(
  val patternId: String,
  val platformTargetName: String,
  val modeKey: String,
  val title: String,
  val performanceNote: String = "",
  val retentionPercent: Float? = null,
  val engagementRatePercent: Float? = null,
  val preferredAspectLabel: String,
  val preferredWidth: Int,
  val preferredHeight: Int,
  val preferredDurationMs: Long,
  val preferredCinemaLookId: String? = null,
  val preferredLutPresetId: String? = null,
  val preferredLutStrength: Float = 0.85f,
  val preferredMotionPresetId: String? = null,
  val preferredTransitionType: String? = null,
  val preferredTransitionDurationMs: Long? = null,
  val preferredSubtitleOffsetNormalized: Float? = null,
  val preferredBoldSubtitles: Boolean? = null,
  val preferredVoiceVolume: Float? = null,
  val preferredMusicVolume: Float? = null,
  val compactSilencesAggressively: Boolean = true,
  val savedAtIso: String = Instant.now().toString(),
  val preferredVoiceLanguageCode: String? = null,
  val preferredVoiceStyleName: String? = null,
) {
  val platformTarget: PlatformTarget?
    get() = runCatching { PlatformTarget.valueOf(platformTargetName) }.getOrNull()
}

@JsonClass(generateAdapter = true)
data class PlatformWinningPatternsDocument(
  val schemaVersion: Int = 1,
  val patternsByPlatform: Map<String, List<PlatformWinningPattern>> = emptyMap(),
  val updatedAtIso: String = "",
)

/**
 * Lightweight persistent local JSON store for platform-isolated winning patterns.
 * All disk reads/writes execute off-Main on [ioDispatcher] with atomic temp-file swap.
 */
class PlatformWinningPatternStore(
  storageDir: File = File("."),
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  moshi: Moshi = Moshi.Builder().build(),
) {
  val patternsFile: File = File(storageDir, PATTERNS_FILE_NAME)

  private val adapter: JsonAdapter<PlatformWinningPatternsDocument> =
    moshi.adapter(PlatformWinningPatternsDocument::class.java).indent("  ")

  private val ioMutex = Mutex()
  private val stateLock = Any()

  private val _patternsByPlatform = MutableStateFlow<Map<PlatformTarget, List<PlatformWinningPattern>>>(
    readDocumentSync().toTypedMap(),
  )
  val patternsByPlatform: StateFlow<Map<PlatformTarget, List<PlatformWinningPattern>>> =
    _patternsByPlatform.asStateFlow()

  fun getPatternsForPlatform(target: PlatformTarget): List<PlatformWinningPattern> =
    synchronized(stateLock) {
      _patternsByPlatform.value[target].orEmpty()
    }

  fun getPreferredPatternForPlatform(
    target: PlatformTarget,
    modeKey: String? = null,
  ): PlatformWinningPattern? =
    synchronized(stateLock) {
      val list = _patternsByPlatform.value[target].orEmpty()
      if (modeKey != null) {
        list.firstOrNull { it.modeKey == modeKey } ?: list.firstOrNull()
      } else {
        list.firstOrNull()
      }
    }

  suspend fun reloadFromDisk(): Map<PlatformTarget, List<PlatformWinningPattern>> =
    ioMutex.withLock {
      withContext(ioDispatcher) {
        val loaded = readDocumentSync().toTypedMap()
        synchronized(stateLock) {
          _patternsByPlatform.value = loaded
        }
        loaded
      }
    }

  suspend fun saveWinningPattern(pattern: PlatformWinningPattern): PlatformWinningPattern =
    ioMutex.withLock {
      withContext(ioDispatcher) {
        val target = pattern.platformTarget ?: error("Plataforma inválida: ${pattern.platformTargetName}")
        val doc = readDocumentSync()
        val currentMap = doc.patternsByPlatform.toMutableMap()
        val existingList = currentMap[target.name].orEmpty().filterNot { it.patternId == pattern.patternId }
        val updatedList = (listOf(pattern) + existingList).take(MAX_PATTERNS_PER_PLATFORM)
        currentMap[target.name] = updatedList
        val nextDoc =
          PlatformWinningPatternsDocument(
            schemaVersion = 1,
            patternsByPlatform = currentMap,
            updatedAtIso = Instant.now().toString(),
          )
        writeDocumentSync(nextDoc)
        val typed = nextDoc.toTypedMap()
        synchronized(stateLock) {
          _patternsByPlatform.value = typed
        }
        pattern
      }
    }

  suspend fun saveFromTimelineState(
    target: PlatformTarget,
    editorState: TimelineEditorState,
    profile: PlatformEditProfile = editorState.platformEditProfile ?: PlatformEditProfile.forTarget(target),
    performanceNote: String = "",
    retentionPercent: Float? = null,
    engagementRatePercent: Float? = null,
    customTitle: String? = null,
  ): PlatformWinningPattern {
    val pattern =
      extractFromTimelineState(
        target = target,
        editorState = editorState,
        profile = profile,
        performanceNote = performanceNote,
        retentionPercent = retentionPercent,
        engagementRatePercent = engagementRatePercent,
        customTitle = customTitle,
      )
    return saveWinningPattern(pattern)
  }

  suspend fun deletePattern(
    target: PlatformTarget,
    patternId: String,
  ): Boolean =
    ioMutex.withLock {
      withContext(ioDispatcher) {
        val doc = readDocumentSync()
        val currentMap = doc.patternsByPlatform.toMutableMap()
        val existing = currentMap[target.name].orEmpty()
        val filtered = existing.filterNot { it.patternId == patternId }
        if (filtered.size == existing.size) return@withContext false
        if (filtered.isEmpty()) {
          currentMap.remove(target.name)
        } else {
          currentMap[target.name] = filtered
        }
        val nextDoc =
          PlatformWinningPatternsDocument(
            schemaVersion = 1,
            patternsByPlatform = currentMap,
            updatedAtIso = Instant.now().toString(),
          )
        writeDocumentSync(nextDoc)
        val typed = nextDoc.toTypedMap()
        synchronized(stateLock) {
          _patternsByPlatform.value = typed
        }
        true
      }
    }

  suspend fun clearPlatform(target: PlatformTarget) {
    ioMutex.withLock {
      withContext(ioDispatcher) {
        val doc = readDocumentSync()
        val currentMap = doc.patternsByPlatform.toMutableMap()
        currentMap.remove(target.name)
        val nextDoc =
          PlatformWinningPatternsDocument(
            schemaVersion = 1,
            patternsByPlatform = currentMap,
            updatedAtIso = Instant.now().toString(),
          )
        writeDocumentSync(nextDoc)
        val typed = nextDoc.toTypedMap()
        synchronized(stateLock) {
          _patternsByPlatform.value = typed
        }
      }
    }
  }

  fun extractFromTimelineState(
    target: PlatformTarget,
    editorState: TimelineEditorState,
    profile: PlatformEditProfile = editorState.platformEditProfile ?: PlatformEditProfile.forTarget(target),
    performanceNote: String = "",
    retentionPercent: Float? = null,
    engagementRatePercent: Float? = null,
    customTitle: String? = null,
  ): PlatformWinningPattern {
    val tl = editorState.timeline
    val overlayIds = tl.tracks.filter { it.isOverlay }.mapTo(mutableSetOf()) { it.trackId }
    val primaryVideo =
      tl.clips.firstOrNull {
        it.kind == ClipKind.VIDEO &&
          it.isEnabled &&
          it.trackId !in overlayIds &&
          it.videoConfig?.isOverlayContent != true &&
          !PlatformAuditBuilder.isManualHookClip(it, tl)
      }
    val vc = primaryVideo?.videoConfig
    val lutId = vc?.lutPresetId?.takeIf { it.isNotBlank() && it != BuiltInLutPresets.ID_NONE }
    val transition =
      tl.clips.firstOrNull { it.kind == ClipKind.VIDEO && it.videoConfig?.transitionIn != null }
        ?.videoConfig?.transitionIn
    val aiSub =
      tl.clips.firstOrNull {
        it.kind == ClipKind.SUBTITLE &&
          it.isEnabled &&
          !PlatformAuditBuilder.isManualHookClip(it, tl)
      }?.subtitleConfig
    val audioClip = tl.clips.firstOrNull { it.kind == ClipKind.AUDIO && it.isEnabled }
    val durSec = String.format(Locale.US, "%.1fs", tl.totalDurationMs / 1000.0)
    val lookTag = lutId ?: profile.cinemaLookId
    val resolvedTitle =
      customTitle?.trim()?.takeIf { it.isNotBlank() }
        ?: "${profile.displayName} · $durSec · $lookTag"

    return PlatformWinningPattern(
      patternId = "win_${target.shortTag}_${UUID.randomUUID().toString().take(8)}",
      platformTargetName = target.name,
      modeKey = profile.modeKey,
      title = resolvedTitle,
      performanceNote = performanceNote.trim(),
      retentionPercent = retentionPercent,
      engagementRatePercent = engagementRatePercent,
      preferredAspectLabel = editorState.canvasSpec.aspectRatioLabel,
      preferredWidth = editorState.canvasSpec.width,
      preferredHeight = editorState.canvasSpec.height,
      preferredDurationMs = tl.totalDurationMs.coerceAtLeast(1_500L),
      preferredCinemaLookId = profile.cinemaLookId,
      preferredLutPresetId = lutId,
      preferredLutStrength = vc?.lutStrength ?: 0.85f,
      preferredMotionPresetId = profile.motionPresetId,
      preferredTransitionType = transition?.type?.name,
      preferredTransitionDurationMs = transition?.durationMs,
      preferredSubtitleOffsetNormalized = aiSub?.verticalOffsetNormalized ?: profile.subtitleVerticalOffsetNormalized,
      preferredBoldSubtitles = aiSub?.let { it.animation == SubtitleAnimation.POP } ?: profile.shortHookCaptions,
      preferredVoiceVolume = vc?.volume,
      preferredMusicVolume = audioClip?.audioConfig?.volume,
      compactSilencesAggressively = profile.compactSilencesAggressively,
      preferredVoiceLanguageCode = editorState.voiceConfig.takeIf { it.enabled }?.language?.code,
      preferredVoiceStyleName = editorState.voiceConfig.takeIf { it.enabled }?.resolvedStyle(target, profile)?.name,
    )
  }

  /**
   * Injects winning pattern parameters as deterministic priority overrides onto [baseProfile]
   * without ever exceeding the platform's hard duration cap or altering other platforms.
   */
  fun applyWinningPatternToProfile(
    baseProfile: PlatformEditProfile,
    pattern: PlatformWinningPattern?,
  ): PlatformEditProfile {
    if (pattern == null || pattern.platformTarget != baseProfile.target) return baseProfile
    val safeTargetMax =
      pattern.preferredDurationMs.coerceIn(
        baseProfile.targetMinDurationMs.coerceAtMost(baseProfile.maxDurationMs),
        baseProfile.maxDurationMs,
      )
    return baseProfile.copy(
      targetMaxDurationMs = safeTargetMax,
      cinemaLookId = pattern.preferredCinemaLookId?.takeIf { it.isNotBlank() } ?: baseProfile.cinemaLookId,
      motionPresetId = pattern.preferredMotionPresetId?.takeIf { it.isNotBlank() } ?: baseProfile.motionPresetId,
      subtitleVerticalOffsetNormalized =
        pattern.preferredSubtitleOffsetNormalized ?: baseProfile.subtitleVerticalOffsetNormalized,
      shortHookCaptions = pattern.preferredBoldSubtitles ?: baseProfile.shortHookCaptions,
      compactSilencesAggressively = pattern.compactSilencesAggressively,
      appliedWinningPatternId = pattern.patternId,
      appliedWinningPatternTitle = pattern.title,
      winningPatternRationale =
        buildString {
          append("Patrón ganador '${pattern.title}'")
          if (pattern.performanceNote.isNotBlank()) {
            append(" [${pattern.performanceNote}]")
          }
          append(": prioridad en duración ~${pattern.preferredDurationMs / 1000L}s")
          pattern.preferredLutPresetId?.let { append(", LUT=$it") }
          pattern.preferredTransitionType?.let { append(", transición=$it") }
        },
    )
  }

  private fun readDocumentSync(): PlatformWinningPatternsDocument {
    if (!patternsFile.exists() || patternsFile.length() == 0L) {
      return PlatformWinningPatternsDocument()
    }
    return runCatching {
      adapter.fromJson(patternsFile.readText(Charsets.UTF_8)) ?: PlatformWinningPatternsDocument()
    }.getOrDefault(PlatformWinningPatternsDocument())
  }

  private fun writeDocumentSync(doc: PlatformWinningPatternsDocument) {
    patternsFile.parentFile?.mkdirs()
    val tmp = File(patternsFile.parentFile, "${PATTERNS_FILE_NAME}.tmp")
    tmp.writeText(adapter.toJson(doc), Charsets.UTF_8)
    if (!tmp.renameTo(patternsFile)) {
      patternsFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
      tmp.delete()
    }
  }

  private fun PlatformWinningPatternsDocument.toTypedMap(): Map<PlatformTarget, List<PlatformWinningPattern>> {
    val result = linkedMapOf<PlatformTarget, List<PlatformWinningPattern>>()
    for (target in PlatformTarget.entries) {
      val list = patternsByPlatform[target.name].orEmpty().filter { it.platformTarget == target }
      if (list.isNotEmpty()) {
        result[target] = list
      }
    }
    return result
  }

  companion object {
    const val PATTERNS_FILE_NAME = "platform_winning_patterns.json"
    const val MAX_PATTERNS_PER_PLATFORM = 10
  }
}
