package dev.tavern.nativechat

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.rememberAsyncImagePainter
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun NativeImageViewer(image:CardBlock.Picture,close:()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val request=remember(context,image.url){chatImageRequest(context,image.url)}
    val painter=rememberAsyncImagePainter(request)
    val imageState by painter.state.collectAsState()
    var scale by remember(image.url){mutableFloatStateOf(1f)}
    var offsetX by remember(image.url){mutableFloatStateOf(0f)}
    var offsetY by remember(image.url){mutableFloatStateOf(0f)}
    val success=(imageState as? coil3.compose.AsyncImagePainter.State.Success)?.result
    val bitmap=remember(success){success?.image?.takeIf{it.width>0 && it.height>0}?.toBitmap()}
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if(uri==null || bitmap==null)return@rememberLauncherForActivityResult
        scope.launch {
            val ok=runCatching { withContext(Dispatchers.IO) {
                context.contentResolver.openOutputStream(uri,"w")?.use {
                    check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
                } ?: error("无法写入所选位置")
            } }.isSuccess
            Toast.makeText(context,if(ok)"图片已保存" else "保存图片失败",Toast.LENGTH_SHORT).show()
        }
    }
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false,
        decorFitsSystemWindows=false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Image(painter,image.label,contentScale=androidx.compose.ui.layout.ContentScale.Fit,
                modifier=Modifier.fillMaxSize().pointerInput(image.url) {
                    detectTransformGestures { _,pan,zoom,_ ->
                        scale=(scale*zoom).coerceIn(1f,8f)
                        if(scale==1f){offsetX=0f;offsetY=0f}
                        else {offsetX+=pan.x;offsetY+=pan.y}
                    }
                }.graphicsLayer(scaleX=scale,scaleY=scale,translationX=offsetX,translationY=offsetY))
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding()
                .padding(horizontal=16.dp,vertical=8.dp),horizontalArrangement=Arrangement.SpaceBetween,
                verticalAlignment=Alignment.CenterVertically) {
                IconButton(onClick=close){Icon(Icons.Rounded.Close,"关闭图片")}
                Text(image.label,color=Color.White,maxLines=1,modifier=Modifier.weight(1f).padding(horizontal=12.dp))
                IconButton(onClick={save.launch("ditan-${System.currentTimeMillis()}.png")},enabled=bitmap!=null) {
                    Icon(Icons.Rounded.SaveAlt,"保存图片",tint=Color.White)
                }
            }
            if(bitmap==null) CircularProgressIndicator(Modifier.align(Alignment.Center),color=Color.White)
            else Text("双指缩放 · 拖动查看",Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                .padding(bottom=18.dp),color=Color.White.copy(alpha=.8f),style=MaterialTheme.typography.labelMedium)
        }
    }
}
