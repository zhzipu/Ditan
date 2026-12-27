package dev.tavern.nativechat

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

// In the reversed list, offset zero aligns an item's bottom with the composer.
internal suspend fun LazyListState.goToOldest() {
    val oldest=layoutInfo.totalItemsCount-1
    if(oldest<0)return
    scrollToItem(oldest)
    // The opening message alone can be taller than the viewport.
    layoutInfo.visibleItemsInfo.lastOrNull()?.let { scrollBy(it.size.toFloat()) }
}

internal suspend fun LazyListState.alignReplyStart() {
    // Card parsing and image loads can resize the reply. Stop following as soon as the reader moves.
    var expected=0
    snapshotFlow { layoutInfo to isScrollInProgress }.takeWhile { (info,moving) ->
        val first=info.visibleItemsInfo.firstOrNull()
        !moving && first?.index==0 && -first.offset==expected
    }.collect { (info,_) ->
        val height=info.viewportEndOffset-info.afterContentPadding
        val offset=(info.visibleItemsInfo.first().size-height).coerceAtLeast(0)
        if(offset!=expected) {
            expected=offset
            scrollToItem(0,offset)
        }
    }
}

internal class ChatScrollBar(private val density:Float):NestedScrollConnection {
    var visible by mutableStateOf(false)
    private var lastTime=0L
    private var distance=0f

    override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset {
        val now=SystemClock.uptimeMillis()
        val elapsed=now-lastTime
        if(elapsed>80)distance=0f
        distance+=consumed.y/density
        if(abs(distance)>=40f) {
            visible=true
            distance=0f
            lastTime=now
        } else if(elapsed>80)lastTime=now
        return Offset.Zero
    }
}

// Express the visible range in fractional messages, including a viewport inside one long reply.
private fun LazyListState.scrollRange():Pair<Float,Float> {
    val info=layoutInfo
    val first=info.visibleItemsInfo.firstOrNull() ?: return 0f to 0f
    val last=info.visibleItemsInfo.last()
    val start=first.index-first.offset.toFloat()/(first.size+info.mainAxisItemSpacing).coerceAtLeast(1)
    val end=last.index+((info.viewportEndOffset-info.afterContentPadding-last.offset).toFloat()/
        (last.size+info.mainAxisItemSpacing).coerceAtLeast(1)).coerceIn(0f,1f)
    val remaining=if(canScrollForward) (info.totalItemsCount-end).coerceAtLeast(0f) else 0f
    val range=start+remaining
    return (if(range>0)start/range else 0f) to range
}

internal suspend fun LazyListState.seekChat(fraction:Float,range:Float) {
    if(fraction<=0f)return scrollToItem(0)
    if(fraction>=1f)return goToOldest()
    val target=fraction*range
    val index=target.toInt()
    if(firstVisibleItemIndex!=index)scrollToItem(index)
    val item=layoutInfo.visibleItemsInfo.firstOrNull { it.index==index } ?: return
    scrollToItem(index,((target-index)*(item.size+layoutInfo.mainAxisItemSpacing)).roundToInt())
}

@Composable
internal fun ChatScrollHandle(state:LazyListState,bar:ChatScrollBar,modifier:Modifier) {
    if(!bar.visible)return
    var dragging by remember { mutableStateOf(false) }
    val scrolling=state.isScrollInProgress
    LaunchedEffect(scrolling,dragging) {
        if(!dragging && !scrolling) {
            delay(1400)
            bar.visible=false
        }
    }
    if(!state.canScrollBackward && !state.canScrollForward)return
    val scope=rememberCoroutineScope()
    var position by remember { mutableFloatStateOf(0f) }
    var range by remember { mutableFloatStateOf(0f) }
    BoxWithConstraints(modifier.fillMaxHeight().width(36.dp).padding(vertical=4.dp)) {
        val travel=(constraints.maxHeight-with(LocalDensity.current){64.dp.roundToPx()}).coerceAtLeast(1)
        val drag=rememberDraggableState { delta ->
            position=(position-delta/travel).coerceIn(0f,1f)
            scope.launch { state.seekChat(position,range) }
        }
        Box(Modifier.offset {
            val fraction=if(dragging)position else state.scrollRange().first
            IntOffset(0,((1-fraction)*travel).roundToInt())
        }.fillMaxWidth().height(64.dp).semantics { contentDescription="会话滚动条" }
            .draggable(drag,Orientation.Vertical,startDragImmediately=true,onDragStarted={
                dragging=true
                state.stopScroll()
                val current=state.scrollRange()
                position=current.first
                range=current.second
            },onDragStopped={dragging=false}),contentAlignment=Alignment.CenterEnd) {
            Box(Modifier.padding(end=4.dp).size(if(dragging)10.dp else 7.dp,52.dp)
                .background(Pine.copy(alpha=if(dragging)1f else .72f),CircleShape))
        }
    }
}
