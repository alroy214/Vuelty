package com.vuelty.travel

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Shared semantic tokens. Bright, coastal palette; semantic colors shared by the native UI. */
internal object VueltyColors {
    val Background=Color(0xFFF7FAF9)
    val Surface=Color(0xFFFFFFFF)
    val Raised=Color(0xFFEDF5F4)
    val Line=Color(0xFFD9E5E4)
    val Text=Color(0xFF203C40)
    val Secondary=Color(0xFF526D70)
    val Accent=Color(0xFF007D83)
    val OnAccent=Color(0xFFFFFFFF)
    val Selection=Color(0xFFD6F0ED)
}
private val vueltyScheme=lightColorScheme(
    primary=VueltyColors.Accent,onPrimary=VueltyColors.OnAccent,
    primaryContainer=VueltyColors.Selection,onPrimaryContainer=VueltyColors.Text,
    surfaceContainer=VueltyColors.Raised,surfaceContainerHigh=VueltyColors.Raised,surfaceContainerHighest=VueltyColors.Raised,
    background=VueltyColors.Background,onBackground=VueltyColors.Text,
    surface=VueltyColors.Surface,onSurface=VueltyColors.Text,
    surfaceVariant=VueltyColors.Raised,onSurfaceVariant=VueltyColors.Secondary,
    outline=VueltyColors.Line,outlineVariant=VueltyColors.Line,
    secondary=Color(0xFFB45F32),onSecondary=Color(0xFFFFFFFF),
    error=Color(0xFFB3261E)
)
private val vueltyType=Typography(
    headlineLarge=TextStyle(fontSize=32.sp,lineHeight=38.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.8).sp),
    headlineMedium=TextStyle(fontSize=26.sp,lineHeight=32.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.5).sp),
    titleLarge=TextStyle(fontSize=20.sp,lineHeight=26.sp,fontWeight=FontWeight.SemiBold),
    titleMedium=TextStyle(fontSize=16.sp,lineHeight=22.sp,fontWeight=FontWeight.SemiBold),
    bodyLarge=TextStyle(fontSize=15.sp,lineHeight=22.sp),
    bodyMedium=TextStyle(fontSize=14.sp,lineHeight=20.sp),
    bodySmall=TextStyle(fontSize=12.sp,lineHeight=17.sp),
    labelLarge=TextStyle(fontSize=14.sp,lineHeight=18.sp,fontWeight=FontWeight.Medium),
    labelMedium=TextStyle(fontSize=12.sp,lineHeight=16.sp,fontWeight=FontWeight.Medium),
    labelSmall=TextStyle(fontSize=11.sp,lineHeight=14.sp,fontWeight=FontWeight.Medium)
)
@Composable internal fun VueltyTheme(content:@Composable ()->Unit){
    MaterialTheme(colorScheme=vueltyScheme,typography=vueltyType,
        shapes=Shapes(small=RoundedCornerShape(10.dp),medium=RoundedCornerShape(16.dp),large=RoundedCornerShape(24.dp)),content=content)
}

@Composable internal fun VueltyWordmark(){
    Row(verticalAlignment=Alignment.Bottom){
        Text("vuelty",style=MaterialTheme.typography.headlineLarge,color=VueltyColors.Text)
        Text(".",style=MaterialTheme.typography.headlineLarge,color=VueltyColors.Accent)
    }
}
@Composable internal fun VueltyPanel(modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit){
    Surface(modifier=modifier,shape=MaterialTheme.shapes.medium,color=VueltyColors.Surface,
        border=BorderStroke(1.dp,VueltyColors.Line)){
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp),content=content)
    }
}
private data class TravelTab(val label:String,val icon:ImageVector)
private val travelTabs=listOf(TravelTab("Calendar",Icons.Default.CalendarMonth),TravelTab("Stays",Icons.Default.Hotel),TravelTab("Places",Icons.Default.Map),TravelTab("Import",Icons.Default.FileUpload))
@Composable internal fun VueltyNavigation(selected:Int,onSelect:(Int)->Unit){
    Surface(color=VueltyColors.Background){
        Column(Modifier.navigationBarsPadding().padding(horizontal=12.dp,vertical=7.dp)){
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                .background(Brush.verticalGradient(listOf(VueltyColors.Raised,VueltyColors.Surface)))
                .padding(horizontal=5.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
                travelTabs.forEachIndexed{index,tab->
                    val active=selected==index
                    NavigationBarItem(
                        selected=active,onClick={onSelect(index)},icon={Icon(tab.icon,null,Modifier.size(21.dp))},
                        label={Text(tab.label,style=MaterialTheme.typography.labelSmall,maxLines=1)},
                        alwaysShowLabel=true,
                        colors=NavigationBarItemDefaults.colors(selectedIconColor=VueltyColors.Accent,selectedTextColor=VueltyColors.Text,
                            indicatorColor=VueltyColors.Selection,unselectedIconColor=VueltyColors.Secondary,unselectedTextColor=VueltyColors.Secondary),
                        modifier=Modifier.height(60.dp))
                }
            }
        }
    }
}
