package com.echo.offlinecommunications.feature.mesh

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echo.offlinecommunications.app.EchoUiState
import com.echo.offlinecommunications.domain.MeshRouteInfo
import com.echo.offlinecommunications.ui.components.StatusPill
import com.echo.offlinecommunications.ui.components.TacticalPanel
import com.echo.offlinecommunications.ui.theme.EchoColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

@Composable
fun MeshScreen(state: EchoUiState) {
    val routes = state.meshRoutes.values.sortedBy { it.hopCount }
    var selectedNodeId by remember { mutableStateOf<String?>(null) }
    val textMeasurer = rememberTextMeasurer()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EchoColors.BgMain)
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "MESH TOPOLOGY",
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = "LOGICAL LINKS ONLY (NOT GPS)",
                    color = EchoColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp
                )
            }
            StatusPill(
                text = if (state.settings.meshRelayEnabled) "RELAY ON (${state.settings.meshMaxHops}H)" else "RELAY OFF",
                color = if (state.settings.meshRelayEnabled) EchoColors.Accent else EchoColors.OfflineGrey
            )
        }

        Spacer(Modifier.height(10.dp))

        // Interactive Topology Graph Canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(250.dp)
                .background(EchoColors.BgSecondary, RoundedCornerShape(6.dp))
                .border(1.dp, EchoColors.BorderActive, RoundedCornerShape(6.dp))
        ) {
            val nodePositions = remember { mutableMapOf<String, Offset>() }

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(routes) {
                        detectTapGestures { tap ->
                            val hit = nodePositions.entries.minByOrNull { (_, pos) ->
                                hypot(tap.x - pos.x, tap.y - pos.y)
                            }
                            if (hit != null && hypot(tap.x - hit.value.x, tap.y - hit.value.y) <= 44.dp.toPx()) {
                                selectedNodeId = hit.key
                            } else {
                                selectedNodeId = null
                            }
                        }
                    }
            ) {
                nodePositions.clear()
                val center = Offset(size.width / 2f, size.height / 2f)
                val ring1Radius = size.minDimension * 0.27f
                val ring2Radius = size.minDimension * 0.43f

                // Concentric logical hop rings
                drawCircle(
                    color = EchoColors.BorderSubtle,
                    radius = ring1Radius,
                    center = center,
                    style = Stroke(width = 1.dp.toPx())
                )
                drawCircle(
                    color = EchoColors.BorderSubtle.copy(alpha = 0.6f),
                    radius = ring2Radius,
                    center = center,
                    style = Stroke(
                        width = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
                    )
                )

                val directRoutes = routes.filter { it.isDirect }
                val indirectRoutes = routes.filter { !it.isDirect }

                // Position direct 1-hop peers
                directRoutes.forEachIndexed { idx, r ->
                    val angle = (2.0 * PI * idx / directRoutes.size.coerceAtLeast(1)) - PI / 2.0
                    val pos = Offset(
                        center.x + (ring1Radius * cos(angle)).toFloat(),
                        center.y + (ring1Radius * sin(angle)).toFloat()
                    )
                    nodePositions[r.destinationDeviceId] = pos
                    drawLine(
                        color = EchoColors.Accent,
                        start = center,
                        end = pos,
                        strokeWidth = 2.dp.toPx()
                    )
                }

                // Position indirect 2-3 hop peers anchored off their nextHop relay node
                indirectRoutes.forEachIndexed { idx, r ->
                    val relayPos = nodePositions[r.nextHopDeviceId] ?: center
                    val angle = (2.0 * PI * idx / indirectRoutes.size.coerceAtLeast(1))
                    val pos = Offset(
                        (center.x + ring2Radius * cos(angle).toFloat()).coerceIn(32f, size.width - 32f),
                        (center.y + ring2Radius * sin(angle).toFloat()).coerceIn(32f, size.height - 32f)
                    )
                    nodePositions[r.destinationDeviceId] = pos
                    drawLine(
                        color = EchoColors.ReceivingBlue,
                        start = relayPos,
                        end = pos,
                        strokeWidth = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f))
                    )
                }

                // Draw Local Node at Center
                drawCircle(color = EchoColors.Accent, radius = 16.dp.toPx(), center = center)
                drawNodeLabel(textMeasurer, "YOU", center + Offset(0f, 22.dp.toPx()))

                // Draw Peer Nodes
                routes.forEach { r ->
                    val pos = nodePositions[r.destinationDeviceId] ?: return@forEach
                    val color = when {
                        r.destinationDeviceId == selectedNodeId -> EchoColors.Warning
                        r.isDirect -> EchoColors.Accent
                        else -> EchoColors.ReceivingBlue
                    }
                    drawCircle(color = EchoColors.BgMain, radius = 13.dp.toPx(), center = pos)
                    drawCircle(
                        color = color,
                        radius = 13.dp.toPx(),
                        center = pos,
                        style = Stroke(width = if (r.isRelayNode) 3.dp.toPx() else 1.5.dp.toPx())
                    )
                    drawNodeLabel(textMeasurer, r.destinationAlias.take(8), pos + Offset(0f, 16.dp.toPx()))
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        val selectedRoute = selectedNodeId?.let { state.meshRoutes[it] }
        if (selectedRoute != null) {
            TacticalPanel(borderColor = EchoColors.Warning) {
                Text(
                    text = "SELECTED NODE: ${selectedRoute.destinationAlias}",
                    color = EchoColors.Warning,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
                Text(
                    text = "Hops: ${selectedRoute.hopCount} | Next Hop: ${selectedRoute.nextHopDeviceId.take(8)} | Relay: ${selectedRoute.isRelayNode} | Score: ${selectedRoute.qualityScore}%",
                    color = EchoColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
            }
            Spacer(Modifier.height(8.dp))
        }

        Text(
            text = "DISCOVERED ROUTES (${routes.size})",
            color = EchoColors.TextSecondary,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp
        )
        Spacer(Modifier.height(6.dp))

        if (routes.isEmpty()) {
            TacticalPanel {
                Text(
                    text = "No routes yet. Connect peers to map 1-hop and multi-hop links.",
                    color = EchoColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(routes, key = { it.destinationDeviceId }) { route ->
                    RouteRow(route)
                }
            }
        }
    }
}

@Composable
private fun RouteRow(route: MeshRouteInfo) {
    val badgeColor = if (route.isDirect) EchoColors.Accent else EchoColors.ReceivingBlue
    TacticalPanel {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = route.destinationAlias,
                    color = EchoColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
                Text(
                    text = if (route.isDirect) {
                        "Direct Link (1 hop)"
                    } else {
                        "Indirect via ${route.nextHopDeviceId.take(8)} (${route.hopCount} hops)"
                    },
                    color = EchoColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (route.isRelayNode) {
                    StatusPill(text = "RELAY", color = EchoColors.Warning)
                }
                StatusPill(text = "${route.hopCount}H", color = badgeColor)
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawNodeLabel(
    measurer: TextMeasurer,
    text: String,
    topCenter: Offset
) {
    val layout = measurer.measure(
        text = text,
        style = TextStyle(
            color = EchoColors.TextPrimary,
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace
        )
    )
    drawText(
        textLayoutResult = layout,
        topLeft = Offset(
            (topCenter.x - layout.size.width / 2f).coerceIn(0f, size.width - layout.size.width),
            topCenter.y.coerceIn(0f, size.height - layout.size.height)
        )
    )
}
