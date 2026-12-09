package mobile.trading

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal val CoreBackground=Color(0xFF090F16)
internal val CoreSurface=Color(0xFF172433)
internal val CoreBorder=Color(0xFF30465B)
internal val CoreBlue=Color(0xFF0879E8)
internal val CoreLightBlue=Color(0xFF38A8FC)
@Composable internal fun CoreDesignTheme(content:@Composable ()->Unit){
    MaterialTheme(colorScheme=darkColorScheme(
        primary=CoreLightBlue,onPrimary=Color(0xFF041D36),background=CoreBackground,onBackground=Color(0xFFF2F6FA),
        surface=CoreSurface,onSurface=Color(0xFFF2F6FA),surfaceVariant=Color(0xFF192838),onSurfaceVariant=Color(0xFFB8CDDF),
        secondaryContainer=Color(0xFF193B60),onSecondaryContainer=Color(0xFFD3E8FF),outline=CoreBorder,
        error=Negative,onError=Color(0xFF350B13)),shapes=Shapes(extraSmall=RoundedCornerShape(6.dp),small=RoundedCornerShape(8.dp),medium=RoundedCornerShape(13.dp),large=RoundedCornerShape(16.dp),extraLarge=RoundedCornerShape(20.dp)),content=content)
}
@Composable internal fun CoreFrame(modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit){
    Card(modifier,shape=RoundedCornerShape(13.dp),colors=CardDefaults.cardColors(containerColor=CoreSurface),border=BorderStroke(1.dp,CoreBorder),elevation=CardDefaults.cardElevation(defaultElevation=0.dp)){
        Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(CoreSurface,Color(0xFF0D151F)))),content=content)
    }
}
@Composable internal fun CoreSegments(values:List<String>,selected:String,labels:List<String> = values,enabled:Boolean=true,onSelected:(String)->Unit){
    require(values.size==labels.size)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
        values.forEachIndexed{i,v->
            val active=v==selected
            Surface(onClick={onSelected(v)},enabled=enabled,modifier=Modifier.weight(1f),shape=RoundedCornerShape(9.dp),
                color=if(active)CoreBlue else CoreSurface,contentColor=Color.White,border=BorderStroke(1.dp,if(active)CoreLightBlue else CoreBorder)){
                Box(Modifier.heightIn(min=40.dp).padding(horizontal=3.dp,vertical=6.dp),contentAlignment=Alignment.Center){
                    Text(labels[i],style=MaterialTheme.typography.labelMedium,fontWeight=FontWeight.SemiBold)
                }
            }
        }
    }
}
@Composable internal fun CoreHeader(page:String,settings:Boolean,onRefresh:(()->Unit)?=null,onSettings:()->Unit){
    Row(Modifier.fillMaxWidth().padding(vertical=3.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
        Surface(onClick=onSettings,shape=RoundedCornerShape(10.dp),color=CoreSurface,border=BorderStroke(1.dp,CoreBorder)){
            Box(Modifier.size(43.dp),contentAlignment=Alignment.Center){
                Text(if(settings)"‹" else "☰",style=MaterialTheme.typography.headlineSmall,color=CoreLightBlue)
            }
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(1.dp)){
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                Text("Trading",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                Text("Core",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold,color=CoreLightBlue)
            }
            Text(page,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if(onRefresh!=null)IconButton(onClick=onRefresh){Text("↻",color=CoreLightBlue,style=MaterialTheme.typography.headlineSmall)}
        else if(!settings)TextButton(onClick=onSettings){Text("Настройки",style=MaterialTheme.typography.labelMedium)}
    }
}
@Composable internal fun CoreNavigation(labels:List<String>,selected:Int,onSelect:(Int)->Unit){
    Surface(color=CoreBackground,shadowElevation=0.dp){
        Column{
            HorizontalDivider(color=CoreBorder)
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal=5.dp,vertical=5.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                labels.forEachIndexed{i,label->
                    Surface(onClick={onSelect(i)},modifier=Modifier.weight(1f),shape=RoundedCornerShape(10.dp),color=if(i==selected)CoreSurface else CoreBackground){
                        Column(Modifier.padding(vertical=6.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp)){
                            NavGlyph(i,i==selected)
                            Text(label,color=if(i==selected)CoreLightBlue else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}
@Composable internal fun CoreSettingsItem(glyph:String,title:String,detail:String,onClick:()->Unit){
    Surface(onClick=onClick,modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(13.dp),color=CoreSurface,border=BorderStroke(1.dp,CoreBorder)){
        Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            TradeGlyph(glyph)
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                Text(title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
                Text(detail,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("›",style=MaterialTheme.typography.headlineSmall,color=CoreLightBlue)
        }
    }
}
@Composable internal fun ResultDistribution(wins:Int,losses:Int,flat:Int){
    val total=wins+losses+flat
    if(total>0)Row(Modifier.fillMaxWidth().height(7.dp),horizontalArrangement=Arrangement.spacedBy(2.dp)){
        listOf(wins to Positive,losses to Negative,flat to Color.Gray).forEach{(count,color)->if(count>0)Box(Modifier.weight(count.toFloat()).fillMaxHeight().background(color,RoundedCornerShape(4.dp)))}
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        Text("+ "+wins,color=Positive,style=MaterialTheme.typography.labelMedium)
        Text("− "+losses,color=Negative,style=MaterialTheme.typography.labelMedium)
        Text("0: "+flat,style=MaterialTheme.typography.labelMedium)
    }
}
@Composable internal fun CumulativeNetChart(values:List<Double>,label:String){
    if(values.isEmpty()||values.any{!it.isFinite()})return
    val points=values.runningFold(0.0){a,v->a+v}
    val low=points.min();val high=points.max();val span=(high-low).coerceAtLeast(.000001)
    Text(label,style=MaterialTheme.typography.labelMedium)
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(112.dp)){
        fun y(v:Double)=size.height*(.9f-.8f*((v-low)/span).toFloat())
        for(i in 0..3)drawLine(CoreBorder.copy(alpha=.5f),androidx.compose.ui.geometry.Offset(0f,size.height*i/3),androidx.compose.ui.geometry.Offset(size.width,size.height*i/3))
        points.zipWithNext().forEachIndexed{i,(a,b)->
            drawLine(if(b>=a)Positive else Negative,androidx.compose.ui.geometry.Offset(size.width*i/(points.size-1),y(a)),androidx.compose.ui.geometry.Offset(size.width*(i+1)/(points.size-1),y(b)),2.dp.toPx())
        }
    }
    Text("По закрытиям связанных циклов · не баланс счёта",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}

// Shared list headers and empty states use the same frame as financial cards.
@Composable internal fun CoreListSection(title:String,detail:String,count:Int?=null,glyph:String="layers",empty:String?=null,warning:Boolean=false){
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(11.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                TradeGlyph(glyph)
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
                    Text(title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
                    if(detail.isNotBlank())Text(detail,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if(count!=null)StatusPill(count.toString(),CoreLightBlue)
            }
            if(empty!=null){
                HorizontalDivider(color=CoreBorder.copy(alpha=.6f))
                Text(empty,style=MaterialTheme.typography.bodySmall,color=if(warning)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
@Composable internal fun CoreEmpty(title:String,detail:String="",warning:Boolean=false){
    CoreListSection(title,detail,glyph="timeline",warning=warning)
}
@Composable internal fun CoreDetails(title:String,detail:String){
    var expanded by androidx.compose.runtime.remember{androidx.compose.runtime.mutableStateOf(false)}
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            TextButton(onClick={expanded=!expanded},modifier=Modifier.fillMaxWidth()){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                    TradeGlyph("timeline")
                    Text(title,Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
                    Text(if(expanded)"−" else "+",style=MaterialTheme.typography.titleMedium)
                }
            }
            if(expanded)Text(detail,Modifier.padding(horizontal=5.dp,vertical=4.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
