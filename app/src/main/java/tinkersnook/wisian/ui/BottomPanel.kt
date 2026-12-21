package tinkersnook.wisian.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * A panel rising from the bottom of the screen over a dimmed map. Dragging its handle down, or pulling the content down
 * from its top, closes it; so do a tap outside it and Back. The content scrolls on its own when it is taller than the panel.
 */
@Composable
fun BottomPanel(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val scope = rememberCoroutineScope()
        val shift = remember { Animatable(0f) }          // how far the panel has been pulled down, in pixels
        var panelHeight by remember { mutableIntStateOf(1) }
        var flinging by remember { mutableIntStateOf(0) }

        /** Lets go of the panel: closes it when pulled far enough or flung down, otherwise puts it back. */
        suspend fun settle(velocity: Float) {
            if (shift.value > panelHeight * 0.3f || velocity > 1500f) {
                shift.animateTo(panelHeight.toFloat())
                onDismiss()
            } else shift.animateTo(0f)
        }

        val connection = remember {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (available.y < 0f && shift.value > 0f) {
                        val d = maxOf(available.y, -shift.value)
                        scope.launch { shift.snapTo(shift.value + d) }
                        return Offset(0f, d)
                    }
                    return Offset.Zero
                }

                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (flinging == 0 && available.y > 0f) {
                        scope.launch { shift.snapTo(shift.value + available.y) }
                        return Offset(0f, available.y)
                    }
                    return Offset.Zero
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    flinging = 1
                    if (shift.value > 0f) { settle(available.y); return available }
                    return Velocity.Zero
                }

                override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                    flinging = 0
                    return Velocity.Zero
                }
            }
        }

        BoxWithConstraints(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        ) {
            Surface(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = maxHeight * 0.92f)
                    .onSizeChanged { panelHeight = it.height.coerceAtLeast(1) }
                    .offset { IntOffset(0, shift.value.roundToInt()) }
                    .nestedScroll(connection)
                    .pointerInput(Unit) { detectTapGestures { } },   // a tap on the panel is not a tap outside it
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(Modifier.navigationBarsPadding()) {
                    androidx.compose.foundation.layout.Box(
                        Modifier.fillMaxWidth().height(28.dp).pointerInput(Unit) {
                            detectVerticalDragGestures(
                                onVerticalDrag = { change, dy ->
                                    change.consume()
                                    scope.launch { shift.snapTo((shift.value + dy).coerceAtLeast(0f)) }
                                },
                                onDragEnd = { scope.launch { settle(0f) } },
                                onDragCancel = { scope.launch { settle(0f) } },
                            )
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        androidx.compose.foundation.layout.Box(
                            Modifier.size(width = 32.dp, height = 4.dp)
                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), RoundedCornerShape(2.dp)),
                        )
                    }
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { content() }
                }
            }
        }
    }
}
