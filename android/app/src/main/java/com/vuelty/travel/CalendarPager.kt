package com.vuelty.travel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import kotlin.math.abs

@Composable
fun CalendarPager(
    pageCount: Int,
    currentPage: Int,
    onPageSettled: (Int) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (Int) -> Unit,
) {
    val safePageCount = pageCount.coerceAtLeast(1)
    val safeCurrentPage = currentPage.coerceIn(0, safePageCount - 1)
    val pagerState = rememberPagerState(initialPage = safeCurrentPage, pageCount = { safePageCount })
    val latestCurrentPage by rememberUpdatedState(safeCurrentPage)
    val latestOnPageSettled by rememberUpdatedState(onPageSettled)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { settledPage ->
            if (settledPage != latestCurrentPage) latestOnPageSettled(settledPage)
        }
    }
    LaunchedEffect(safeCurrentPage, safePageCount) {
        if (!pagerState.isScrollInProgress && pagerState.settledPage != safeCurrentPage) {
            if (abs(pagerState.settledPage - safeCurrentPage) == 1) pagerState.animateScrollToPage(safeCurrentPage) else pagerState.scrollToPage(safeCurrentPage)
        }
    }
    HorizontalPager(state = pagerState, modifier = modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { page -> page }) { page ->
        Box(Modifier.fillMaxSize()) { content(page) }
    }
}
