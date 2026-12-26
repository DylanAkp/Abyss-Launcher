package dev.dylanakp.abysstvlauncher.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import dev.dylanakp.abysstvlauncher.R
import dev.dylanakp.abysstvlauncher.data.SeerSeasonInfo
import dev.dylanakp.abysstvlauncher.model.MediaCategory
import dev.dylanakp.abysstvlauncher.model.MediaItem
import dev.dylanakp.abysstvlauncher.model.SeerMediaStatus
import dev.dylanakp.abysstvlauncher.theme.AbyssBorderHairline
import dev.dylanakp.abysstvlauncher.theme.AbyssColorRating
import dev.dylanakp.abysstvlauncher.theme.AbyssSurfaceGlassElevated
import dev.dylanakp.abysstvlauncher.theme.AbyssTextPrimary
import dev.dylanakp.abysstvlauncher.theme.AbyssTextSecondary
import dev.dylanakp.abysstvlauncher.ui.focus.FocusSlotHolder
import dev.dylanakp.abysstvlauncher.ui.focus.LocalFocusSlots
import dev.dylanakp.abysstvlauncher.ui.focus.tvClickable

@Composable
fun MediaDetailModal(
    item: MediaItem?,
    isSeerConfigured: Boolean = false,
    seerSeasons: List<SeerSeasonInfo> = emptyList(),
    isLoadingSeerSeasons: Boolean = false,
    onDismiss: () -> Unit,
    onPlay: (MediaItem) -> Unit,
    onRequestOnSeer: ((MediaItem, List<Int>?) -> Unit)? = null
) {
    if (item == null) return

    val primaryButtonRequester = remember { FocusRequester() }

    val isAvailable = item.streamUrl.isNotBlank() || item.jellyfinId.isNotBlank() || (isSeerConfigured && item.seerStatus == SeerMediaStatus.AVAILABLE)
    val canRequest = isSeerConfigured && !isAvailable && item.tmdbId != null && item.seerStatus != SeerMediaStatus.PROCESSING && item.seerStatus != SeerMediaStatus.PENDING_APPROVAL
    val isTvRequestable = canRequest && item.category == MediaCategory.SERIES
    val requestableSeasonNums = remember(seerSeasons) {
        seerSeasons.filter { it.isRequestable }.map { it.seasonNumber }
    }
    var selectedSeasons by remember(item.id, requestableSeasonNums) {
        mutableStateOf(requestableSeasonNums.toSet())
    }
    val allRequestableSelected = requestableSeasonNums.isNotEmpty() && selectedSeasons.size == requestableSeasonNums.size

    AbyssModalHost(
        onDismiss = onDismiss,
        initialFocusRequester = primaryButtonRequester,
        restoreFocusTo = LocalFocusSlots.current.requester(FocusSlotHolder.FIRST_CONTENT),
        scrimColor = Color(0xCC000000),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.68f)
                .fillMaxHeight(0.72f)
                .clip(RoundedCornerShape(20.dp))
                .background(AbyssSurfaceGlassElevated)
                .pointerInput(Unit) { detectTapGestures { } }
        ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp)
                ) {
                    // Left: Poster
                    Box(
                        modifier = Modifier
                            .width(170.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x22FFFFFF))
                    ) {
                        AbyssMediaArtwork(
                            imageUrl = item.posterUrl.ifBlank { item.backdropUrl },
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    Spacer(modifier = Modifier.width(24.dp))

                    // Right: Information & Actions
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            // Category & Seer Status Tag
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val catLabel = when (item.category) {
                                    MediaCategory.SERIES -> stringResource(R.string.badge_series)
                                    else -> stringResource(R.string.badge_movie)
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0x337C5CFF))
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = catLabel,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, fontSize = 10.sp),
                                        color = Color(0xFFC4B5FD)
                                    )
                                }

                                if (isSeerConfigured && item.seerStatus != SeerMediaStatus.UNKNOWN) {
                                    val (statusBg, statusFg, statusTextRes) = when (item.seerStatus) {
                                        SeerMediaStatus.AVAILABLE -> Triple(Color(0x3310B981), Color(0xFF6EE7B7), R.string.details_status_available)
                                        SeerMediaStatus.PROCESSING -> Triple(Color(0x3306B6D4), Color(0xFF67E8F9), R.string.details_status_processing)
                                        SeerMediaStatus.PENDING_APPROVAL -> Triple(Color(0x33F59E0B), Color(0xFFFCD34D), R.string.details_status_pending)
                                        SeerMediaStatus.PARTIALLY_AVAILABLE -> Triple(Color(0x333B82F6), Color(0xFF93C5FD), R.string.details_status_partially_available)
                                        SeerMediaStatus.UNKNOWN -> Triple(Color(0x22FFFFFF), AbyssTextSecondary, R.string.details_status_not_requested)
                                    }
                                    val statusText = stringResource(statusTextRes)
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(statusBg)
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = statusText,
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, fontSize = 10.sp),
                                            color = statusFg
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Text(
                                text = item.title(),
                                style = MaterialTheme.typography.headlineMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 24.sp
                                ),
                                color = AbyssTextPrimary,
                                maxLines = 2
                            )

                            Spacer(modifier = Modifier.height(6.dp))

                            // Metadata Badges (Rating, Year, Duration)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (item.rating.isNotBlank() && item.rating != "0" && item.rating != "0.0") {
                                    Text(
                                        text = "★ ${item.rating}",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = AbyssColorRating
                                    )
                                }
                                if (item.year.isNotBlank()) {
                                    Text(
                                        text = item.year,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = AbyssTextSecondary
                                    )
                                }
                                if (item.duration().isNotBlank()) {
                                    Text(
                                        text = "•  ${item.duration()}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = AbyssTextSecondary
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            Text(
                                text = item.synopsis().ifBlank {
                                    stringResource(R.string.no_synopsis_available)
                                },
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp
                                ),
                                color = AbyssTextSecondary,
                                maxLines = when {
                                    isSeerConfigured && (item.seerStatus == SeerMediaStatus.PROCESSING || item.downloadProgress != null) -> 3
                                    isTvRequestable && (isLoadingSeerSeasons || seerSeasons.isNotEmpty()) -> 3
                                    else -> 5
                                }
                            )

                            // Seer TV Season Picker
                            if (isTvRequestable && (isLoadingSeerSeasons || seerSeasons.isNotEmpty())) {
                                Spacer(modifier = Modifier.height(12.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = stringResource(R.string.seer_select_seasons_label),
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 11.sp
                                        ),
                                        color = AbyssTextSecondary
                                    )
                                    if (isLoadingSeerSeasons) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            CircularProgressIndicator(
                                                color = Color(0xFFC4B5FD),
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Text(
                                                text = stringResource(R.string.seer_loading_seasons),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = AbyssTextSecondary
                                            )
                                        }
                                    } else {
                                        LazyRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            if (requestableSeasonNums.size > 1) {
                                                item(key = "season_all") {
                                                    SeerSeasonChip(
                                                        label = stringResource(R.string.seer_all_seasons),
                                                        isSelected = allRequestableSelected,
                                                        enabled = true,
                                                        statusDotColor = null,
                                                        onClick = {
                                                            selectedSeasons = if (allRequestableSelected) {
                                                                emptySet()
                                                            } else {
                                                                requestableSeasonNums.toSet()
                                                            }
                                                        }
                                                    )
                                                }
                                            }
                                            items(
                                                items = seerSeasons,
                                                key = { s -> "season_${s.seasonNumber}" }
                                            ) { season ->
                                                val isPicked = selectedSeasons.contains(season.seasonNumber)
                                                val dotColor = when (season.status) {
                                                    SeerMediaStatus.AVAILABLE -> Color(0xFF6EE7B7)
                                                    SeerMediaStatus.PROCESSING -> Color(0xFF67E8F9)
                                                    SeerMediaStatus.PENDING_APPROVAL -> Color(0xFFFCD34D)
                                                    SeerMediaStatus.PARTIALLY_AVAILABLE -> Color(0xFF93C5FD)
                                                    SeerMediaStatus.UNKNOWN -> null
                                                }
                                                SeerSeasonChip(
                                                    label = "S${season.seasonNumber}",
                                                    isSelected = isPicked,
                                                    enabled = season.isRequestable,
                                                    statusDotColor = dotColor,
                                                    onClick = {
                                                        if (season.isRequestable) {
                                                            selectedSeasons = if (isPicked) {
                                                                selectedSeasons - season.seasonNumber
                                                            } else {
                                                                selectedSeasons + season.seasonNumber
                                                            }
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Active Seer Download Telemetry
                            if (isSeerConfigured && (item.seerStatus == SeerMediaStatus.PROCESSING || item.downloadProgress != null)) {
                                Spacer(modifier = Modifier.height(12.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0x2206B6D4))
                                        .padding(12.dp)
                                    ) {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    AbyssIcon(
                                                        type = AbyssIconType.DOWNLOAD,
                                                        color = Color(0xFF67E8F9),
                                                        size = 13.dp
                                                    )
                                                    Text(
                                                        text = stringResource(R.string.downloading_in_progress),
                                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                        color = Color(0xFF67E8F9)
                                                    )
                                                }

                                                if (item.downloadProgress != null) {
                                                    Text(
                                                        text = "${(item.downloadProgress * 100).toInt()}%",
                                                        style = MaterialTheme.typography.labelLarge.copy(
                                                            fontWeight = FontWeight.Bold,
                                                            fontSize = 14.sp
                                                        ),
                                                        color = Color(0xFFE0F2FE)
                                                    )
                                                }
                                            }

                                            // Progress Bar
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(6.dp)
                                                    .clip(RoundedCornerShape(3.dp))
                                                    .background(Color(0x33FFFFFF))
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxHeight()
                                                        .fillMaxWidth(item.downloadProgress?.coerceIn(0.02f, 1f) ?: 0.5f)
                                                        .background(Color(0xFF06B6D4))
                                                )
                                            }

                                            // Subtitle info: size and ETA
                                            val details = listOfNotNull(
                                                item.downloadSizeStr,
                                                item.downloadEta?.let { stringResource(R.string.download_eta, it) }
                                            )
                                            if (details.isNotEmpty()) {
                                                Text(
                                                    text = details.joinToString(" • "),
                                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                                    color = AbyssTextSecondary
                                                )
                                            } else {
                                                Text(
                                                    text = stringResource(R.string.download_processing),
                                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                                    color = AbyssTextSecondary
                                                )
                                            }
                                        }
                                    }
                            }
                        }

                        // Action Buttons: Play or Request on Seer
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isAvailable) {
                                ModalActionButton(
                                    label = stringResource(R.string.details_play),
                                    icon = AbyssIconType.PLAY,
                                    isPrimary = true,
                                    focusRequester = primaryButtonRequester,
                                    onClick = { onPlay(item) }
                                )
                            } else if (canRequest && onRequestOnSeer != null) {
                                val requestLabel = when {
                                    !isTvRequestable || seerSeasons.isEmpty() -> stringResource(R.string.cta_request_on_seer)
                                    allRequestableSelected && requestableSeasonNums.size == seerSeasons.size ->
                                        stringResource(R.string.seer_request_all_seasons)
                                    selectedSeasons.size == 1 ->
                                        stringResource(R.string.seer_request_one_season, selectedSeasons.first())
                                    selectedSeasons.isNotEmpty() ->
                                        stringResource(R.string.seer_request_n_seasons, selectedSeasons.size)
                                    else -> stringResource(R.string.seer_request_all_seasons)
                                }
                                ModalActionButton(
                                    label = requestLabel,
                                    icon = AbyssIconType.PLAY,
                                    isPrimary = true,
                                    focusRequester = primaryButtonRequester,
                                    onClick = {
                                        val seasonsParam: List<Int>? = if (!isTvRequestable || seerSeasons.isEmpty()) {
                                            null
                                        } else if (selectedSeasons.isEmpty()) {
                                            if (requestableSeasonNums.size == seerSeasons.size) null else requestableSeasonNums
                                        } else if (selectedSeasons.size == seerSeasons.size) {
                                            null
                                        } else {
                                            selectedSeasons.sorted()
                                        }
                                        onRequestOnSeer(item, seasonsParam)
                                    }
                                )
                            }

                            val hasPrimaryAction = isAvailable || (canRequest && onRequestOnSeer != null)
                            ModalActionButton(
                                label = stringResource(R.string.details_close),
                                icon = AbyssIconType.ARROW_LEFT,
                                isPrimary = !hasPrimaryAction,
                                focusRequester = if (!hasPrimaryAction) primaryButtonRequester else null,
                                onClick = onDismiss
                            )
                        }
                    }
                }
            }
        }
    }

@Composable
private fun ModalActionButton(
    label: String,
    icon: AbyssIconType,
    isPrimary: Boolean,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .graphicsLayer {
                val s = if (isFocused) 1.05f else 1f
                scaleX = s
                scaleY = s
            }
            .clip(RoundedCornerShape(50))
            .background(
                when {
                    isFocused -> Color.White
                    isPrimary -> Color(0x337C5CFF)
                    else -> Color(0x18FFFFFF)
                }
            )
            .tvClickable(onFocused = { isFocused = it }, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AbyssIcon(
                type = icon,
                color = when {
                    isFocused -> Color.Black
                    isPrimary -> Color(0xFFC4B5FD)
                    else -> AbyssTextPrimary
                },
                size = 12.dp
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                ),
                color = when {
                    isFocused -> Color.Black
                    isPrimary -> Color(0xFFEDE9FE)
                    else -> AbyssTextPrimary
                }
            )
        }
    }
}

@Composable
private fun SeerSeasonChip(
    label: String,
    isSelected: Boolean,
    enabled: Boolean,
    statusDotColor: Color?,
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }

    val bgColor = when {
        isFocused -> Color.White
        !enabled -> Color(0x14FFFFFF)
        isSelected -> Color(0x447C5CFF)
        else -> Color(0x1EFFFFFF)
    }
    val borderColor = when {
        isFocused -> Color.White
        isSelected && enabled -> Color(0x99C4B5FD)
        else -> Color.Transparent
    }
    val textColor = when {
        isFocused -> Color.Black
        !enabled -> AbyssTextSecondary
        isSelected -> Color(0xFFEDE9FE)
        else -> AbyssTextPrimary
    }

    Box(
        modifier = Modifier
            .graphicsLayer {
                val s = if (isFocused) 1.06f else 1f
                scaleX = s
                scaleY = s
            }
            .clip(RoundedCornerShape(50))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(50))
            .tvClickable(onFocused = { isFocused = it }, isBusy = !enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (statusDotColor != null) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(RoundedCornerShape(50))
                        .background(statusDotColor)
                )
            } else if (isSelected && enabled) {
                AbyssIcon(
                    type = AbyssIconType.CHECK,
                    color = if (isFocused) Color.Black else Color(0xFFC4B5FD),
                    size = 11.dp
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (isFocused || isSelected) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 12.sp
                ),
                color = textColor,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
