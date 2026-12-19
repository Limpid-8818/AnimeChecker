package com.animechecker.local.ui.widget

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

/** 桌面组件响应式布局模式。 */
internal enum class WidgetLayoutMode {
    STRIP,
    COMPACT_CARD,
    STANDARD_CARD,
    LIST,
}

/** 根据组件实际尺寸派生的布局参数。 */
internal data class WidgetLayoutSpec(
    val mode: WidgetLayoutMode,
    val horizontalPadding: Dp,
    val showCover: Boolean,
    val coverWidth: Dp,
    val coverHeight: Dp,
    val showAiredText: Boolean,
    val showStripNav: Boolean,
    val showHeaderTitle: Boolean,
    val isWide: Boolean,
)

/**
 * 按宽、高二维尺寸计算桌面组件布局规格，兼容不同桌面网格与缩放尺寸。
 *
 * 保持单一 [AnimeCheckerWidget] 与 [androidx.glance.appwidget.SizeMode.Exact]。
 */
internal fun widgetLayoutSpec(size: DpSize): WidgetLayoutSpec {
    val width = size.width
    val height = size.height
    val isWide = width >= 420.dp

    return when {
        height < 110.dp -> {
            val coverHeight = (height - 18.dp).coerceIn(44.dp, 64.dp)
            val coverWidth = (coverHeight * 2f / 3f).coerceIn(30.dp, 44.dp)
            WidgetLayoutSpec(
                mode = WidgetLayoutMode.STRIP,
                horizontalPadding = 12.dp,
                showCover = width >= 260.dp,
                coverWidth = coverWidth,
                coverHeight = coverHeight,
                showAiredText = false,
                showStripNav = width >= 300.dp,
                showHeaderTitle = false,
                isWide = isWide,
            )
        }

        height < 168.dp -> {
            val coverHeight = (height - 54.dp).coerceIn(64.dp, 96.dp)
            val coverWidth = (coverHeight * 2f / 3f).coerceIn(44.dp, 64.dp)
            WidgetLayoutSpec(
                mode = WidgetLayoutMode.COMPACT_CARD,
                horizontalPadding = 12.dp,
                showCover = width >= 230.dp,
                coverWidth = coverWidth,
                coverHeight = coverHeight,
                showAiredText = width >= 220.dp,
                showStripNav = false,
                showHeaderTitle = width >= 200.dp,
                isWide = isWide,
            )
        }

        height < 260.dp -> {
            val maxCoverHeight = if (isWide) 168.dp else 152.dp
            val maxCoverWidth = if (isWide) 112.dp else 102.dp
            val coverHeight = (height - 68.dp).coerceIn(100.dp, maxCoverHeight)
            val coverWidth = (coverHeight * 2f / 3f).coerceIn(66.dp, maxCoverWidth)
            WidgetLayoutSpec(
                mode = WidgetLayoutMode.STANDARD_CARD,
                horizontalPadding = 14.dp,
                showCover = width >= 240.dp,
                coverWidth = coverWidth,
                coverHeight = coverHeight,
                showAiredText = width >= 220.dp,
                showStripNav = false,
                showHeaderTitle = width >= 200.dp,
                isWide = isWide,
            )
        }

        else -> WidgetLayoutSpec(
            mode = WidgetLayoutMode.LIST,
            horizontalPadding = 14.dp,
            showCover = width >= 240.dp,
            coverWidth = if (isWide) 44.dp else 36.dp,
            coverHeight = if (isWide) 66.dp else 54.dp,
            showAiredText = width >= 260.dp,
            showStripNav = false,
            showHeaderTitle = width >= 200.dp,
            isWide = isWide,
        )
    }
}
