package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Api
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Cookie
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AutomationConfig
import com.example.ui.IgVerifyUiState
import com.example.ui.PrTestUiState
import com.example.ui.theme.CrimsonError
import com.example.ui.theme.MintTertiary
import kotlin.math.roundToInt

@Composable
fun SetupScreen(
    config: AutomationConfig,
    igVerifyState: IgVerifyUiState,
    prTestState: PrTestUiState,
    onVerifyInstagram: (String) -> Unit,
    onTestPrSocial: (String, String) -> Unit,
    onSaveAndContinue: (
        cookie: String,
        baseUrl: String,
        token: String,
        threshold: Int,
        followMinMs: Long,
        followMaxMs: Long,
        unfollowMinMs: Long,
        unfollowMaxMs: Long,
    ) -> Unit,
    modifier: Modifier = Modifier,
) {
    var cookieHeader by rememberSaveable { mutableStateOf(config.igCookieHeader) }
    var baseUrl by rememberSaveable { mutableStateOf(config.prApiBaseUrl) }
    var token by rememberSaveable { mutableStateOf(config.prApiToken) }
    var showToken by rememberSaveable { mutableStateOf(false) }

    var thresholdSlider by rememberSaveable { mutableFloatStateOf(config.followThreshold.toFloat()) }
    var followMinSec by rememberSaveable { mutableFloatStateOf((config.followDelayMinMs / 1000f).coerceIn(10f, 180f)) }
    var followMaxSec by rememberSaveable { mutableFloatStateOf((config.followDelayMaxMs / 1000f).coerceIn(10f, 180f)) }
    var unfollowMinSec by rememberSaveable { mutableFloatStateOf((config.unfollowDelayMinMs / 1000f).coerceIn(10f, 120f)) }
    var unfollowMaxSec by rememberSaveable { mutableFloatStateOf((config.unfollowDelayMaxMs / 1000f).coerceIn(10f, 120f)) }

    LaunchedEffect(config.prApiBaseUrl, config.prApiToken) {
        baseUrl = config.prApiBaseUrl
        token = config.prApiToken
    }
    LaunchedEffect(config.igCookieHeader) {
        if (cookieHeader.isBlank() && config.igCookieHeader.isNotBlank()) {
            cookieHeader = config.igCookieHeader
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Configuration",
                style = MaterialTheme.typography.headlineLarge,
            )

            // Instagram section
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.Cookie,
                            contentDescription = "Instagram Session",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.setup_instagram_section),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }

                    OutlinedTextField(
                        value = cookieHeader,
                        onValueChange = { cookieHeader = it },
                        label = { Text(stringResource(R.string.setup_cookie_label)) },
                        placeholder = { Text(stringResource(R.string.setup_cookie_placeholder)) },
                        minLines = 3,
                        maxLines = 5,
                        textStyle = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("setup_ig_cookie_input"),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = { onVerifyInstagram(cookieHeader) },
                            enabled = igVerifyState !is IgVerifyUiState.Verifying && cookieHeader.isNotBlank(),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("setup_verify_ig_button"),
                        ) {
                            if (igVerifyState is IgVerifyUiState.Verifying) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Verifying…")
                            } else {
                                Text(stringResource(R.string.setup_verify_button))
                            }
                        }

                        if (config.igUsername.isNotBlank() && igVerifyState is IgVerifyUiState.Idle) {
                            Text(
                                text = "@${config.igUsername} · ${config.igFollowingCount}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MintTertiary,
                            )
                        }
                    }

                    when (igVerifyState) {
                        is IgVerifyUiState.Verified -> {
                            Surface(
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.CheckCircle,
                                        contentDescription = "Verified",
                                        tint = MintTertiary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "@${igVerifyState.username} · ${igVerifyState.followingCount} following",
                                        color = MintTertiary,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                        is IgVerifyUiState.Error -> {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = igVerifyState.message,
                                    color = CrimsonError,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            }

            // pr.social API section
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.Api,
                            contentDescription = "pr.social API",
                            tint = MaterialTheme.colorScheme.secondary,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.setup_pr_section),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }

                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text(stringResource(R.string.setup_base_url_label)) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("setup_pr_url_input"),
                    )

                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text(stringResource(R.string.setup_token_label)) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.labelMedium,
                        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(
                                onClick = { showToken = !showToken },
                                modifier = Modifier.testTag("setup_toggle_token_visibility"),
                            ) {
                                Icon(
                                    imageVector = if (showToken) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = if (showToken) "Hide token" else "Show token",
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("setup_pr_token_input"),
                    )

                    OutlinedButton(
                        onClick = { onTestPrSocial(baseUrl, token) },
                        enabled = prTestState !is PrTestUiState.Testing,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("setup_test_pr_button"),
                    ) {
                        if (prTestState is PrTestUiState.Testing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Testing…")
                        } else {
                            Text(stringResource(R.string.setup_test_button))
                        }
                    }

                    when (prTestState) {
                        is PrTestUiState.Success -> {
                            Surface(
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "✔ ${prTestState.serviceCount} services found (${prTestState.latencyMs}ms)",
                                    color = MintTertiary,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                        is PrTestUiState.Failure -> {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = prTestState.displayText,
                                    color = CrimsonError,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            }

            // Thresholds & Delays
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.Speed,
                            contentDescription = "Limits and Delays",
                            tint = MaterialTheme.colorScheme.tertiary,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.setup_limits_section),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Follow threshold", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "${thresholdSlider.roundToInt()} accounts",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Slider(
                        value = thresholdSlider,
                        onValueChange = { thresholdSlider = it },
                        valueRange = 10f..300f,
                        modifier = Modifier.testTag("setup_threshold_slider"),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Follow delay", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "${followMinSec.roundToInt()}s – ${followMaxSec.roundToInt()}s",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    RangeSlider(
                        value = followMinSec..followMaxSec,
                        onValueChange = { range ->
                            followMinSec = range.start
                            followMaxSec = range.endInclusive.coerceAtLeast(range.start)
                        },
                        valueRange = 10f..180f,
                        modifier = Modifier.testTag("setup_follow_delay_slider"),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Unfollow delay", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "${unfollowMinSec.roundToInt()}s – ${unfollowMaxSec.roundToInt()}s",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                    RangeSlider(
                        value = unfollowMinSec..unfollowMaxSec,
                        onValueChange = { range ->
                            unfollowMinSec = range.start
                            unfollowMaxSec = range.endInclusive.coerceAtLeast(range.start)
                        },
                        valueRange = 10f..120f,
                        modifier = Modifier.testTag("setup_unfollow_delay_slider"),
                    )
                }
            }

            Button(
                onClick = {
                    onSaveAndContinue(
                        cookieHeader,
                        baseUrl,
                        token,
                        thresholdSlider.roundToInt(),
                        followMinSec.roundToInt() * 1000L,
                        followMaxSec.roundToInt() * 1000L,
                        unfollowMinSec.roundToInt() * 1000L,
                        unfollowMaxSec.roundToInt() * 1000L,
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("setup_save_continue_button"),
            ) {
                Text(stringResource(R.string.setup_save_continue))
            }

            Spacer(modifier = Modifier.height(72.dp))
        }
    }
}
