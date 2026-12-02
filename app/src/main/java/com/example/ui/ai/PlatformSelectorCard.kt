package com.example.ui.ai

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MovieFilter
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.ai.agent.AiDecisionAuditReport
import com.example.core.ai.agent.FacebookFormatMode
import com.example.core.ai.agent.PlatformEditProfile
import com.example.core.ai.agent.PlatformTarget
import com.example.core.ai.agent.PlatformValueAudit
import com.example.core.ai.agent.PlatformVoiceConfig
import com.example.core.ai.agent.PlatformWinningPattern
import com.example.core.ai.agent.VoiceLanguage
import com.example.core.ai.agent.VoiceNarrationAuditSummary
import com.example.core.ai.agent.VoiceNarrationMode
import com.example.core.ai.agent.VoiceStyle
import com.example.core.ai.agent.YouTubeFormatMode
import com.example.ui.editor.TimelineSkeletonUiState
import com.example.ui.theme.GlassCard
import com.example.ui.theme.LocalTrackColors
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.SpecularDivider
import com.example.ui.theme.StudioElectricCyan
import com.example.ui.theme.StudioTabularTypography
import com.example.ui.theme.StudioWarmAmber
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
fun LazyListScope.platformSelectorSectionItem(
  uiState: TimelineSkeletonUiState,
  onSelectAndEditPlatform: (PlatformTarget) -> Unit,
  onSwitchPlatformWorkspace: (PlatformTarget) -> Unit,
  onSelectYouTubeMode: (YouTubeFormatMode) -> Unit,
  onSelectFacebookMode: (FacebookFormatMode) -> Unit,
  onMarkWinningPattern: (String) -> Unit = {},
  onDeleteWinningPattern: (PlatformTarget, String) -> Unit = { _, _ -> },
  onTogglePlatformVoiceEnabled: (PlatformTarget, Boolean) -> Unit = { _, _ -> },
  onSelectPlatformVoiceLanguage: (PlatformTarget, VoiceLanguage) -> Unit = { _, _ -> },
  onSelectPlatformVoiceMode: (PlatformTarget, VoiceNarrationMode) -> Unit = { _, _ -> },
  onSelectPlatformVoiceStyle: (PlatformTarget, VoiceStyle) -> Unit = { _, _ -> },
  onRunPlatformVoiceAgent: (PlatformTarget) -> Unit = {},
) {
  item(key = "platform_selector_section") {
    val hasClips = uiState.timeline.clips.isNotEmpty()
    val canInteract = hasClips && !uiState.isOrchestrating
    val trackColors = LocalTrackColors.current
    val activeTarget = uiState.activePlatformTarget
    val activeProfile =
      uiState.activePlatformProfile
        ?: activeTarget?.let {
          PlatformEditProfile.forTarget(
            target = it,
            youtubeMode = uiState.youtubeFormatMode,
            facebookMode = uiState.facebookFormatMode,
          )
        }
    var showPatternNoteForm by remember(activeTarget) { mutableStateOf(false) }
    var patternNoteDraft by remember(activeTarget) { mutableStateOf("") }

    GlassCard(
      elevated = true,
      accentColor = StudioElectricCyan,
      accentBorderStrength = 0.62f,
      shadowElevation = 6.dp,
      modifier = Modifier.fillMaxWidth().testTag("platform_selector_card"),
    ) {
      Column(
        modifier = Modifier.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Surface(
            color = StudioElectricCyan.copy(alpha = 0.16f),
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, StudioElectricCyan.copy(alpha = 0.45f)),
          ) {
            Icon(
              imageVector = Icons.Default.MovieFilter,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.secondary,
              modifier = Modifier.padding(7.dp).size(18.dp),
            )
          }
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.platform_selector_question),
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
              color = MaterialTheme.colorScheme.onSurface,
              modifier = Modifier.testTag("platform_selector_question_text"),
            )
            Text(
              text = stringResource(R.string.platform_selector_subtitle),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        // Configurable YouTube (Shorts vs 16:9) and Facebook (Feed 4:5 vs Reels 9:16) format modes
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = stringResource(R.string.platform_youtube_mode_label),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            YouTubeFormatMode.entries.forEach { mode ->
              FilterChip(
                selected = uiState.youtubeFormatMode == mode,
                enabled = !uiState.isOrchestrating,
                onClick = { onSelectYouTubeMode(mode) },
                label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) },
                colors =
                  FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.20f),
                    selectedLabelColor = MaterialTheme.colorScheme.secondary,
                  ),
                modifier = Modifier.minimumInteractiveComponentSize().testTag("youtube_mode_${mode.name}"),
              )
            }
          }

          Text(
            text = stringResource(R.string.platform_facebook_mode_label),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            FacebookFormatMode.entries.forEach { mode ->
              FilterChip(
                selected = uiState.facebookFormatMode == mode,
                enabled = !uiState.isOrchestrating,
                onClick = { onSelectFacebookMode(mode) },
                label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) },
                colors =
                  FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.20f),
                    selectedLabelColor = MaterialTheme.colorScheme.tertiary,
                  ),
                modifier = Modifier.minimumInteractiveComponentSize().testTag("facebook_mode_${mode.name}"),
              )
            }
          }
        }

        // Three independent platform action buttons (disabled during orchestration)
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          PlatformActionButton(
            title = stringResource(R.string.platform_action_tiktok_title),
            spec = stringResource(R.string.platform_action_tiktok_spec),
            isActive = activeTarget == PlatformTarget.TIKTOK,
            enabled = canInteract,
            onClick = { onSelectAndEditPlatform(PlatformTarget.TIKTOK) },
            modifier = Modifier.weight(1f).testTag("platform_action_TIKTOK"),
          )
          PlatformActionButton(
            title = stringResource(R.string.platform_action_youtube_title),
            spec =
              if (uiState.youtubeFormatMode == YouTubeFormatMode.SHORTS_9_16) {
                stringResource(R.string.platform_action_youtube_shorts_spec)
              } else {
                stringResource(R.string.platform_action_youtube_std_spec)
              },
            isActive = activeTarget == PlatformTarget.YOUTUBE,
            enabled = canInteract,
            onClick = { onSelectAndEditPlatform(PlatformTarget.YOUTUBE) },
            modifier = Modifier.weight(1f).testTag("platform_action_YOUTUBE"),
          )
          PlatformActionButton(
            title = stringResource(R.string.platform_action_facebook_title),
            spec =
              if (uiState.facebookFormatMode == FacebookFormatMode.FEED_4_5) {
                stringResource(R.string.platform_action_facebook_feed_spec)
              } else {
                stringResource(R.string.platform_action_facebook_reels_spec)
              },
            isActive = activeTarget == PlatformTarget.FACEBOOK,
            enabled = canInteract,
            onClick = { onSelectAndEditPlatform(PlatformTarget.FACEBOOK) },
            modifier = Modifier.weight(1f).testTag("platform_action_FACEBOOK"),
          )
        }

        if (uiState.isOrchestrating) {
          LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
          )
        }

        // Active platform banner showing active variant, duration cap & timeline visibility
        if (activeTarget != null && activeProfile != null) {
          val curDurMs = uiState.timeline.totalDurationMs
          val withinCap = curDurMs <= activeProfile.maxDurationMs
          val accent = if (withinCap) trackColors.audioTrack else MaterialTheme.colorScheme.error
          Surface(
            color = ObsidianVoid.copy(alpha = 0.78f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth().testTag("active_platform_banner"),
          ) {
            Column(
              modifier = Modifier.padding(10.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Text(
                  text = "${stringResource(R.string.platform_active_badge)}: ${activeProfile.displayName} (${activeProfile.aspectRatioLabel})",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.Bold,
                  color = accent,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.weight(1f),
                )
                Text(
                  text = "${formatDurationSec(curDurMs)} / tope ${activeProfile.maxDurationMs / 1000L}s",
                  style = StudioTabularTypography.badgeNumeric,
                  color = accent,
                )
              }
              Text(
                text =
                  "Reencuadre ${uiState.canvasSpec.width}x${uiState.canvasSpec.height} · " +
                    "${uiState.timeline.clips.size} clip(s) · Rev ${uiState.stateRevision}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              activeProfile.winningPatternRationale?.let { patMsg ->
                Text(
                  text = patMsg,
                  style = MaterialTheme.typography.labelSmall,
                  color = StudioWarmAmber,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }
          }

          // Isolated Voice Narration Agent controls for active PlatformTarget
          PlatformVoiceControlsCard(
            target = activeTarget,
            profile = activeProfile,
            voiceConfig = uiState.voiceConfigFor(activeTarget),
            enabled = !uiState.isOrchestrating,
            onToggleEnabled = { onTogglePlatformVoiceEnabled(activeTarget, it) },
            onSelectLanguage = { onSelectPlatformVoiceLanguage(activeTarget, it) },
            onSelectMode = { onSelectPlatformVoiceMode(activeTarget, it) },
            onSelectStyle = { onSelectPlatformVoiceStyle(activeTarget, it) },
            onRunVoiceAgent = { onRunPlatformVoiceAgent(activeTarget) },
          )

          // Mark current timeline variant as Winning Pattern (isolated per PlatformTarget)
          val platformPatterns = uiState.platformWinningPatterns[activeTarget].orEmpty()
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              OutlinedButton(
                onClick = { showPatternNoteForm = !showPatternNoteForm },
                enabled = !uiState.isOrchestrating,
                modifier =
                  Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("mark_winning_pattern_button"),
              ) {
                Icon(
                  imageVector = Icons.Default.BookmarkAdd,
                  contentDescription = null,
                  tint = StudioWarmAmber,
                  modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text = stringResource(R.string.platform_winning_pattern_action),
                  style = MaterialTheme.typography.labelMedium,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }

            AnimatedVisibility(visible = showPatternNoteForm) {
              Surface(
                color = ObsidianVoid.copy(alpha = 0.72f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, StudioWarmAmber.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth().testTag("winning_pattern_form"),
              ) {
                Column(
                  modifier = Modifier.padding(10.dp),
                  verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  OutlinedTextField(
                    value = patternNoteDraft,
                    onValueChange = { patternNoteDraft = it },
                    label = { Text(stringResource(R.string.platform_winning_pattern_note_label)) },
                    placeholder = { Text(stringResource(R.string.platform_winning_pattern_note_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("winning_pattern_note_input"),
                  )
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                  ) {
                    FilledTonalButton(
                      onClick = {
                        onMarkWinningPattern(patternNoteDraft.trim())
                        patternNoteDraft = ""
                        showPatternNoteForm = false
                      },
                      modifier =
                        Modifier
                          .weight(1f)
                          .minimumInteractiveComponentSize()
                          .testTag("confirm_save_winning_pattern_button"),
                    ) {
                      Icon(imageVector = Icons.Default.Star, contentDescription = null, modifier = Modifier.size(16.dp))
                      Spacer(modifier = Modifier.width(6.dp))
                      Text(stringResource(R.string.platform_winning_pattern_save))
                    }
                    TextButton(
                      onClick = { showPatternNoteForm = false },
                      modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                      Text(stringResource(R.string.action_cancel))
                    }
                  }
                }
              }
            }

            if (platformPatterns.isNotEmpty()) {
              WinningPatternsList(
                platform = activeTarget,
                patterns = platformPatterns,
                onDelete = { id -> onDeleteWinningPattern(activeTarget, id) },
              )
            }
          }
        }

        // Isolated workspace switcher chips when more than 1 platform variant exists
        if (uiState.platformWorkspacesSummary.isNotEmpty()) {
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Icon(
                imageVector = Icons.Default.Layers,
                contentDescription = null,
                tint = StudioWarmAmber,
                modifier = Modifier.size(16.dp),
              )
              Text(
                text = stringResource(R.string.platform_switch_workspaces_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              uiState.platformWorkspacesSummary.values.forEach { ws ->
                OutlinedButton(
                  onClick = { onSwitchPlatformWorkspace(ws.target) },
                  enabled = !uiState.isOrchestrating && activeTarget != ws.target,
                  modifier = Modifier.minimumInteractiveComponentSize().testTag("platform_switch_${ws.target.name}"),
                ) {
                  Text(
                    text = "${ws.target.displayName} ${ws.formatLabel} · ${formatDurationSec(ws.durationMs)}",
                    style = MaterialTheme.typography.labelSmall,
                  )
                }
              }
            }
          }
        }

        // Verifiable PlatformValueAudit + structured Spanish AiDecisionAuditReport
        uiState.lastPlatformAudit?.let { audit ->
          PlatformValueAuditCard(audit = audit)
        }
      }
    }
  }
}

@Composable
private fun WinningPatternsList(
  platform: PlatformTarget,
  patterns: List<PlatformWinningPattern>,
  onDelete: (String) -> Unit,
) {
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerLowest,
    shape = RoundedCornerShape(10.dp),
    border = BorderStroke(1.dp, StudioWarmAmber.copy(alpha = 0.42f)),
    modifier = Modifier.fillMaxWidth().testTag("winning_patterns_list_${platform.name}"),
  ) {
    Column(
      modifier = Modifier.padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Icon(
          imageVector = Icons.Default.Star,
          contentDescription = null,
          tint = StudioWarmAmber,
          modifier = Modifier.size(15.dp),
        )
        Text(
          text = stringResource(R.string.platform_winning_patterns_saved_title, platform.displayName),
          style = MaterialTheme.typography.labelMedium,
          fontWeight = FontWeight.SemiBold,
          color = StudioWarmAmber,
        )
      }
      patterns.take(3).forEach { pat ->
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = pat.title,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Medium,
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            val metaLine =
              buildString {
                append("${pat.preferredAspectLabel} · ~${pat.preferredDurationMs / 1000L}s")
                pat.preferredLutPresetId?.let { append(" · LUT $it") }
                if (pat.performanceNote.isNotBlank()) append(" · ${pat.performanceNote}")
              }
            Text(
              text = metaLine,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }
          IconButton(
            onClick = { onDelete(pat.patternId) },
            modifier =
              Modifier
                .minimumInteractiveComponentSize()
                .testTag("delete_winning_pattern_${pat.patternId}"),
          ) {
            Icon(
              imageVector = Icons.Default.DeleteOutline,
              contentDescription = stringResource(R.string.cd_delete_winning_pattern),
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(18.dp),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun PlatformActionButton(
  title: String,
  spec: String,
  isActive: Boolean,
  enabled: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  if (isActive) {
    Button(
      onClick = onClick,
      enabled = enabled,
      colors = ButtonDefaults.buttonColors(
        containerColor = MaterialTheme.colorScheme.secondary,
        contentColor = MaterialTheme.colorScheme.onSecondary,
      ),
      modifier = modifier.minimumInteractiveComponentSize(),
    ) {
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(text = spec, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  } else {
    FilledTonalButton(
      onClick = onClick,
      enabled = enabled,
      modifier = modifier.minimumInteractiveComponentSize(),
    ) {
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(text = spec, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}

@Composable
private fun PlatformValueAuditCard(audit: PlatformValueAudit) {
  val trackColors = LocalTrackColors.current
  val capColor = if (audit.withinDurationCap) trackColors.audioTrack else MaterialTheme.colorScheme.error
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerLowest,
    shape = RoundedCornerShape(10.dp),
    border = BorderStroke(1.dp, capColor.copy(alpha = 0.5f)),
    modifier = Modifier.fillMaxWidth().testTag("platform_value_audit_card"),
  ) {
    Column(
      modifier = Modifier.padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Icon(
            imageVector = if (audit.withinDurationCap) Icons.Default.Verified else Icons.Default.WarningAmber,
            contentDescription = null,
            tint = capColor,
            modifier = Modifier.size(16.dp),
          )
          Text(
            text = "${stringResource(R.string.platform_audit_title)} · ${audit.platformTarget.displayName}",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }
        Text(
          text =
            if (audit.withinDurationCap) {
              stringResource(R.string.platform_audit_duration_ok)
            } else {
              stringResource(R.string.platform_audit_duration_over)
            },
          style = StudioTabularTypography.badgeNumeric,
          color = capColor,
        )
      }

      Text(
        text =
          "Duración: ${formatDurationSec(audit.initialDurationMs)} → ${formatDurationSec(audit.finalDurationMs)} " +
            "(tope ${formatDurationSec(audit.maxDurationMs)} · formato ${audit.formatLabel})",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      Text(
        text =
          "Aplicadas (${audit.appliedTools.size}): ${audit.appliedTools.joinToString(", ") { it.displayName }.ifBlank { "Ninguna" }} · " +
            "Omitidas (${audit.skippedTools.size}): ${audit.skippedTools.joinToString(", ") { it.displayName }.ifBlank { "Ninguna" }}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.secondary,
      )

      Text(
        text = audit.silentOrNoSpeechNote,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      val report = audit.decisionAuditReport
      if (report != null) {
        SpecularDivider()
        AiDecisionAuditBreakdown(report = report)
      } else if (audit.visibleChangesSummary.isNotEmpty()) {
        audit.visibleChangesSummary.forEach { change ->
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Icon(
              imageVector = Icons.Default.CheckCircle,
              contentDescription = null,
              tint = trackColors.audioTrack,
              modifier = Modifier.size(12.dp),
            )
            Text(
              text = change,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurface,
            )
          }
        }
      }

      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (audit.renderPlanUpdated) {
          Spacer(modifier = Modifier.width(0.dp))
          Text(
            text = "${stringResource(R.string.platform_audit_renderplan_ready)} · rev ${audit.stateRevisionAfter}",
            style = StudioTabularTypography.badgeNumeric,
            color = trackColors.audioTrack,
          )
        }
        if (audit.manualHookSlotPreserved) {
          Text(
            text = stringResource(R.string.platform_audit_hook_preserved),
            style = StudioTabularTypography.badgeNumeric,
            color = MaterialTheme.colorScheme.tertiary,
          )
        }
      }
    }
  }
}

@Composable
internal fun AiDecisionAuditBreakdown(
  report: AiDecisionAuditReport,
  modifier: Modifier = Modifier,
) {
  val trackColors = LocalTrackColors.current
  Column(
    modifier = modifier.fillMaxWidth().testTag("ai_decision_audit_breakdown"),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    // 1. Pre-planning ClipContextSnapshot summary
    Row(
      verticalAlignment = Alignment.Top,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Icon(
        imageVector = Icons.Default.Info,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.secondary,
        modifier = Modifier.padding(top = 1.dp).size(13.dp),
      )
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = stringResource(R.string.platform_audit_context_label),
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.SemiBold,
          color = MaterialTheme.colorScheme.secondary,
        )
        Text(
          text = report.contextSnapshot.summaryText,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    // Winning pattern priority rule injected (if any)
    report.winningPatternSummary?.let { winSummary ->
      Surface(
        color = StudioWarmAmber.copy(alpha = 0.12f),
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, StudioWarmAmber.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth().testTag("audit_winning_pattern_badge"),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Icon(
            imageVector = Icons.Default.Star,
            contentDescription = null,
            tint = StudioWarmAmber,
            modifier = Modifier.size(13.dp),
          )
          Text(
            text = "${stringResource(R.string.platform_audit_pattern_injected)}: $winSummary",
            style = MaterialTheme.typography.labelSmall,
            color = StudioWarmAmber,
          )
        }
      }
    }

    // 2A. Applied changes with rationale + exact parameters
    if (report.appliedChanges.isNotEmpty()) {
      Text(
        text = stringResource(R.string.platform_audit_applied_section),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = trackColors.audioTrack,
      )
      report.appliedChanges.forEach { change ->
        Row(
          verticalAlignment = Alignment.Top,
          horizontalArrangement = Arrangement.spacedBy(5.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Icon(
            imageVector = Icons.Default.CheckCircle,
            contentDescription = null,
            tint = trackColors.audioTrack,
            modifier = Modifier.padding(top = 2.dp).size(12.dp),
          )
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "${change.toolName.displayName}: ${change.parametersSummary}",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Medium,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = "Por qué: ${change.rationale}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    }

    // 2B. Skipped actions with explicit skip reason + rationale
    if (report.skippedActions.isNotEmpty()) {
      Text(
        text = stringResource(R.string.platform_audit_skipped_section),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = trackColors.markerAmber,
      )
      report.skippedActions.forEach { skip ->
        Row(
          verticalAlignment = Alignment.Top,
          horizontalArrangement = Arrangement.spacedBy(5.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Icon(
            imageVector = Icons.Default.SkipNext,
            contentDescription = null,
            tint = trackColors.markerAmber,
            modifier = Modifier.padding(top = 2.dp).size(12.dp),
          )
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "${skip.toolName.displayName}: ${skip.skipReason}",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Medium,
              color = trackColors.markerAmber,
            )
            Text(
              text = "Criterio: ${skip.rationale}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    }

    report.voiceNarrationAudit?.let { voiceAudit ->
      VoiceNarrationAuditSection(voiceAudit = voiceAudit)
    }

    report.optionalVisualHookSuggestion?.let { tip ->
      Text(
        text = "Sugerencia opcional: $tip",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.tertiary,
      )
    }

    // 3. Editor visibility + RenderPlan + Undo/Redo confirmation
    Text(
      text = "${stringResource(R.string.platform_audit_editor_sync)}: ${report.editorVisibilityConfirmation.confirmationMessage}",
      style = MaterialTheme.typography.labelSmall,
      color =
        if (report.editorVisibilityConfirmation.timelineChanged ||
          report.editorVisibilityConfirmation.renderPlanUpdated
        ) {
          trackColors.audioTrack
        } else {
          MaterialTheme.colorScheme.onSurfaceVariant
        },
      modifier = Modifier.testTag("audit_editor_visibility_text"),
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlatformVoiceControlsCard(
  target: PlatformTarget,
  profile: PlatformEditProfile,
  voiceConfig: PlatformVoiceConfig,
  enabled: Boolean,
  onToggleEnabled: (Boolean) -> Unit,
  onSelectLanguage: (VoiceLanguage) -> Unit,
  onSelectMode: (VoiceNarrationMode) -> Unit,
  onSelectStyle: (VoiceStyle) -> Unit,
  onRunVoiceAgent: () -> Unit,
) {
  val selectedStyle = voiceConfig.resolvedStyle(target, profile)
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerLowest,
    shape = RoundedCornerShape(10.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.42f)),
    modifier = Modifier.fillMaxWidth().testTag("platform_voice_card_${target.name}"),
  ) {
    Column(
      modifier = Modifier.padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.weight(1f),
        ) {
          Icon(
            imageVector = Icons.Default.RecordVoiceOver,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.size(16.dp),
          )
          Column {
            Text(
              text = stringResource(R.string.platform_voice_section_title, target.displayName),
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.SemiBold,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = stringResource(R.string.platform_voice_toggle_label),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        Switch(
          checked = voiceConfig.enabled,
          enabled = enabled,
          onCheckedChange = onToggleEnabled,
          modifier = Modifier.testTag("platform_voice_switch_${target.name}"),
        )
      }

      Text(
        text = stringResource(R.string.platform_voice_language_label),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        VoiceLanguage.entries.forEach { lang ->
          FilterChip(
            selected = voiceConfig.language == lang,
            enabled = enabled,
            onClick = { onSelectLanguage(lang) },
            label = {
              Text(
                text = "${lang.shortTag} · ${lang.displayName}",
                style = MaterialTheme.typography.labelSmall,
              )
            },
            modifier =
              Modifier
                .minimumInteractiveComponentSize()
                .testTag("voice_lang_${target.name}_${lang.code}"),
          )
        }
      }

      Text(
        text = stringResource(R.string.platform_voice_mode_label),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        listOf(VoiceNarrationMode.AUTO_CONTEXT, VoiceNarrationMode.EXPLICIT_NARRATION).forEach { mode ->
          FilterChip(
            selected = voiceConfig.mode == mode,
            enabled = enabled,
            onClick = { onSelectMode(mode) },
            label = { Text(mode.displayName, style = MaterialTheme.typography.labelSmall) },
            modifier =
              Modifier
                .minimumInteractiveComponentSize()
                .testTag("voice_mode_${target.name}_${mode.name}"),
          )
        }
      }

      Text(
        text = stringResource(R.string.platform_voice_style_label),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        VoiceStyle.entries.forEach { style ->
          FilterChip(
            selected = selectedStyle == style,
            enabled = enabled,
            onClick = { onSelectStyle(style) },
            label = { Text(style.displayName, style = MaterialTheme.typography.labelSmall) },
            modifier =
              Modifier
                .minimumInteractiveComponentSize()
                .testTag("voice_style_${target.name}_${style.name}"),
          )
        }
      }

      FilledTonalButton(
        onClick = onRunVoiceAgent,
        enabled = enabled,
        modifier =
          Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag("voice_generate_button_${target.name}"),
      ) {
        Icon(
          imageVector = Icons.Default.RecordVoiceOver,
          contentDescription = null,
          modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
          text = stringResource(R.string.platform_voice_generate_action),
          style = MaterialTheme.typography.labelMedium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
private fun VoiceNarrationAuditSection(voiceAudit: VoiceNarrationAuditSummary) {
  val trackColors = LocalTrackColors.current
  val accent = if (voiceAudit.spoken) trackColors.audioTrack else trackColors.markerAmber
  Surface(
    color = ObsidianVoid.copy(alpha = 0.68f),
    shape = RoundedCornerShape(8.dp),
    border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
    modifier = Modifier.fillMaxWidth().testTag("voice_audit_section"),
  ) {
    Column(
      modifier = Modifier.padding(8.dp),
      verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          Icon(
            imageVector = Icons.Default.RecordVoiceOver,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(14.dp),
          )
          Text(
            text = "${stringResource(R.string.platform_voice_audit_title)} (${voiceAudit.languageDisplayName})",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = accent,
          )
        }
        Text(
          text =
            if (voiceAudit.spoken) {
              "${voiceAudit.generatedWordCount}/${voiceAudit.budgetedMaxWords} pal."
            } else {
              stringResource(R.string.platform_voice_omitted_badge)
            },
          style = StudioTabularTypography.badgeNumeric,
          color = accent,
        )
      }

      Text(
        text = voiceAudit.decisionOrOmissionReason,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      if (voiceAudit.spoken) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          if (voiceAudit.autoDuckingApplied) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
              Icon(
                imageVector = Icons.Default.GraphicEq,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(12.dp),
              )
              Text(
                text =
                  stringResource(
                    R.string.platform_voice_ducking_badge,
                    (voiceAudit.duckingAttenuationFactor * 100f).toInt(),
                  ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
              )
            }
          }
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
          ) {
            Icon(
              imageVector = Icons.Default.Subtitles,
              contentDescription = null,
              tint = trackColors.audioTrack,
              modifier = Modifier.size(12.dp),
            )
            Text(
              text = stringResource(R.string.platform_voice_sync_badge, voiceAudit.syncedSubtitlesCount),
              style = MaterialTheme.typography.labelSmall,
              color = trackColors.audioTrack,
            )
          }
        }

        if (voiceAudit.segments.isNotEmpty()) {
          Text(
            text =
              stringResource(
                R.string.platform_voice_script_title,
                voiceAudit.languageCode.uppercase(Locale.ROOT),
                voiceAudit.generatedWordCount,
                voiceAudit.budgetedMaxWords,
              ),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
          )
          voiceAudit.segments.forEach { seg ->
            Text(
              text =
                "[${seg.role.displayName} ${formatDurationSec(seg.startMs)}–${formatDurationSec(seg.endMs)}] ${seg.text}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    }
  }
}

private fun formatDurationSec(ms: Long): String =
  String.format(Locale.US, "%.1fs", ms / 1000.0)
