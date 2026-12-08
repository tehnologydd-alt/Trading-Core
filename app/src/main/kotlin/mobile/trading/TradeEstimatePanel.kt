package mobile.trading

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.sp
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

@Composable internal fun TradeGlyph(kind:String){
    val ink=Color(0xFF38A8FC)
    Canvas(Modifier.size(24.dp)){
        val w=size.width;val h=size.height;val sw=1.8.dp.toPx()
        fun l(x:Float,y:Float,a:Float,b:Float)=drawLine(ink,Offset(w*x,h*y),Offset(w*a,h*b),sw,StrokeCap.Round)
        fun rect(x:Float,y:Float,ww:Float,hh:Float)=drawRoundRect(ink,Offset(w*x,h*y),androidx.compose.ui.geometry.Size(w*ww,h*hh),androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),style=androidx.compose.ui.graphics.drawscope.Stroke(sw))
        when(kind){
            "wallet"->{rect(.14f,.22f,.72f,.59f);rect(.58f,.42f,.32f,.24f);l(.2f,.34f,.8f,.34f)}
            "link"->{l(.23f,.62f,.42f,.43f);l(.58f,.57f,.77f,.38f);l(.30f,.77f,.15f,.62f);l(.15f,.62f,.15f,.48f);l(.15f,.48f,.38f,.25f);l(.62f,.75f,.85f,.52f);l(.85f,.52f,.85f,.38f);l(.85f,.38f,.70f,.23f)}
            "layers"->{for(y in listOf(.08f,.31f,.54f)){l(.12f,y+.17f,.50f,y);l(.50f,y,.88f,y+.17f);l(.88f,y+.17f,.50f,y+.34f);l(.50f,y+.34f,.12f,y+.17f)}}
            "calculator"->{rect(.23f,.10f,.54f,.80f);l(.30f,.31f,.70f,.31f);for(y in listOf(.48f,.65f,.79f)){l(.33f,y,.41f,y);l(.59f,y,.67f,y)}}
            "timeline"->{for(y in listOf(.22f,.50f,.78f)){drawCircle(ink,w*.045f,Offset(w*.18f,h*y));l(.34f,y,.87f,y)}}
            "bell"->{l(.22f,.69f,.78f,.69f);l(.22f,.69f,.30f,.48f);l(.78f,.69f,.70f,.48f);l(.30f,.48f,.30f,.30f);l(.70f,.48f,.70f,.30f);l(.30f,.30f,.50f,.16f);l(.50f,.16f,.70f,.30f);l(.43f,.81f,.57f,.81f)}
            else->{drawCircle(ink,w*.39f,style=androidx.compose.ui.graphics.drawscope.Stroke(sw));drawCircle(ink,w*.23f,style=androidx.compose.ui.graphics.drawscope.Stroke(sw));drawCircle(ink,w*.07f)}
        }
    }
}
@Composable internal fun TradeVisualCard(title:String,content:@Composable ColumnScope.()->Unit){
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            if(title.isNotBlank())Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                TradeGlyph(when{title.startsWith("Параметры")->"layers";title.startsWith("Расчёт")->"calculator";title.startsWith("Сопровождение")->"timeline";else->"target"})
                Text(title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold,color=Color(0xFFF2F6FA))
            }
            content()
        }
    }
}
@Composable internal fun TradeMetric(label:String,value:String,modifier:Modifier=Modifier){
    Surface(modifier=modifier,shape=RoundedCornerShape(10.dp),color=Color(0xFF192838),border=BorderStroke(1.dp,Color(0xFF30465B))){
        Column(Modifier.padding(horizontal=7.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
            Text(label,style=MaterialTheme.typography.labelSmall,color=Color(0xFFB8CDDF),maxLines=2)
            Text(value,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold,color=Color.White)
        }
    }
}
@Composable internal fun TradeTableHeader(){
    Row(Modifier.fillMaxWidth().background(Color(0xFF192838),RoundedCornerShape(7.dp)).padding(horizontal=5.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
        Text("Уровень",Modifier.weight(.82f),style=MaterialTheme.typography.labelSmall,color=Color(0xFFC4D7E8))
        Text("Цена",Modifier.weight(1.25f),style=MaterialTheme.typography.labelSmall,textAlign=TextAlign.End)
        Text("Объём",Modifier.weight(.78f),style=MaterialTheme.typography.labelSmall,textAlign=TextAlign.End)
        Text("Чистый P&L",Modifier.weight(1.35f),style=MaterialTheme.typography.labelSmall,textAlign=TextAlign.End)
    }
}
@Composable internal fun TradeTableLine(label:String,px:String,share:String,net:String,ink:Color,netInk:Color){
    Row(Modifier.fillMaxWidth().padding(horizontal=5.dp,vertical=2.dp),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.weight(.82f)){StatusPill(label,ink)}
        Text(px,Modifier.weight(1.25f),style=MaterialTheme.typography.bodySmall,textAlign=TextAlign.End)
        Text(share,Modifier.weight(.78f),style=MaterialTheme.typography.bodySmall,textAlign=TextAlign.End)
        Text(net,Modifier.weight(1.35f),style=MaterialTheme.typography.bodySmall,textAlign=TextAlign.End,fontWeight=FontWeight.SemiBold,color=netInk)
    }
    HorizontalDivider(color=Color(0xFF30465B).copy(alpha=.5f))
}
@Composable internal fun TradeTotals(all:String,stop:String,allInk:Color,stopInk:Color){
    Row(Modifier.fillMaxWidth().background(Color(0xFF192838),RoundedCornerShape(8.dp)).padding(7.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Column(Modifier.weight(1f)){
            Text("Все цели",style=MaterialTheme.typography.labelSmall)
            Text(all,style=MaterialTheme.typography.titleMedium,color=allInk,fontWeight=FontWeight.Bold)
        }
        Column(Modifier.weight(1f)){
            Text("Исходный SL",style=MaterialTheme.typography.labelSmall)
            Text(stop,style=MaterialTheme.typography.titleMedium,color=stopInk,fontWeight=FontWeight.Bold)
        }
    }
}
@Composable internal fun EmptyTradeEstimate(count:Int,detail:String){
    TradeVisualCard("Расчёт TP / SL · USDT"){
        TradeTableHeader()
        val ink=MaterialTheme.colorScheme.onSurfaceVariant
        repeat(if(count in 1..3)count else 3){TradeTableLine("TP"+(it+1),"—","—","—",Positive,ink)}
        TradeTableLine("SL","—","—","—",Negative,ink)
        TradeTotals("—","—",ink,ink)
        Text(detail,style=MaterialTheme.typography.labelSmall,color=ink)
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
        TradeTableHeader()
        estimate.targets.forEachIndexed{i,t->
            val percent=t.qty.multiply(BigDecimal(100)).divide(total,1,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()+"%"
            TradeTableLine(labels.getOrNull(i)?:"TP",t.price.stripTrailingZeros().toPlainString(),percent,money(t.net),Positive,if(t.net.signum()>=0)Positive else Negative)
            Text("Количество: "+t.qty.stripTrailingZeros().toPlainString()+" · комиссия "+money(t.fee)+" · накопленный итог "+money(t.cumulative)+" USDT",style=MaterialTheme.typography.labelSmall)
        }
        TradeTableLine("SL",stop.stripTrailingZeros().toPlainString(),"100%",money(estimate.stopNet),Negative,if(estimate.stopNet.signum()>=0)Positive else Negative)
        TradeTotals(money(estimate.totalNet),money(estimate.stopNet),if(estimate.totalNet.signum()>=0)Positive else Negative,if(estimate.stopNet.signum()>=0)Positive else Negative)
        Text("Комиссии всех целей ≈ "+estimate.totalFees.stripTrailingZeros().toPlainString()+" USDT",style=MaterialTheme.typography.labelSmall)
        Text("Расчёт полного плана · не исполнение. Учтены оценочные комиссии входа и выхода; без funding и проскальзывания.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
