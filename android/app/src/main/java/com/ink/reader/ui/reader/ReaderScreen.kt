package com.ink.reader.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import com.ink.reader.VolumeKeyBus
import com.ink.reader.data.model.Chapter
import com.ink.reader.data.model.LibraryItem
import com.ink.reader.data.model.PageItem
import com.ink.reader.data.model.ReadingMode
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@Composable
fun ReaderScreen(
    manga: LibraryItem,
    chapter: Chapter,
    pages: List<PageItem>,
    initialPage: Int,
    initialMode: ReadingMode,
    loading: Boolean,
    loadingLabel: String = "Cargando páginas...",
    loadingPercent: Int = 0,
    error: String?,
    onRetry: (() -> Unit)? = null,
    nextChapterTitle: String? = null,
    onNextChapter: (() -> Unit)? = null,
    onSaveProgress: (pageIndex: Int, totalPages: Int, mode: ReadingMode) -> Unit,
    onBack: () -> Unit
) {
    var mode by remember(chapter.id) { mutableStateOf(initialMode) }
    var hudVisible by remember { mutableStateOf(true) }
    var currentPage by remember(chapter.id, pages.size) {
        mutableIntStateOf(initialPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0)))
    }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var dimmerAlpha by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val view = LocalView.current
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentPage)
    val pagerState = rememberPagerState(
        initialPage = currentPage,
        pageCount = { pages.size.coerceAtLeast(1) }
    )

    // Keep screen awake & enable hardware Volume keys for page turns while reading
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        VolumeKeyBus.readerActive = true
        onDispose {
            view.keepScreenOn = false
            VolumeKeyBus.readerActive = false
        }
    }

    LaunchedEffect(mode, pages.size) {
        VolumeKeyBus.events.collect { delta ->
            if (pages.isEmpty()) return@collect
            val target = (currentPage + delta).coerceIn(0, pages.lastIndex)
            currentPage = target
            if (mode == ReadingMode.WEBTOON) {
                listState.animateScrollToItem(target)
            } else {
                pagerState.animateScrollToPage(target)
            }
        }
    }

    // Preload next 4 pages in background with Coil for instant 0ms page turns
    LaunchedEffect(currentPage, pages) {
        if (pages.isNotEmpty()) {
            val loader = context.imageLoader
            val end = (currentPage + 4).coerceAtMost(pages.lastIndex)
            for (i in (currentPage + 1)..end) {
                loader.enqueue(
                    ImageRequest.Builder(context)
                        .data(pages[i].uriOrUrl)
                        .build()
                )
            }
        }
    }

    DisposableEffect(chapter.id, pages.size) {
        onDispose {
            if (pages.isNotEmpty()) {
                onSaveProgress(currentPage, pages.size, mode)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0A0A))
    ) {
        when {
            loading -> {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(color = Color.White)
                    Text(loadingLabel, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    if (loadingPercent > 0) {
                        LinearProgressIndicator(
                            progress = { (loadingPercent / 100f).coerceIn(0f, 1f) },
                            color = Color.White,
                            modifier = Modifier.width(220.dp)
                        )
                    }
                }
            }
            error != null -> {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(text = error, color = Color(0xFFEF4444))
                    if (onRetry != null) {
                        Button(onClick = onRetry) { Text("Reintentar") }
                    }
                }
            }
            pages.isEmpty() -> {
                Text(
                    text = "Sin páginas para mostrar",
                    color = Color.Gray,
                    modifier = Modifier.align(Alignment.Center)
                )
            }
            mode == ReadingMode.WEBTOON -> {
                LaunchedEffect(listState, pages.size) {
                    snapshotFlow {
                        if (!listState.canScrollForward && pages.isNotEmpty()) {
                            pages.lastIndex
                        } else {
                            listState.firstVisibleItemIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                        }
                    }
                        .distinctUntilChanged()
                        .collect { idx ->
                            currentPage = idx
                            onSaveProgress(idx, pages.size, mode)
                        }
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { hudVisible = !hudVisible },
                                onDoubleTap = {
                                    zoomScale = if (zoomScale > 1.2f) 1f else 2f
                                    panOffset = Offset.Zero
                                }
                            )
                        }
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextZoom = (zoomScale * zoom).coerceIn(1f, 3.5f)
                                zoomScale = nextZoom
                                panOffset = if (nextZoom > 1f) panOffset + pan else Offset.Zero
                            }
                        }
                        .graphicsLayer {
                            scaleX = zoomScale
                            scaleY = zoomScale
                            translationX = panOffset.x
                        }
                ) {
                    items(pages, key = { it.index }) { page ->
                        AsyncImage(
                            model = page.uriOrUrl,
                            contentDescription = "Página ${page.index + 1}",
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                "✓ Fin de ${chapter.title}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFF22C55E)
                            )
                            if (nextChapterTitle != null && onNextChapter != null) {
                                Button(
                                    onClick = {
                                        onSaveProgress((pages.size - 1).coerceAtLeast(0), pages.size, mode)
                                        onNextChapter()
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Siguiente: $nextChapterTitle →", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            } else {
                                Button(
                                    onClick = {
                                        onSaveProgress((pages.size - 1).coerceAtLeast(0), pages.size, mode)
                                        onBack()
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("✓ Finalizado · Volver")
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                LaunchedEffect(pagerState, pages.size) {
                    snapshotFlow { pagerState.currentPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0)) }
                        .distinctUntilChanged()
                        .collect { idx ->
                            currentPage = idx
                            zoomScale = 1f
                            panOffset = Offset.Zero
                            onSaveProgress(idx, pages.size, mode)
                        }
                }

                HorizontalPager(
                    state = pagerState,
                    reverseLayout = mode == ReadingMode.RTL,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(mode) {
                            detectTapGestures(
                                onDoubleTap = {
                                    zoomScale = if (zoomScale > 1.2f) 1f else 2.2f
                                    panOffset = Offset.Zero
                                },
                                onTap = { offset ->
                                    val w = size.width.toFloat()
                                    when {
                                        offset.x < w * 0.28f -> scope.launch {
                                            val target = if (mode == ReadingMode.RTL) {
                                                (pagerState.currentPage + 1).coerceAtMost(pages.lastIndex)
                                            } else {
                                                (pagerState.currentPage - 1).coerceAtLeast(0)
                                            }
                                            pagerState.animateScrollToPage(target)
                                        }
                                        offset.x > w * 0.72f -> scope.launch {
                                            val target = if (mode == ReadingMode.RTL) {
                                                (pagerState.currentPage - 1).coerceAtLeast(0)
                                            } else {
                                                (pagerState.currentPage + 1).coerceAtMost(pages.lastIndex)
                                            }
                                            pagerState.animateScrollToPage(target)
                                        }
                                        else -> hudVisible = !hudVisible
                                    }
                                }
                            )
                        }
                ) { pageIdx ->
                    val page = pages[pageIdx]
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    val nextZoom = (zoomScale * zoom).coerceIn(1f, 3.5f)
                                    zoomScale = nextZoom
                                    panOffset = if (nextZoom > 1f) panOffset + pan else Offset.Zero
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            model = page.uriOrUrl,
                            contentDescription = "Página ${page.index + 1}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = zoomScale
                                    scaleY = zoomScale
                                    translationX = panOffset.x
                                    translationY = panOffset.y
                                }
                        )
                    }
                }
            }
        }

        // Top HUD
        AnimatedVisibility(
            visible = hudVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = {
                            if (pages.isNotEmpty()) onSaveProgress(currentPage, pages.size, mode)
                            onBack()
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                manga.title,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                chapter.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(start = 8.dp, top = 4.dp)
                    ) {
                        ReadingMode.entries.forEach { m ->
                            FilterChip(
                                selected = mode == m,
                                onClick = {
                                    mode = m
                                    zoomScale = 1f
                                    panOffset = Offset.Zero
                                    if (pages.isNotEmpty()) onSaveProgress(currentPage, pages.size, m)
                                },
                                label = { Text(m.label) }
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 2.dp)
                    ) {
                        Text(
                            "☀ Brillo",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Slider(
                            value = 1f - dimmerAlpha,
                            onValueChange = { dimmerAlpha = (1f - it).coerceIn(0f, 0.72f) },
                            valueRange = 0.28f..1f,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            "${((1f - dimmerAlpha) * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Night dimmer overlay (non-blocking visual filter)
        if (dimmerAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = dimmerAlpha))
            )
        }

        // Bottom HUD
        AnimatedVisibility(
            visible = hudVisible && pages.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(
                        "${currentPage + 1} / ${pages.size}",
                        style = MaterialTheme.typography.labelMedium
                    )
                    if (pages.size > 1) {
                        Slider(
                            value = currentPage.toFloat().coerceIn(0f, (pages.size - 1).toFloat()),
                            onValueChange = { target ->
                                val idx = target.toInt().coerceIn(0, pages.lastIndex)
                                currentPage = idx
                                scope.launch {
                                    if (mode == ReadingMode.WEBTOON) {
                                        listState.scrollToItem(idx)
                                    } else {
                                        pagerState.scrollToPage(idx)
                                    }
                                }
                            },
                            valueRange = 0f..(pages.size - 1).toFloat(),
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Box(modifier = Modifier.weight(1f))
                    }
                    Text(
                        "${(zoomScale * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
