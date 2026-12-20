package com.b5g.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.b5g.data.AnalyticsBucket
import com.b5g.data.StatusBreakdown
import com.b5g.ui.theme.*
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

private val ChartDashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
private val ChartGridFracs = listOf(0f, 0.5f, 1f)

data class DonutSlice(
  val label: String,
  val value: Double,
  val color: Color,
  val subtitle: String = ""
)

fun formatCompactKsh(amount: Double): String {
  val absVal = abs(amount)
  val sign = if (amount < -0.005) "-" else ""
  return when {
    absVal >= 1_000_000.0 -> "${sign}${String.format(Locale.US, "%.1fM", absVal / 1_000_000.0)}"
    absVal >= 10_000.0 -> "${sign}${String.format(Locale.US, "%.1fk", absVal / 1_000.0)}"
    absVal >= 1_000.0 -> "${sign}${String.format(Locale.US, "%,.0f", absVal)}"
    absVal % 1.0 == 0.0 -> "${sign}${String.format(Locale.US, "%.0f", absVal)}"
    else -> "${sign}${String.format(Locale.US, "%.2f", absVal)}"
  }
}

fun formatKsh(amount: Double, showSign: Boolean = false): String {
  val absVal = abs(amount)
  val sign = when {
    amount < -0.005 -> "-"
    showSign && amount > 0.005 -> "+"
    else -> ""
  }
  return "${sign}Ksh ${String.format(Locale.US, "%,.2f", absVal)}"
}

@Composable
fun AnalyticsDonutChart(
  slices: List<DonutSlice>,
  centerTitle: String,
  centerValue: String,
  emptyMessage: String,
  modifier: Modifier = Modifier,
  chartSize: Dp = 152.dp
) {
  val positiveSlices = remember(slices) { slices.filter { it.value > 0.0 } }
  val positiveIndexByLabel = remember(positiveSlices) {
    HashMap<String, Int>(positiveSlices.size).apply {
      positiveSlices.forEachIndexed { idx, slice -> put(slice.label, idx) }
    }
  }
  val total = remember(positiveSlices) { positiveSlices.sumOf { it.value } }
  var selectedIndex by remember(positiveSlices) { mutableStateOf<Int?>(null) }

  val animProgress by animateFloatAsState(
    targetValue = 1f,
    animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
    label = "donutSweep"
  )

  val activeSlice = selectedIndex?.let { positiveSlices.getOrNull(it) }

  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .padding(vertical = 4.dp),
      contentAlignment = Alignment.Center
    ) {
      if (positiveSlices.isEmpty() || total <= 0.0) {
        Box(
          modifier = Modifier.size(chartSize),
          contentAlignment = Alignment.Center
        ) {
          Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 18.dp.toPx()
            drawArc(
              color = BorderColor.copy(alpha = 0.5f),
              startAngle = 0f,
              sweepAngle = 360f,
              useCenter = false,
              topLeft = Offset(strokePx / 2f, strokePx / 2f),
              size = Size(size.width - strokePx, size.height - strokePx),
              style = Stroke(width = strokePx)
            )
          }
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
              text = "Ksh 0",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = TextSecondary
            )
            Text(
              text = "No data",
              style = MaterialTheme.typography.labelSmall,
              color = TextSecondary.copy(alpha = 0.8f)
            )
          }
        }
      } else {
        Box(
          modifier = Modifier.size(chartSize),
          contentAlignment = Alignment.Center
        ) {
          Canvas(
            modifier = Modifier
              .fillMaxSize()
              .pointerInput(positiveSlices, total) {
                detectTapGestures { offset ->
                  val center = Offset(size.width / 2f, size.height / 2f)
                  val dx = offset.x - center.x
                  val dy = offset.y - center.y
                  val dist = hypot(dx, dy)
                  val outerRadius = minOf(size.width, size.height) / 2f
                  if (dist < outerRadius * 0.35f || dist > outerRadius * 1.05f) {
                    selectedIndex = null
                    return@detectTapGestures
                  }
                  var angleDeg = (atan2(dy.toDouble(), dx.toDouble()) * 180.0 / PI).toFloat() + 90f
                  if (angleDeg < 0f) angleDeg += 360f
                  var running = 0f
                  val hit = positiveSlices.indexOfFirst { slice ->
                    val sweep = ((slice.value / total) * 360.0).toFloat()
                    val inside = angleDeg >= running && angleDeg < running + sweep
                    running += sweep
                    inside
                  }
                  selectedIndex = if (hit >= 0 && selectedIndex != hit) hit else null
                }
              }
          ) {
            val baseStroke = 18.dp.toPx()
            val activeExtra = 5.dp.toPx()
            val gapDeg = if (positiveSlices.size > 1) 3.2f else 0f
            var startDeg = -90f

            val inset = baseStroke / 2f + activeExtra
            val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)

            // Subtle track
            drawArc(
              color = BorderColor.copy(alpha = 0.28f),
              startAngle = 0f,
              sweepAngle = 360f,
              useCenter = false,
              topLeft = Offset(inset, inset),
              size = arcSize,
              style = Stroke(width = baseStroke)
            )

            positiveSlices.forEachIndexed { idx, slice ->
              val rawSweep = ((slice.value / total) * 360.0).toFloat()
              val drawSweep = (rawSweep - gapDeg).coerceAtLeast(1.5f) * animProgress
              val isSelected = selectedIndex == idx
              val dimmed = selectedIndex != null && !isSelected
              val strokeWidth = if (isSelected) baseStroke + activeExtra else baseStroke
              drawArc(
                color = if (dimmed) slice.color.copy(alpha = 0.32f) else slice.color,
                startAngle = startDeg + gapDeg / 2f,
                sweepAngle = drawSweep,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
              )
              startDeg += rawSweep
            }
          }

          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 24.dp)
          ) {
            Text(
              text = activeSlice?.label ?: centerTitle,
              style = MaterialTheme.typography.labelSmall,
              color = TextSecondary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              textAlign = TextAlign.Center
            )
            Text(
              text = if (activeSlice != null) "Ksh ${formatCompactKsh(activeSlice.value)}" else centerValue,
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = activeSlice?.color ?: TextPrimary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            if (activeSlice != null && total > 0.0) {
              val pct = (activeSlice.value / total) * 100.0
              Text(
                text = String.format(Locale.US, "%.1f%%", pct),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = TextSecondary
              )
            }
          }
        }
      }
    }

    if (positiveSlices.isEmpty()) {
      Text(
        text = emptyMessage,
        style = MaterialTheme.typography.bodySmall,
        color = TextSecondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
      )
    } else {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        slices.forEach { slice ->
          val posIdx = positiveIndexByLabel[slice.label] ?: -1
          val isSelected = posIdx >= 0 && selectedIndex == posIdx
          val pct = if (total > 0.0 && slice.value > 0.0) (slice.value / total) * 100.0 else 0.0
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .background(if (isSelected) slice.color.copy(alpha = 0.14f) else Color.Transparent)
              .clickable(enabled = slice.value > 0.0) {
                if (posIdx >= 0) {
                  selectedIndex = if (selectedIndex == posIdx) null else posIdx
                }
              }
              .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.weight(1f)
            ) {
              Box(
                modifier = Modifier
                  .size(10.dp)
                  .clip(CircleShape)
                  .background(slice.color)
              )
              Column {
                Text(
                  text = slice.label,
                  style = MaterialTheme.typography.bodySmall,
                  fontWeight = FontWeight.SemiBold,
                  color = TextPrimary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                if (slice.subtitle.isNotBlank()) {
                  Text(
                    text = slice.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                  )
                }
              }
            }
            Column(horizontalAlignment = Alignment.End) {
              Text(
                text = formatKsh(slice.value),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = TextPrimary
              )
              Text(
                text = String.format(Locale.US, "%.1f%%", pct),
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = slice.color
              )
            }
          }
        }
      }
    }
  }
}

@Composable
fun GroupedComparisonBarChart(
  buckets: List<AnalyticsBucket>,
  modifier: Modifier = Modifier
) {
  var selectedIdx by remember(buckets) { mutableStateOf<Int?>(null) }
  val maxVal = remember(buckets) {
    max(
      10.0,
      buckets.maxOfOrNull { maxOf(it.moneyReceived, it.effectiveCreditCost, it.commissionEarned) } ?: 0.0
    )
  }
  val hasAnyData = remember(buckets) {
    buckets.any { it.moneyReceived > 0.0 || it.effectiveCreditCost > 0.0 || it.commissionEarned > 0.0 }
  }
  val animProgress by animateFloatAsState(
    targetValue = 1f,
    animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing),
    label = "barGrowth"
  )

  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    // Legend
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(14.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      ChartLegendDot(color = PrimaryGreen, label = "Money Received")
      ChartLegendDot(color = StatusOrange, label = "Credit Used")
      ChartLegendDot(color = AccentTeal, label = "Commission")
    }

    if (!hasAnyData) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(160.dp)
          .clip(RoundedCornerShape(12.dp))
          .background(DarkSurfaceVariant.copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center
      ) {
        Text(
          text = "No revenue or credit activity in this timeframe yet.",
          style = MaterialTheme.typography.bodySmall,
          color = TextSecondary,
          textAlign = TextAlign.Center,
          modifier = Modifier.padding(horizontal = 24.dp)
        )
      }
      return@Column
    }

    // Selected bucket tooltip banner
    AnimatedVisibility(visible = selectedIdx != null && buckets.getOrNull(selectedIdx!!) != null) {
      val b = buckets.getOrNull(selectedIdx ?: -1)
      if (b != null) {
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = DarkSurfaceVariant,
          modifier = Modifier.fillMaxWidth()
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Column {
              Text(
                text = "${b.label} (${b.orderCount} orders)",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = TextPrimary
              )
              Text(
                text = "Recv ${formatKsh(b.moneyReceived)} • Cost ${formatKsh(b.effectiveCreditCost)}",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
              )
            }
            Column(horizontalAlignment = Alignment.End) {
              Text(
                text = "Comm ${formatKsh(b.commissionEarned)}",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = AccentTeal
              )
              Text(
                text = "Net ${formatKsh(b.netProfit, showSign = true)}",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = when {
                  b.netProfit > 0.01 -> PrimaryGreen
                  b.netProfit < -0.01 -> StatusRed
                  else -> StatusAmber
                }
              )
            }
          }
        }
      }
    }

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .height(175.dp)
    ) {
      // Y-axis
      Column(
        modifier = Modifier
          .width(44.dp)
          .fillMaxHeight()
          .padding(bottom = 22.dp, top = 4.dp),
        verticalArrangement = Arrangement.SpaceBetween
      ) {
        Text(text = formatCompactKsh(maxVal), fontSize = 9.sp, color = TextSecondary, maxLines = 1)
        Text(text = formatCompactKsh(maxVal / 2.0), fontSize = 9.sp, color = TextSecondary, maxLines = 1)
        Text(text = "0", fontSize = 9.sp, color = TextSecondary)
      }

      Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
        Canvas(
          modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .pointerInput(buckets) {
              detectTapGestures { offset ->
                if (buckets.isEmpty()) return@detectTapGestures
                val groupWidth = size.width / buckets.size.toFloat()
                val idx = (offset.x / groupWidth).toInt().coerceIn(0, buckets.lastIndex)
                selectedIdx = if (selectedIdx == idx) null else idx
              }
            }
        ) {
          val w = size.width
          val h = size.height
          if (w <= 0f || h <= 0f || buckets.isEmpty()) return@Canvas

          ChartGridFracs.forEach { frac ->
            val y = h * frac
            drawLine(
              color = BorderColor.copy(alpha = 0.55f),
              start = Offset(0f, y),
              end = Offset(w, y),
              strokeWidth = 1.dp.toPx(),
              pathEffect = if (frac < 1f) ChartDashEffect else null
            )
          }

          val groupW = w / buckets.size.toFloat()
          val innerPad = (groupW * 0.14f).coerceAtLeast(3.dp.toPx())
          val usableW = (groupW - innerPad * 2f).coerceAtLeast(6.dp.toPx())
          val gap = 2.dp.toPx()
          val barW = ((usableW - gap * 2f) / 3f).coerceAtLeast(2.dp.toPx())
          val corner = CornerRadius(3.dp.toPx(), 3.dp.toPx())

          buckets.forEachIndexed { idx, bucket ->
            val gx = idx * groupW
            if (selectedIdx == idx) {
              drawRoundRect(
                color = PrimaryGreen.copy(alpha = 0.10f),
                topLeft = Offset(gx + 2.dp.toPx(), 0f),
                size = Size(groupW - 4.dp.toPx(), h),
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
              )
            }

            val startX = gx + (groupW - (barW * 3f + gap * 2f)) / 2f
            val values = listOf(
              bucket.moneyReceived to PrimaryGreen,
              bucket.effectiveCreditCost to StatusOrange,
              bucket.commissionEarned to AccentTeal
            )

            values.forEachIndexed { barIdx, (value, color) ->
              val ratio = (value / maxVal).toFloat().coerceIn(0f, 1f) * animProgress
              val barH = if (value > 0.0) max(3.dp.toPx(), ratio * (h - 6.dp.toPx())) else 0f
              if (barH > 0f) {
                val bx = startX + barIdx * (barW + gap)
                drawRoundRect(
                  color = color,
                  topLeft = Offset(bx, h - barH),
                  size = Size(barW, barH),
                  cornerRadius = corner
                )
              }
            }
          }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
          buckets.forEachIndexed { idx, b ->
            Text(
              text = b.label,
              fontSize = 10.sp,
              fontWeight = if (selectedIdx == idx) FontWeight.Bold else FontWeight.Normal,
              color = if (selectedIdx == idx) TextPrimary else TextSecondary,
              textAlign = TextAlign.Center,
              maxLines = 1,
              modifier = Modifier.weight(1f)
            )
          }
        }
      }
    }

    Text(
      text = "Tap any bar group to inspect exact values and profit",
      style = MaterialTheme.typography.labelSmall,
      fontSize = 10.sp,
      color = TextSecondary.copy(alpha = 0.8f),
      textAlign = TextAlign.Center,
      modifier = Modifier.fillMaxWidth()
    )
  }
}

@Composable
fun AnalyticsLineTrendChart(
  labels: List<String>,
  primarySeries: List<Double>,
  primaryColor: Color,
  primaryLabel: String,
  secondarySeries: List<Double>? = null,
  secondaryColor: Color = StatusOrange,
  secondaryLabel: String? = null,
  allowNegative: Boolean = false,
  modifier: Modifier = Modifier
) {
  var selectedIdx by remember(labels, primarySeries) { mutableStateOf<Int?>(null) }
  val allValues = remember(primarySeries, secondarySeries) {
    primarySeries + (secondarySeries ?: emptyList())
  }
  val hasData = remember(allValues) { allValues.any { abs(it) > 0.001 } }

  val minVal = remember(allValues, allowNegative) {
    if (!allowNegative) 0.0 else minOf(0.0, allValues.minOrNull() ?: 0.0)
  }
  val maxVal = remember(allValues, minVal) {
    val rawMax = allValues.maxOrNull() ?: 0.0
    if (rawMax <= minVal) minVal + 10.0 else rawMax * 1.1
  }
  val span = (maxVal - minVal).coerceAtLeast(1.0)

  val animProgress by animateFloatAsState(
    targetValue = 1f,
    animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
    label = "lineDraw"
  )
  val reusableLinePath = remember { Path() }
  val reusableFillPath = remember { Path() }
  val maxLabel = remember(maxVal) { formatCompactKsh(maxVal) }
  val midLabel = remember(maxVal, minVal) { formatCompactKsh((maxVal + minVal) / 2.0) }
  val minLabel = remember(minVal) { formatCompactKsh(minVal) }

  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    if (secondarySeries != null && secondaryLabel != null) {
      Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        ChartLegendDot(color = primaryColor, label = primaryLabel)
        ChartLegendDot(color = secondaryColor, label = secondaryLabel)
      }
    }

    AnimatedVisibility(visible = selectedIdx != null && labels.getOrNull(selectedIdx!!) != null) {
      val idx = selectedIdx ?: -1
      val lbl = labels.getOrNull(idx)
      val pVal = primarySeries.getOrNull(idx)
      val sVal = secondarySeries?.getOrNull(idx)
      if (lbl != null && pVal != null) {
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = DarkSurfaceVariant,
          modifier = Modifier.fillMaxWidth()
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = lbl,
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = TextPrimary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
              Text(
                text = "$primaryLabel: ${formatKsh(pVal, showSign = allowNegative)}",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = primaryColor
              )
              if (sVal != null && secondaryLabel != null) {
                Text(
                  text = "$secondaryLabel: ${formatKsh(sVal)}",
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Bold,
                  color = secondaryColor
                )
              }
            }
          }
        }
      }
    }

    if (!hasData) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(155.dp)
          .clip(RoundedCornerShape(12.dp))
          .background(DarkSurfaceVariant.copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center
      ) {
        Text(
          text = "No trend data recorded for this period yet.",
          style = MaterialTheme.typography.bodySmall,
          color = TextSecondary
        )
      }
      return@Column
    }

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .height(165.dp)
    ) {
      Column(
        modifier = Modifier
          .width(44.dp)
          .fillMaxHeight()
          .padding(bottom = 22.dp, top = 4.dp),
        verticalArrangement = Arrangement.SpaceBetween
      ) {
        Text(text = maxLabel, fontSize = 9.sp, color = TextSecondary, maxLines = 1)
        Text(text = midLabel, fontSize = 9.sp, color = TextSecondary, maxLines = 1)
        Text(text = minLabel, fontSize = 9.sp, color = TextSecondary, maxLines = 1)
      }

      Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
        Canvas(
          modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .padding(end = 6.dp, top = 6.dp, bottom = 4.dp)
            .pointerInput(labels) {
              detectTapGestures { offset ->
                if (labels.isEmpty()) return@detectTapGestures
                val step = if (labels.size > 1) size.width / (labels.size - 1).toFloat() else size.width.toFloat()
                val idx = ((offset.x + step / 2f) / step).toInt().coerceIn(0, labels.lastIndex)
                selectedIdx = if (selectedIdx == idx) null else idx
              }
            }
        ) {
          val w = size.width
          val h = size.height
          if (w <= 0f || h <= 0f || primarySeries.isEmpty()) return@Canvas

          ChartGridFracs.forEach { frac ->
            val y = h * frac
            drawLine(
              color = BorderColor.copy(alpha = 0.5f),
              start = Offset(0f, y),
              end = Offset(w, y),
              strokeWidth = 1.dp.toPx(),
              pathEffect = if (frac < 1f) ChartDashEffect else null
            )
          }

          if (allowNegative && minVal < 0.0) {
            val zeroY = h - (((0.0 - minVal) / span).toFloat() * h)
            drawLine(
              color = TextSecondary.copy(alpha = 0.6f),
              start = Offset(0f, zeroY),
              end = Offset(w, zeroY),
              strokeWidth = 1.2.dp.toPx()
            )
          }

          fun buildPoints(series: List<Double>): List<Offset> {
            val stepX = if (series.size > 1) w / (series.size - 1).toFloat() else w / 2f
            return series.mapIndexed { idx, value ->
              val norm = ((value - minVal) / span).toFloat().coerceIn(0f, 1f)
              val targetY = h - (norm * h)
              val baseLineY = h - (((0.0 - minVal) / span).toFloat().coerceIn(0f, 1f) * h)
              Offset(
                x = if (series.size > 1) idx * stepX else w / 2f,
                y = baseLineY + (targetY - baseLineY) * animProgress
              )
            }
          }

          fun drawSmoothCurve(points: List<Offset>, color: Color, drawFill: Boolean) {
            if (points.isEmpty()) return
            reusableLinePath.reset()
            reusableLinePath.moveTo(points.first().x, points.first().y)
            for (i in 0 until points.lastIndex) {
              val p0 = points[i]
              val p1 = points[i + 1]
              val midX = (p0.x + p1.x) / 2f
              reusableLinePath.cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
            }
            if (drawFill && points.size > 1) {
              reusableFillPath.reset()
              reusableFillPath.addPath(reusableLinePath)
              reusableFillPath.lineTo(points.last().x, h)
              reusableFillPath.lineTo(points.first().x, h)
              reusableFillPath.close()
              drawPath(
                path = reusableFillPath,
                brush = Brush.verticalGradient(
                  colors = listOf(color.copy(alpha = 0.34f), color.copy(alpha = 0.02f))
                )
              )
            }
            val path = reusableLinePath
            drawPath(
              path = path,
              color = color,
              style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            points.forEachIndexed { idx, pt ->
              val isSel = selectedIdx == idx
              drawCircle(
                color = if (isSel) TextPrimary else color,
                radius = if (isSel) 5.dp.toPx() else 3.2.dp.toPx(),
                center = pt
              )
              if (isSel) {
                drawCircle(
                  color = color,
                  radius = 3.dp.toPx(),
                  center = pt
                )
              }
            }
          }

          if (secondarySeries != null) {
            drawSmoothCurve(buildPoints(secondarySeries), secondaryColor, drawFill = false)
          }
          val primaryPoints = buildPoints(primarySeries)
          drawSmoothCurve(primaryPoints, primaryColor, drawFill = secondarySeries == null)

          selectedIdx?.let { sel ->
            primaryPoints.getOrNull(sel)?.let { pt ->
              drawLine(
                color = TextSecondary.copy(alpha = 0.45f),
                start = Offset(pt.x, 0f),
                end = Offset(pt.x, h),
                strokeWidth = 1.dp.toPx(),
                pathEffect = ChartDashEffect
              )
            }
          }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
          modifier = Modifier.fillMaxWidth().padding(end = 6.dp),
          horizontalArrangement = Arrangement.SpaceBetween
        ) {
          labels.forEachIndexed { idx, lbl ->
            Text(
              text = lbl,
              fontSize = 10.sp,
              fontWeight = if (selectedIdx == idx) FontWeight.Bold else FontWeight.Normal,
              color = if (selectedIdx == idx) TextPrimary else TextSecondary,
              maxLines = 1
            )
          }
        }
      }
    }
  }
}

@Composable
fun HorizontalStatusBarChart(
  items: List<StatusBreakdown>,
  modifier: Modifier = Modifier
) {
  val animProgress by animateFloatAsState(
    targetValue = 1f,
    animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing),
    label = "statusBarAnim"
  )

  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    items.forEach { item ->
      val barColor = when (item.statusKey) {
        "success" -> PrimaryGreen
        "awaiting" -> StatusAmber
        "failed" -> StatusRed
        "pending" -> StatusBlue
        else -> Color(0xFF9CA3AF)
      }
      val fraction = (item.sharePercent / 100.0).toFloat().coerceIn(0f, 1f) * animProgress
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            Box(
              modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(barColor)
            )
            Text(
              text = item.statusGroupLabel,
              style = MaterialTheme.typography.bodySmall,
              fontWeight = FontWeight.Medium,
              color = TextPrimary
            )
            Text(
              text = "(${item.count})",
              style = MaterialTheme.typography.labelSmall,
              color = TextSecondary
            )
          }
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
              text = formatKsh(item.amount),
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              color = TextSecondary
            )
            Text(
              text = String.format(Locale.US, "%.0f%%", item.sharePercent),
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              color = barColor
            )
          }
        }
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(DarkSurfaceVariant)
        ) {
          if (fraction > 0f) {
            Box(
              modifier = Modifier
                .fillMaxWidth(fraction.coerceAtLeast(0.02f))
                .fillMaxHeight()
                .clip(RoundedCornerShape(4.dp))
                .background(barColor)
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ChartLegendDot(color: Color, label: String) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(5.dp)
  ) {
    Box(
      modifier = Modifier
        .size(9.dp)
        .clip(RoundedCornerShape(2.dp))
        .background(color)
    )
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = TextSecondary,
      maxLines = 1
    )
  }
}
