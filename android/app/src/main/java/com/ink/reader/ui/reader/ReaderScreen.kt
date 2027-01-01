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
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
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
    error: String?,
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
    val scope = rememberCoroutineScope()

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
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = Color.White
                )
            }
            error != null -> {
                Text(
                    text = error,
                    color = Color(0xFFEF4444),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp)
                )
            }
            pages.isEmpty() -> {
                Text(
                    text = "Sin páginas para mostrar",
                    color = Color.Gray,
                    modifier = Modifier.align(Alignment.Center)
                )
            }
            mode == ReadingMode.WEBTOON -> {
                val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentPage)
                LaunchedEffect(listState) {
                    snapshotFlow { listState.firstVisibleItemIndex }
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
                val pagerState = rememberPagerState(
                    initialPage = currentPage,
                    pageCount = { pages.size }
                )

                LaunchedEffect(pagerState) {
                    snapshotFlow { pagerState.currentPage }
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
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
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
                }
            }
        }

        // Bottom HUD
        AnimatedVisibility(
            visible = hudVisible && pages.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(
                        "${currentPage + 1} / ${pages.size}",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Slider(
                        value = currentPage.toFloat(),
                        onValueChange = { currentPage = it.toInt() },
                        valueRange = 0f..(pages.size - 1).coerceAtLeast(1).toFloat(),
                        modifier = Modifier.weight(1f)
                    )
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
