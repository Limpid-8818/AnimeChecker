package com.animechecker.local.ui.widget

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.components.CircleIconButton
import androidx.glance.appwidget.components.Scaffold
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.material3.ColorProviders
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.animechecker.local.AnimeCheckerApp
import com.animechecker.local.MainActivity
import com.animechecker.local.R
import com.animechecker.local.domain.AiredEps
import com.animechecker.local.ui.Strings
import com.animechecker.local.ui.theme.DarkColors
import com.animechecker.local.ui.theme.LightColors
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * 在看追番桌面组件（支持 4×1 条状、矮/标准 4×2 单卡、4×3+ 多条目列表）。
 */
class AnimeCheckerWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        // 订阅 Room 流，加载条目数据
        // distinctUntilChanged投影去重，若写入不改变组件所需数据则不触发重组。
        val repository = (context.applicationContext as AnimeCheckerApp).container.repository
        val itemsFlow = repository.tracksWithSubjects()
            .map { widgetItems(it) }
            .distinctUntilChanged()
        val initial = itemsFlow.first()
        provideContent {
            val items by itemsFlow.collectAsState(initial)
            GlanceTheme(colors = WidgetColors.providers) {
                WidgetSurface(items = items, anchor = currentState(AnchorKey))
            }
        }
    }

    /**
     * API 35+组件选择器动态预览。
     * 启动时经 [androidx.glance.appwidget.GlanceAppWidgetManager.setWidgetPreviews] 发布。
     */
    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        provideContent {
            GlanceTheme(colors = WidgetColors.providers) {
                WidgetSurface(items = previewItems(context), anchor = null, preview = true)
            }
        }
    }

    companion object {
        /** 当前条目锚点。 */
        val AnchorKey = longPreferencesKey("widget_anchor_subject_id")

        /** 预览示例。 */
        private fun previewItems(context: Context): List<WidgetItem> = listOf(
            WidgetItem(
                localId = 1,
                subjectId = 1,
                title = context.getString(R.string.widget_preview_title_a),
                coverUrl = null,
                watchedCount = 4,
                aired = 6,
                epsTotal = 12,
                airWeekday = AiredEps.today().dayOfWeek.value,
                isToday = true,
            ),
            WidgetItem(
                localId = 2,
                subjectId = 2,
                title = context.getString(R.string.widget_preview_title_b),
                coverUrl = null,
                watchedCount = 7,
                aired = 7,
                epsTotal = 24,
                airWeekday = 6,
                isToday = false,
            ),
        )
    }
}

/** 组件配色，包含深浅两种配色。 */
private object WidgetColors {
    val providers = ColorProviders(light = LightColors, dark = DarkColors)
}

/** clickable禁用波纹效果。 */
private const val NoRipple = -1

/** 列表模式最多渲染条目数，控制 RemoteViews 体积。 */
private const val MAX_LIST_ITEMS = 12

/**
 * 组件根容器。
 *
 * @param anchor 当前条目锚点（subjectId），由调用方经 [currentState] 读取后传入，预览传 null。
 */
@Composable
private fun WidgetSurface(items: List<WidgetItem>, anchor: Long?, preview: Boolean = false) {
    val context = LocalContext.current
    val spec = widgetLayoutSpec(LocalSize.current)
    val current = items.getOrNull(anchorIndex(items, anchor))
    val isListMode = spec.mode == WidgetLayoutMode.LIST

    // 单卡模式仅加载当前封面；列表模式并发加载缩略图
    val loadedCover by produceState(
        initialValue = if (isListMode || current?.coverUrl == null) CoverState.Failed else CoverState.Loading,
        key1 = current?.coverUrl,
        key2 = isListMode,
    ) {
        if (isListMode) {
            value = CoverState.Failed
            return@produceState
        }
        value = when (val bitmap = loadWidgetCover(context, current?.coverUrl)) {
            null -> CoverState.Failed
            else -> CoverState.Ready(bitmap)
        }
    }
    val cover = if (preview) CoverState.Loading else loadedCover

    val listCoverUrls = if (isListMode && !preview) {
        items.take(MAX_LIST_ITEMS).map { it.coverUrl }
    } else {
        emptyList()
    }
    val listCovers by produceState(
        initialValue = emptyMap(),
        key1 = listCoverUrls,
        key2 = preview,
    ) {
        value = if (listCoverUrls.isEmpty()) emptyMap() else loadWidgetCovers(context, listCoverUrls)
    }

    Scaffold(
        titleBar = if (spec.mode == WidgetLayoutMode.STRIP) {
            null
        } else {
            { WidgetHeader(spec = spec, itemCount = items.size) }
        },
        backgroundColor = GlanceTheme.colors.surface,
        horizontalPadding = spec.horizontalPadding,
        modifier = GlanceModifier.clickable(openAppAction(context, null), rippleOverride = NoRipple),
    ) {
        when {
            items.isEmpty() -> EmptyState(spec = spec)

            spec.mode == WidgetLayoutMode.STRIP -> Box(
                modifier = GlanceModifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                StripCard(
                    item = current!!,
                    cover = cover,
                    spec = spec,
                    itemCount = items.size,
                )
            }

            spec.mode == WidgetLayoutMode.LIST -> WidgetList(
                items = items.take(MAX_LIST_ITEMS),
                covers = listCovers,
                spec = spec,
                preview = preview,
            )

            else -> Box(
                modifier = GlanceModifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                ItemCard(
                    item = current!!,
                    cover = cover,
                    spec = spec,
                )
            }
        }
    }
}

/**
 * 标头：应用图标 + 标题 + 循环切换箭头（列表模式改为总数角标）。
 * Glance Scaffold 仅对 content 应用 horizontalPadding，titleBar 需设置左右边距以避免贴边或被圆角裁切。
 */
@Composable
private fun WidgetHeader(spec: WidgetLayoutSpec, itemCount: Int) {
    val compact = spec.mode == WidgetLayoutMode.COMPACT_CARD
    val isList = spec.mode == WidgetLayoutMode.LIST
    val iconSize = if (compact) 20.dp else 22.dp
    val titleSize = if (compact) 13.sp else 14.sp
    val navButtonSize = 48.dp
    val showNav = !isList && itemCount > 1
    val endPadding = if (showNav) 4.dp else spec.horizontalPadding

    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .padding(
                start = spec.horizontalPadding,
                end = endPadding,
                top = if (compact) 6.dp else 10.dp,
                bottom = if (isList) 8.dp else 2.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            provider = ImageProvider(R.mipmap.ic_launcher),
            contentDescription = null,
            modifier = GlanceModifier
                .size(iconSize)
                .cornerRadius(6.dp),
        )
        if (spec.showHeaderTitle) {
            Spacer(GlanceModifier.width(8.dp))
            Text(
                text = Strings.WIDGET_TITLE,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = titleSize,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
        }
        Spacer(GlanceModifier.defaultWeight())
        when {
            spec.mode == WidgetLayoutMode.LIST && itemCount > 0 -> {
                Box(
                    modifier = GlanceModifier
                        .background(GlanceTheme.colors.surfaceVariant)
                        .cornerRadius(999.dp)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "$itemCount",
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurfaceVariant,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        maxLines = 1,
                    )
                }
            }

            spec.mode != WidgetLayoutMode.LIST && itemCount > 1 -> {
                CircleIconButton(
                    imageProvider = ImageProvider(R.drawable.ic_widget_chevron_left),
                    contentDescription = Strings.WIDGET_PREV,
                    contentColor = GlanceTheme.colors.primary,
                    backgroundColor = null,
                    onClick = actionRunCallback<WidgetPrevAction>(),
                    modifier = GlanceModifier.size(navButtonSize),
                )
                CircleIconButton(
                    imageProvider = ImageProvider(R.drawable.ic_widget_chevron_right),
                    contentDescription = Strings.WIDGET_NEXT,
                    contentColor = GlanceTheme.colors.primary,
                    backgroundColor = null,
                    onClick = actionRunCallback<WidgetNextAction>(),
                    modifier = GlanceModifier.size(navButtonSize),
                )
            }
        }
    }
}

/**
 * 极简条状模式（4×1 等矮尺寸）。
 */
@Composable
private fun StripCard(
    item: WidgetItem,
    cover: CoverState,
    spec: WidgetLayoutSpec,
    itemCount: Int,
) {
    val total = item.epsTotal ?: item.aired?.takeIf { it > 0 }
    val denominator = (total ?: item.watchedCount).coerceAtLeast(1).toFloat()
    val progress = (item.watchedCount / denominator).coerceIn(0f, 1f)

    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .clickable(openAppAction(LocalContext.current, subjectId = item.subjectId)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (spec.showCover) {
            CoverThumbnail(
                cover = cover,
                width = spec.coverWidth,
                height = spec.coverHeight,
                radius = 6.dp,
                spacingEnd = 10.dp,
            )
        }
        Column(modifier = GlanceModifier.defaultWeight()) {
            Text(
                text = item.title ?: Strings.WIDGET_TITLE_MISSING,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
            Spacer(GlanceModifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = GlanceModifier.fillMaxWidth(),
            ) {
                Text(
                    text = "${item.watchedCount}/${total ?: "?"}",
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
                Spacer(GlanceModifier.width(8.dp))
                LinearProgressIndicator(
                    progress = progress,
                    modifier = GlanceModifier.defaultWeight().height(3.dp),
                    color = GlanceTheme.colors.primary,
                    backgroundColor = GlanceTheme.colors.outline,
                )
            }
        }
        if (spec.showStripNav && itemCount > 1) {
            Spacer(GlanceModifier.width(2.dp))
            CircleIconButton(
                imageProvider = ImageProvider(R.drawable.ic_widget_chevron_left),
                contentDescription = Strings.WIDGET_PREV,
                contentColor = GlanceTheme.colors.primary,
                backgroundColor = null,
                onClick = actionRunCallback<WidgetPrevAction>(),
                modifier = GlanceModifier.size(48.dp),
            )
            CircleIconButton(
                imageProvider = ImageProvider(R.drawable.ic_widget_chevron_right),
                contentDescription = Strings.WIDGET_NEXT,
                contentColor = GlanceTheme.colors.primary,
                backgroundColor = null,
                onClick = actionRunCallback<WidgetNextAction>(),
                modifier = GlanceModifier.size(48.dp),
            )
        }
        Spacer(GlanceModifier.width(4.dp))
        ActionSlot(
            item = item,
            buttonSize = 48.dp,
            caughtUpFontSize = 11.sp,
        )
    }
}

/**
 * 追番条目卡片（紧凑 / 标准单卡模式）。
 * 文字列不绑定封面高度，避免矮屏或大字体下进度条与状态行被裁切。
 */
@Composable
private fun ItemCard(item: WidgetItem, cover: CoverState, spec: WidgetLayoutSpec) {
    val compact = spec.mode == WidgetLayoutMode.COMPACT_CARD
    val total = item.epsTotal ?: item.aired?.takeIf { it > 0 }
    val denominator = (total ?: item.watchedCount).coerceAtLeast(1).toFloat()
    val progress = (item.watchedCount / denominator).coerceIn(0f, 1f)
    val coverGap = when {
        compact -> 10.dp
        spec.isWide -> 16.dp
        else -> 12.dp
    }
    val actionGap = when {
        compact -> 8.dp
        spec.isWide -> 16.dp
        else -> 12.dp
    }

    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .clickable(openAppAction(LocalContext.current, subjectId = item.subjectId)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (spec.showCover) {
            CoverThumbnail(
                cover = cover,
                width = spec.coverWidth,
                height = spec.coverHeight,
                radius = if (compact) 8.dp else 10.dp,
                spacingEnd = coverGap,
            )
        }
        // 文字列自然包裹高度并在 Row 内垂直居中，避免小高度或大字体截断内容
        Column(modifier = GlanceModifier.defaultWeight()) {
            Text(
                text = item.title ?: Strings.WIDGET_TITLE_MISSING,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = if (compact) 14.sp else 16.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = if (compact) 1 else 2,
            )
            Spacer(GlanceModifier.height(if (compact) 2.dp else 6.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = "${item.watchedCount}",
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = if (compact) 20.sp else 26.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
                Text(
                    text = " / ${total ?: "?"}",
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = if (compact) 12.sp else 14.sp,
                    ),
                    modifier = GlanceModifier.padding(bottom = if (compact) 2.dp else 4.dp),
                    maxLines = 1,
                )
            }
            Spacer(GlanceModifier.height(if (compact) 2.dp else 4.dp))
            LinearProgressIndicator(
                progress = progress,
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .height(if (compact) 3.dp else 4.dp),
                color = GlanceTheme.colors.primary,
                backgroundColor = GlanceTheme.colors.outline,
            )
            Spacer(GlanceModifier.height(if (compact) 3.dp else 4.dp))
            StatusRow(
                item = item,
                fontSize = if (compact) 11.sp else 12.sp,
                showAiredText = spec.showAiredText,
            )
        }
        Spacer(GlanceModifier.width(actionGap))
        ActionSlot(
            item = item,
            buttonSize = 48.dp,
            caughtUpFontSize = if (compact) 11.sp else 12.sp,
        )
    }
}

/**
 * 列表模式（4×3 / 4×4 等高尺寸）。
 */
@Composable
private fun WidgetList(
    items: List<WidgetItem>,
    covers: Map<String, Bitmap>,
    spec: WidgetLayoutSpec,
    preview: Boolean,
) {
    LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
        items(items, itemId = { it.localId }) { item ->
            val bitmap = item.coverUrl?.let { covers[it] }
            val coverState = when {
                bitmap != null -> CoverState.Ready(bitmap)
                preview -> CoverState.Loading
                item.coverUrl != null -> CoverState.Loading
                else -> CoverState.Failed
            }
            ListItemRow(
                item = item,
                cover = coverState,
                spec = spec,
            )
        }
    }
}

@Composable
private fun ListItemRow(
    item: WidgetItem,
    cover: CoverState,
    spec: WidgetLayoutSpec,
) {
    val total = item.epsTotal ?: item.aired?.takeIf { it > 0 }
    val denominator = (total ?: item.watchedCount).coerceAtLeast(1).toFloat()
    val progress = (item.watchedCount / denominator).coerceIn(0f, 1f)

    Column(
        modifier = GlanceModifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
    ) {
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .background(GlanceTheme.colors.surfaceVariant)
                .cornerRadius(12.dp)
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .clickable(openAppAction(LocalContext.current, subjectId = item.subjectId)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (spec.showCover) {
                CoverThumbnail(
                    cover = cover,
                    width = spec.coverWidth,
                    height = spec.coverHeight,
                    radius = 6.dp,
                    spacingEnd = 10.dp,
                    placeholderColor = GlanceTheme.colors.outline,
                )
            }
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    text = item.title ?: Strings.WIDGET_TITLE_MISSING,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 1,
                )
                Spacer(GlanceModifier.height(3.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = GlanceModifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "${item.watchedCount}/${total ?: "?"}",
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurfaceVariant,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        maxLines = 1,
                    )
                    Spacer(GlanceModifier.width(6.dp))
                    LinearProgressIndicator(
                        progress = progress,
                        modifier = GlanceModifier.defaultWeight().height(3.dp),
                        color = GlanceTheme.colors.primary,
                        backgroundColor = GlanceTheme.colors.outline,
                    )
                }
                Spacer(GlanceModifier.height(3.dp))
                StatusRow(
                    item = item,
                    fontSize = 11.sp,
                    showAiredText = spec.showAiredText,
                )
            }
            Spacer(GlanceModifier.width(8.dp))
            ActionSlot(
                item = item,
                buttonSize = 48.dp,
                caughtUpFontSize = 11.sp,
            )
        }
    }
}

/** 空状态：提供清晰文案与可直接进入应用的行动按钮。 */
@Composable
private fun EmptyState(spec: WidgetLayoutSpec) {
    val context = LocalContext.current
    if (spec.mode == WidgetLayoutMode.STRIP) {
        Row(
            modifier = GlanceModifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = Strings.WIDGET_EMPTY,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 13.sp,
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            Spacer(GlanceModifier.width(8.dp))
            Box(
                modifier = GlanceModifier
                    .height(48.dp)
                    .background(GlanceTheme.colors.primaryContainer)
                    .cornerRadius(999.dp)
                    .padding(horizontal = 14.dp)
                    .clickable(openAppAction(context, null)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = Strings.EMPTY_LIST_ACTION,
                    style = TextStyle(
                        color = GlanceTheme.colors.onPrimaryContainer,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 1,
                )
            }
        }
    } else {
        Column(
            modifier = GlanceModifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = Strings.WIDGET_EMPTY,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
            if (spec.mode != WidgetLayoutMode.COMPACT_CARD) {
                Spacer(GlanceModifier.height(4.dp))
                Text(
                    text = Strings.EMPTY_LIST_HINT,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = 12.sp,
                    ),
                    maxLines = 1,
                )
            }
            Spacer(GlanceModifier.height(8.dp))
            Box(
                modifier = GlanceModifier
                    .height(48.dp)
                    .background(GlanceTheme.colors.primaryContainer)
                    .cornerRadius(999.dp)
                    .padding(horizontal = 16.dp)
                    .clickable(openAppAction(context, null)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = Strings.EMPTY_LIST_ACTION,
                    style = TextStyle(
                        color = GlanceTheme.colors.onPrimaryContainer,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

/** 封面缩略图：加载中展示占位色块，失败则隐藏回退纯文字。 */
@Composable
private fun CoverThumbnail(
    cover: CoverState,
    width: androidx.compose.ui.unit.Dp,
    height: androidx.compose.ui.unit.Dp,
    radius: androidx.compose.ui.unit.Dp,
    spacingEnd: androidx.compose.ui.unit.Dp,
    placeholderColor: ColorProvider = GlanceTheme.colors.surfaceVariant,
) {
    when (cover) {
        CoverState.Failed -> Unit
        CoverState.Loading -> {
            Box(
                modifier = GlanceModifier
                    .size(width = width, height = height)
                    .background(placeholderColor)
                    .cornerRadius(radius),
            ) {}
            Spacer(GlanceModifier.width(spacingEnd))
        }

        is CoverState.Ready -> {
            Image(
                provider = ImageProvider(cover.bitmap),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = GlanceModifier
                    .size(width = width, height = height)
                    .cornerRadius(radius),
            )
            Spacer(GlanceModifier.width(spacingEnd))
        }
    }
}

/** 状态行：星期 pill（今日高亮）+ 可选已更新话数。 */
@SuppressLint("RestrictedApi") // ColorProvider 误报
@Composable
private fun StatusRow(
    item: WidgetItem,
    fontSize: androidx.compose.ui.unit.TextUnit,
    showAiredText: Boolean,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = GlanceModifier.fillMaxWidth(),
    ) {
        val today = item.isToday
        Text(
            text = item.airWeekday?.let { Strings.weekdayName(it) }
                ?: Strings.NO_AIR_WEEKDAY,
            style = TextStyle(
                color = if (today) GlanceTheme.colors.onPrimaryContainer else GlanceTheme.colors.onSurfaceVariant,
                fontSize = fontSize,
                fontWeight = if (today) FontWeight.Medium else FontWeight.Normal,
            ),
            maxLines = 1,
            modifier = GlanceModifier
                .background(
                    if (today) GlanceTheme.colors.primaryContainer else ColorProvider(Color.Transparent),
                )
                .cornerRadius(8.dp)
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
        val airedText = when (item.aired) {
            null -> null
            0 -> Strings.NOT_AIRED
            else -> Strings.AIRED_COUNT.format(item.aired)
        }
        if (showAiredText && airedText != null) {
            Text(
                text = "·",
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = fontSize,
                ),
                maxLines = 1,
                modifier = GlanceModifier.padding(horizontal = 2.dp),
            )
            Text(
                text = airedText,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = fontSize,
                ),
                maxLines = 1,
                modifier = GlanceModifier.padding(start = 2.dp),
            )
        }
    }
}

/** 右侧操作区：追平显示文字，否则展示 +1 圆形按钮。 */
@Composable
private fun ActionSlot(
    item: WidgetItem,
    buttonSize: androidx.compose.ui.unit.Dp,
    caughtUpFontSize: androidx.compose.ui.unit.TextUnit,
) {
    if (caughtUp(item.watchedCount, item.aired, item.epsTotal)) {
        Text(
            text = Strings.WIDGET_CAUGHT_UP,
            style = TextStyle(
                color = GlanceTheme.colors.onSurfaceVariant,
                fontSize = caughtUpFontSize,
            ),
            maxLines = 1,
        )
    } else {
        CircleIconButton(
            imageProvider = ImageProvider(R.drawable.ic_widget_add),
            contentDescription = Strings.BTN_PLUS_ONE,
            contentColor = GlanceTheme.colors.onPrimary,
            backgroundColor = GlanceTheme.colors.primary,
            onClick = actionRunCallback<IncrementAction>(
                actionParametersOf(IncrementAction.LocalIdKey to item.localId),
            ),
            modifier = GlanceModifier.size(buttonSize),
        )
    }
}

/** 循环切换：查询列表定位锚点，获取切换后的列表索引后写回状态并触发重组。 */
private suspend fun shift(context: Context, glanceId: GlanceId, delta: Int) {
    val repository = (context.applicationContext as AnimeCheckerApp).container.repository
    val items = widgetItems(repository.tracksWithSubjects().first())
    if (items.size < 2) {
        // 空清单或单条目时进行一次强制刷新
        AnimeCheckerWidget().update(context, glanceId)
        return
    }
    val prefs = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
    val current = anchorIndex(items, prefs[AnimeCheckerWidget.AnchorKey])
    val next = items[stepIndex(current, items.size, delta)]
    updateAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId) { prefs ->
        prefs.toMutablePreferences().apply {
            this[AnimeCheckerWidget.AnchorKey] = next.subjectId
        }
    }
    AnimeCheckerWidget().update(context, glanceId)
}

/** 标头动作：切到上一个条目（循环）。 */
class WidgetPrevAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        shift(context, glanceId, -1)
    }
}

/** 标头动作：切到下一个条目（循环）。 */
class WidgetNextAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        shift(context, glanceId, +1)
    }
}

/** 卡片动作：+1 记录一集。 */
class IncrementAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val localId = parameters[LocalIdKey] ?: return
        val repository = (context.applicationContext as AnimeCheckerApp).container.repository
        repository.increment(localId)
    }

    companion object {
        val LocalIdKey = ActionParameters.Key<Long>("localId")
    }
}

/** 打开应用，携带条目 id 直接跳转到详情页。 */
private fun openAppAction(context: Context, subjectId: Long?): Action {
    val intent = Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (subjectId != null) {
        intent.putExtra(MainActivity.EXTRA_SUBJECT_ID, subjectId)
    }
    return actionStartActivity(intent)
}
