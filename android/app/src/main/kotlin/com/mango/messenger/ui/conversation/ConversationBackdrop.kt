package com.mango.messenger.ui.conversation

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

@Composable internal fun ConversationBackdrop(base:Color,modifier:Modifier=Modifier){
 val bottom=lerp(base,MaterialTheme.colorScheme.surface,.42f)
 Canvas(modifier){
  drawRect(Brush.verticalGradient(listOf(base,bottom)))
  val center=Offset(size.width*.1f,size.height*.3f)
  drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha=.10f),Color.Transparent),center,size.width),size.width,center)
 }
}
