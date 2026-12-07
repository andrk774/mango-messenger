package com.mango.core.designsystem.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Static facets: no flashing or continuous animation behind readable content. */
@Composable
fun DiamondThemePreview() {
    Surface(shape=RoundedCornerShape(24.dp), color=Color(0xFF17191E), contentColor=Color(0xFFF3F4F7),
        modifier=Modifier.fillMaxWidth().padding(vertical=12.dp)) {
        Column(Modifier.background(Brush.linearGradient(listOf(Color(0xFF353B45), Color(0xFF17191E), Color(0xFF292719)))).padding(20.dp),
            verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                Canvas(Modifier.size(52.dp)) {
                    val w=size.width;val h=size.height
                    fun facet(points:List<Offset>,color:Color){val p=Path();p.moveTo(points[0].x,points[0].y);points.drop(1).forEach{p.lineTo(it.x,it.y)};p.close();drawPath(p,color)}
                    val l=Offset(0f,h*.3f);val tl=Offset(w*.23f,0f);val tr=Offset(w*.77f,0f);val r=Offset(w,h*.3f);val b=Offset(w*.5f,h);val c=Offset(w*.5f,h*.3f)
                    facet(listOf(l,tl,c),Color(0xFFBBC3CD));facet(listOf(tl,tr,c),Color(0xFFF4F8FF))
                    facet(listOf(tr,r,c),Color(0xFFDCE7F3));facet(listOf(l,c,b),Color(0xFF8993A2));facet(listOf(c,r,b),Color(0xFFFFD85A))
                    drawLine(Color.White.copy(alpha=.65f),l,r,1.dp.toPx());drawLine(Color.White.copy(alpha=.5f),c,b,1.dp.toPx())
                }
                Column(Modifier.weight(1f)) {
                    Text("Графит · Бриллиант",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                    Text("Жёлтый акцент. Серебряные грани.",style=MaterialTheme.typography.bodySmall,color=Color(0xFFBFC5D0))
                }
            }
            Surface(color=Color(0xFF292E36),contentColor=Color(0xFFF3F4F7),shape=RoundedCornerShape(16.dp)) {
                Text("Всё важное — на первом плане",Modifier.padding(12.dp),style=MaterialTheme.typography.bodyMedium)
            }
            Surface(color=Color(0xFF484024),contentColor=Color(0xFFFFEDAA),shape=RoundedCornerShape(16.dp),modifier=Modifier.align(Alignment.End)) {
                Text("Остальное — в спокойных тонах",Modifier.padding(12.dp),style=MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
