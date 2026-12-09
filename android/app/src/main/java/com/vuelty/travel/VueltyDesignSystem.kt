package com.vuelty.travel

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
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

/** Semantic roles used by custom gradients, calendar cells, and other Compose surfaces. */
internal object VueltyColors {
    val Background: Color @Composable get() = MaterialTheme.colorScheme.background
    val Surface: Color @Composable get() = MaterialTheme.colorScheme.surface
    val Raised: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainer
    val Line: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant
    val Text: Color @Composable get() = MaterialTheme.colorScheme.onSurface
    val Secondary: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
    val Accent: Color @Composable get() = MaterialTheme.colorScheme.primary
    val Selection: Color @Composable get() = MaterialTheme.colorScheme.primaryContainer
}
internal val LocalVueltyDark = staticCompositionLocalOf { false }

internal val vueltyLightScheme=lightColorScheme(
    primary=Color(0xFF006F74),onPrimary=Color.White,
    primaryContainer=Color(0xFFD6F0ED),onPrimaryContainer=Color(0xFF203C40),
    surfaceContainer=Color(0xFFEDF5F4),surfaceContainerHigh=Color(0xFFEDF5F4),surfaceContainerHighest=Color(0xFFEDF5F4),
    background=Color(0xFFF7FAF9),onBackground=Color(0xFF203C40),
    surface=Color.White,onSurface=Color(0xFF203C40),
    surfaceVariant=Color(0xFFEDF5F4),onSurfaceVariant=Color(0xFF4B6669),
    outline=Color(0xFF6E8587),outlineVariant=Color(0xFFD9E5E4),
    secondary=Color(0xFF984C25),onSecondary=Color.White,
    error=Color(0xFFB3261E)
)
internal val vueltyDarkScheme=darkColorScheme(
    primary=Color(0xFF79DAD2),onPrimary=Color(0xFF003733),
    primaryContainer=Color(0xFF214443),onPrimaryContainer=Color(0xFFE0F7F3),
    surfaceContainer=Color(0xFF1C2B2D),surfaceContainerHigh=Color(0xFF253538),surfaceContainerHighest=Color(0xFF2F4042),
    background=Color(0xFF101B1D),onBackground=Color(0xFFE1EFEE),
    surface=Color(0xFF142224),onSurface=Color(0xFFE1EFEE),
    surfaceVariant=Color(0xFF233637),onSurfaceVariant=Color(0xFFB3C8C9),
    outline=Color(0xFF80999B),outlineVariant=Color(0xFF35494A),
    secondary=Color(0xFFFFB78D),onSecondary=Color(0xFF502509),
    error=Color(0xFFFFB4AB)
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
@Composable internal fun VueltyTheme(dark: Boolean, content: @Composable ()->Unit) {
    CompositionLocalProvider(LocalVueltyDark provides dark) {
        MaterialTheme(colorScheme=if(dark) vueltyDarkScheme else vueltyLightScheme,typography=vueltyType,
            shapes=Shapes(small=RoundedCornerShape(10.dp),medium=RoundedCornerShape(16.dp),large=RoundedCornerShape(24.dp)),content=content)
    }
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
