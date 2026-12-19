package com.animechecker.local.ui.detail

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.animechecker.local.ui.Strings
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

internal const val LIGHTBOX_MIN_SCALE = 1f
internal const val LIGHTBOX_MAX_SCALE = 4f
internal const val LIGHTBOX_DOUBLE_TAP_SCALE = 2.5f

internal data class LightboxTransform(
    val scale: Float = LIGHTBOX_MIN_SCALE,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
)

/**
 * 约束灯箱缩放与平移范围：缩回 1x 或容器尺寸未知时重置偏移；
 * 放大时将偏移限制在图片边缘不脱离视口边界内。
 */
internal fun clampLightboxTransform(
    scale: Float,
    offsetX: Float,
    offsetY: Float,
    containerWidth: Float,
    containerHeight: Float,
): LightboxTransform {
    val clampedScale = scale.coerceIn(LIGHTBOX_MIN_SCALE, LIGHTBOX_MAX_SCALE)
    if (clampedScale <= LIGHTBOX_MIN_SCALE || containerWidth <= 0f || containerHeight <= 0f) {
        return LightboxTransform(scale = LIGHTBOX_MIN_SCALE, offsetX = 0f, offsetY = 0f)
    }
    val maxOffsetX = (containerWidth * (clampedScale - 1f)) / 2f
    val maxOffsetY = (containerHeight * (clampedScale - 1f)) / 2f
    return LightboxTransform(
        scale = clampedScale,
        offsetX = offsetX.coerceIn(-maxOffsetX, maxOffsetX),
        offsetY = offsetY.coerceIn(-maxOffsetY, maxOffsetY),
    )
}

/** 双击切换缩放倍率：接近 1x 时放大至默认双击倍率，否则还原 1x。 */
internal fun toggleDoubleTapScale(currentScale: Float): Float =
    if (currentScale > 1.05f) LIGHTBOX_MIN_SCALE else LIGHTBOX_DOUBLE_TAP_SCALE

/** 根据下滑距离计算背景遮罩透明度，最低保留 0.2f。 */
internal fun dismissDragAlpha(
    dragY: Float,
    maxDragPx: Float,
    baseAlpha: Float = 0.92f,
): Float {
    val safeDrag = dragY.coerceAtLeast(0f)
    if (maxDragPx <= 0f) return baseAlpha
    val progress = (safeDrag / maxDragPx).coerceIn(0f, 1f)
    val minAlpha = 0.2f
    return (baseAlpha - (baseAlpha - minAlpha) * progress).coerceIn(minAlpha, baseAlpha)
}

/** 仅当高清图地址非空且与预览图不同时，才需要按需加载高清图层。 */
internal fun resolveHdCoverUrl(previewUrl: String, hdUrl: String?): String? =
    hdUrl?.takeIf { it.isNotBlank() && it != previewUrl }

/**
 * 详情页封面全屏灯箱：支持双指缩放、拖拽平移、双击放大/还原、未缩放时下滑关闭与点击关闭。
 * 先展示已缓存的 [previewUrl]，并在存在不同的 [hdUrl] 时在后台按需叠加高清图。
 */
@Composable
internal fun CoverLightbox(
    previewUrl: String,
    hdUrl: String?,
    contentDescription: String,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 120.dp.toPx() }
    val backdropFadeDistancePx = with(density) { 320.dp.toPx() }
    val targetHdUrl = remember(previewUrl, hdUrl) { resolveHdCoverUrl(previewUrl, hdUrl) }

    var scale by remember { mutableFloatStateOf(LIGHTBOX_MIN_SCALE) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var dismissDragY by remember { mutableFloatStateOf(0f) }
    var animJob by remember { mutableStateOf<Job?>(null) }

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var previewState by remember(previewUrl) {
        mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty)
    }
    var hdState by remember(targetHdUrl) {
        mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty)
    }

    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentContainerSize by rememberUpdatedState(containerSize)

    val backdropAlpha = dismissDragAlpha(dismissDragY, backdropFadeDistancePx)
    val dragFraction = if (backdropFadeDistancePx > 0f) {
        (dismissDragY / backdropFadeDistancePx).coerceIn(0f, 1f)
    } else {
        0f
    }
    val dragScaleFactor = 1f - (dragFraction * 0.15f)

    fun animateTransformTo(target: LightboxTransform) {
        animJob?.cancel()
        val startScale = scale
        val startOffsetX = offsetX
        val startOffsetY = offsetY
        dismissDragY = 0f
        animJob = scope.launch {
            animate(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            ) { progress, _ ->
                scale = startScale + (target.scale - startScale) * progress
                offsetX = startOffsetX + (target.offsetX - startOffsetX) * progress
                offsetY = startOffsetY + (target.offsetY - startOffsetY) * progress
            }
        }
    }

    fun animateDismissDragBack() {
        animJob?.cancel()
        val startDragY = dismissDragY
        animJob = scope.launch {
            animate(
                initialValue = startDragY,
                targetValue = 0f,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            ) { value, _ ->
                dismissDragY = value
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = backdropAlpha))
                .onSizeChanged { containerSize = it }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            if (scale <= 1.05f) {
                                currentOnDismiss()
                            }
                        },
                        onDoubleTap = { tapOffset ->
                            val targetScale = toggleDoubleTapScale(scale)
                            val size = currentContainerSize
                            val target = if (targetScale <= LIGHTBOX_MIN_SCALE || size.width <= 0 || size.height <= 0) {
                                LightboxTransform(scale = LIGHTBOX_MIN_SCALE, offsetX = 0f, offsetY = 0f)
                            } else {
                                val centerX = size.width / 2f
                                val centerY = size.height / 2f
                                val rawOffsetX = (centerX - tapOffset.x) * (targetScale - 1f)
                                val rawOffsetY = (centerY - tapOffset.y) * (targetScale - 1f)
                                clampLightboxTransform(
                                    scale = targetScale,
                                    offsetX = rawOffsetX,
                                    offsetY = rawOffsetY,
                                    containerWidth = size.width.toFloat(),
                                    containerHeight = size.height.toFloat(),
                                )
                            }
                            animateTransformTo(target)
                        },
                    )
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        animJob?.cancel()
                        val touchSlop = viewConfiguration.touchSlop
                        var pastTouchSlop = false
                        var totalDragX = 0f
                        var totalDragY = 0f
                        var isDismissDragging = false
                        var isZoomingOrPanning = false

                        do {
                            val event = awaitPointerEvent()
                            val canceled = event.changes.any { it.isConsumed }
                            if (canceled) break

                            val pressedChanges = event.changes.filter { it.pressed }
                            if (pressedChanges.isEmpty()) break

                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val multiTouch = pressedChanges.size >= 2

                            if (!pastTouchSlop) {
                                totalDragX += panChange.x
                                totalDragY += panChange.y
                                val distance = hypot(totalDragX, totalDragY)
                                if (multiTouch || zoomChange != 1f || distance > touchSlop) {
                                    pastTouchSlop = true
                                    if (multiTouch || scale > 1.05f) {
                                        isZoomingOrPanning = true
                                    } else if (totalDragY > 0f && abs(totalDragY) > abs(totalDragX)) {
                                        isDismissDragging = true
                                    }
                                }
                            }

                            if (pastTouchSlop) {
                                if (multiTouch) {
                                    isZoomingOrPanning = true
                                    isDismissDragging = false
                                }

                                if (isZoomingOrPanning) {
                                    val size = currentContainerSize
                                    val target = clampLightboxTransform(
                                        scale = scale * zoomChange,
                                        offsetX = offsetX + panChange.x,
                                        offsetY = offsetY + panChange.y,
                                        containerWidth = size.width.toFloat(),
                                        containerHeight = size.height.toFloat(),
                                    )
                                    dismissDragY = 0f
                                    scale = target.scale
                                    offsetX = target.offsetX
                                    offsetY = target.offsetY
                                    event.changes.forEach {
                                        if (it.positionChanged()) it.consume()
                                    }
                                } else if (isDismissDragging) {
                                    dismissDragY = (dismissDragY + panChange.y).coerceAtLeast(0f)
                                    event.changes.forEach {
                                        if (it.positionChanged()) it.consume()
                                    }
                                }
                            }
                        } while (event.changes.any { it.pressed })

                        if (isDismissDragging) {
                            if (dismissDragY >= dismissThresholdPx) {
                                currentOnDismiss()
                            } else {
                                animateDismissDragBack()
                            }
                        } else if (isZoomingOrPanning && scale <= 1.05f) {
                            animateTransformTo(LightboxTransform())
                        }
                    }
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val currentScale = scale * dragScaleFactor
                        scaleX = currentScale
                        scaleY = currentScale
                        translationX = offsetX
                        translationY = offsetY + dismissDragY
                    },
            ) {
                AsyncImage(
                    model = previewUrl,
                    contentDescription = if (targetHdUrl == null) contentDescription else null,
                    contentScale = ContentScale.Fit,
                    onState = { previewState = it },
                    modifier = Modifier.fillMaxSize(),
                )
                if (targetHdUrl != null) {
                    val hdRequest = remember(context, targetHdUrl) {
                        ImageRequest.Builder(context)
                            .data(targetHdUrl)
                            .crossfade(true)
                            .build()
                    }
                    AsyncImage(
                        model = hdRequest,
                        contentDescription = contentDescription,
                        contentScale = ContentScale.Fit,
                        onState = { hdState = it },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            val previewFailed = previewState is AsyncImagePainter.State.Error
            val hdLoaded = hdState is AsyncImagePainter.State.Success
            val hdFailed = hdState is AsyncImagePainter.State.Error
            val showCenterLoading = previewState is AsyncImagePainter.State.Loading && !hdLoaded
            val showHdLoading = previewState is AsyncImagePainter.State.Success &&
                targetHdUrl != null &&
                hdState is AsyncImagePainter.State.Loading
            val showError = previewFailed && (targetHdUrl == null || hdFailed)

            when {
                showCenterLoading -> {
                    CircularProgressIndicator(
                        color = Color.White,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                showError -> {
                    Text(
                        text = Strings.COVER_LOAD_FAILED,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                showHdLoading -> {
                    CircularProgressIndicator(
                        color = Color.White.copy(alpha = 0.7f),
                        strokeWidth = 2.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 24.dp)
                            .size(20.dp),
                    )
                }
            }

            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(12.dp)
                    .background(Color.Black.copy(alpha = 0.45f), CircleShape),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = Strings.CLOSE,
                    tint = Color.White,
                )
            }
        }
    }
}
