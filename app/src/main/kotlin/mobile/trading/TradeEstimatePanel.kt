package mobile.trading

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.RoundingMode
import core.TradeEstimate

@Composable internal fun TradeVisualCard(title:String,content:@Composable ColumnScope.()->Unit){
    Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface),border=BorderStroke(1.dp,MaterialTheme.colorScheme.outline.copy(alpha=.35f))){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                val ink=MaterialTheme.colorScheme.primary
                Canvas(Modifier.size(20.dp)){
                    drawCircle(ink,radius=size.minDimension*.40f,style=androidx.compose.ui.graphics.drawscope.Stroke(1.8.dp.toPx()))
                    drawCircle(ink,radius=size.minDimension*.13f)
                }
                Text(title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
            }
            content()
        }
    }
}
private fun money(n:BigDecimal):String{
    val v=n.setScale(6,RoundingMode.HALF_UP)
    val raw=if(v.signum()==0&&n.signum()!=0)n.stripTrailingZeros().toPlainString() else v.stripTrailingZeros().toPlainString()
    return if(n.signum()>0)"+"+raw else raw
}
@Composable internal fun TradeEstimatePanel(long:Boolean,entry:BigDecimal,stop:BigDecimal,quantities:List<BigDecimal>,targets:List<BigDecimal>,fee:BigDecimal,labels:List<String> = targets.indices.map{"TP"+(it+1)}){
    val estimate=remember(long,entry,stop,quantities,targets,fee){runCatching{TradeEstimate.calculate(long,entry,stop,quantities,targets,fee)}.getOrNull()}
    TradeVisualCard("Расчёт TP / SL · USDT"){
        if(estimate==null){
            Text("Нет полного подтверждённого плана для расчёта",color=Amber,style=MaterialTheme.typography.bodySmall)
            return@TradeVisualCard
        }
        val total=quantities.fold(BigDecimal.ZERO,BigDecimal::add)
        Text("Вход "+entry.stripTrailingZeros().toPlainString()+" · объём "+total.stripTrailingZeros().toPlainString(),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant,RoundedCornerShape(8.dp)).padding(horizontal=5.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically){
            Text("Уровень",Modifier.weight(.82f),style=MaterialTheme.typography.labelSmall)
            Text("Цена",Modifier.weight(1.25f),style=MaterialTheme.typography.labelSmall,textAlign=TextAlign.End)
            Text("Объём",Modifier.weight(.78f),style=MaterialTheme.typography.labelSmall,textAlign=TextAlign.End)
            Text("Чистый P&L",Modifier.weight(1.35f),style=MaterialTheme.typography.labelSmall,textAlign=TextAlign.End)
        }
        @Composable fun line(label:String,px:BigDecimal,share:String,net:BigDecimal,ink:Color){
            Row(Modifier.fillMaxWidth().padding(horizontal=5.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(.82f)){StatusPill(label,ink)}
                Text(px.stripTrailingZeros().toPlainString(),Modifier.weight(1.25f),style=MaterialTheme.typography.bodySmall,textAlign=TextAlign.End)
                Text(share,Modifier.weight(.78f),style=MaterialTheme.typography.bodySmall,textAlign=TextAlign.End)
                Text(money(net),Modifier.weight(1.35f),style=MaterialTheme.typography.bodySmall,textAlign=TextAlign.End,fontWeight=FontWeight.SemiBold,color=if(net.signum()>=0)Positive else Negative)
            }
            HorizontalDivider(color=MaterialTheme.colorScheme.outline.copy(alpha=.18f))
        }
        estimate.targets.forEachIndexed{i,t->
            val percent=t.qty.multiply(BigDecimal(100)).divide(total,1,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()+"%"
            line(labels.getOrNull(i)?:"TP",t.price,percent,t.net,Positive)
        }
        line("SL",stop,"100%",estimate.stopNet,Negative)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            Column(Modifier.weight(1f).background(Positive.copy(alpha=.09f),RoundedCornerShape(10.dp)).padding(9.dp)){
                Text("Все цели",style=MaterialTheme.typography.labelSmall)
                Text(money(estimate.totalNet),style=MaterialTheme.typography.titleMedium,color=if(estimate.totalNet.signum()>=0)Positive else Negative)
            }
            Column(Modifier.weight(1f).background(Negative.copy(alpha=.09f),RoundedCornerShape(10.dp)).padding(9.dp)){
                Text("Исходный SL",style=MaterialTheme.typography.labelSmall)
                Text(money(estimate.stopNet),style=MaterialTheme.typography.titleMedium,color=if(estimate.stopNet.signum()>=0)Positive else Negative)
            }
        }
        Text("Комиссии всех целей ≈ "+estimate.totalFees.stripTrailingZeros().toPlainString()+" USDT",style=MaterialTheme.typography.labelSmall)
        Text("Расчёт полного плана · не исполнение. Учтены оценочные комиссии входа и выхода; без funding и проскальзывания.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
