package com.animechecker.local.ui.widget

import android.content.Context
import android.graphics.Bitmap
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * 组件封面加载。
 * 通过Coil加载器加载。
 * 失败返回null，界面回退纯文字卡片。
 */
internal suspend fun loadWidgetCover(
    context: Context,
    url: String?,
    maxPx: Int = SINGLE_COVER_SIZE_PX,
): Bitmap? {
    if (url == null) return null
    return withContext(Dispatchers.IO) {
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(maxPx)
            .build()
        (context.imageLoader.execute(request) as? SuccessResult)?.image?.toBitmap()
    }
}

/**
 * 列表模式缩略图并发加载：去重并限制上限，避免超出RemoteViews Binder IPC体积限制。
 */
internal suspend fun loadWidgetCovers(
    context: Context,
    urls: List<String?>,
    maxPx: Int = LIST_COVER_SIZE_PX,
): Map<String, Bitmap> {
    val targets = urls.filterNotNull().distinct().take(MAX_LIST_COVERS)
    if (targets.isEmpty()) return emptyMap()
    return coroutineScope {
        targets.map { url ->
            async(Dispatchers.IO) {
                loadWidgetCover(context, url, maxPx)?.let { url to it }
            }
        }.awaitAll().filterNotNull().toMap()
    }
}

/** 封面加载状态。 */
internal sealed interface CoverState {
    data object Loading : CoverState
    data class Ready(val bitmap: Bitmap) : CoverState
    data object Failed : CoverState
}

private const val SINGLE_COVER_SIZE_PX = 360
private const val LIST_COVER_SIZE_PX = 120
private const val MAX_LIST_COVERS = 8
