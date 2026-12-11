package mobile.trading

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import core.*
import java.util.Locale

private fun money(v:Double)=String.format(Locale.US,"%.2f",v)
internal fun signedStat(v:Double)=(if(v>0)"+" else "")+money(v)
@Composable internal fun statTint(v:Double):Color=when{v>0->Positive;v<0->Negative;else->MaterialTheme.colorScheme.onSurface}

@Composable internal fun StatValue(label:String,value:String,modifier:Modifier=Modifier,tint:Color=MaterialTheme.colorScheme.onSurface){
    Column(modifier.background(MaterialTheme.colorScheme.surfaceVariant,RoundedCornerShape(9.dp)).padding(horizontal=9.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
        Text(label,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold,color=tint)
    }
}

/** Always visible capital panel; reads only the existing account statistics. */
@Composable internal fun CapitalDynamicsCard(s:StatisticsSnapshot){
    val t=s.trading
    val muted=MaterialTheme.colorScheme.onSurfaceVariant
    val last=t.points.lastOrNull()?.balance
    val returnPct=if(t.deposits==0.0&&t.initialBalance>0)t.totals.net/t.initialBalance*100 else null
    CoreFrame(Modifier.fillMaxWidth().testTag("capital-dynamics")){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                TradeGlyph("wallet")
                Text("Капитал и динамика",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                StatusPill("USDT",CoreLightBlue)
            }
            Text("Старт + закрытый P&L · USDT",style=MaterialTheme.typography.labelMedium,color=muted)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Text(last?.let(::money)?:"—",Modifier.weight(1f),style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
                Column(horizontalAlignment=Alignment.End){
                    Text(returnPct?.let{signedStat(it)+"%"}?:"—",style=MaterialTheme.typography.titleLarge,color=returnPct?.let{statTint(it)}?:muted,fontWeight=FontWeight.SemiBold)
                    Text("От старта",style=MaterialTheme.typography.labelSmall,color=muted)
                }
            }
            BalanceHistoryChart(t.points)
            Text("По закрытиям · без пополнений и снятий · не текущий баланс и не equity",style=MaterialTheme.typography.labelSmall,color=muted)
            if(returnPct==null&&t.deposits>0)Text("Доходность от старта не рассчитывается при пополнениях.",style=MaterialTheme.typography.labelSmall,color=Amber)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                StatValue("Начальный капитал",money(t.initialBalance),Modifier.weight(1f))
                StatValue("Пополнено",money(t.deposits),Modifier.weight(1f))
            }
            s.capitalCycle?.let{c->
                HorizontalDivider(color=CoreBorder)
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                    Text("Финансовый цикл №"+c.number,style=MaterialTheme.typography.titleSmall,fontWeight=FontWeight.SemiBold)
                    StatusPill(if(c.settled)"Сверено" else "Сверка",if(c.settled)Positive else Amber)
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    StatValue("Старт цикла",money(c.startBalance),Modifier.weight(1f))
                    StatValue("P&L цикла",signedStat(c.net),Modifier.weight(1f),statTint(c.net))
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    StatValue("Снято в цикле",money(c.withdrawn),Modifier.weight(1f))
                    StatValue("Доходность цикла",c.returnPercent?.let{signedStat(it)+"%"}?:"—",Modifier.weight(1f),c.returnPercent?.let{statTint(it)}?:muted)
                }
                if(c.returnPercent==null)Text("Доходность цикла недоступна при пополнении или незавершённой сверке.",style=MaterialTheme.typography.labelSmall,color=muted)
            }
        }
    }
}
@Composable private fun BalanceHistoryChart(points:List<BalancePoint>,ink:Color=CoreLightBlue){
    if(points.size<2){Text("Недостаточно данных для графика",style=MaterialTheme.typography.labelSmall);return}
    val low=points.minOf{it.balance};val high=points.maxOf{it.balance}
    val span=(high-low).coerceAtLeast(.01)
    val floor=low-span*.08;val ceiling=high+span*.08
    val range=ceiling-floor
    val muted=MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().height(156.dp).testTag("capital-history-chart"),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        Canvas(Modifier.weight(1f).fillMaxHeight()){
            for(i in 0..4){
                val y=size.height*i/4
                drawLine(CoreBorder.copy(alpha=.65f),Offset(0f,y),Offset(size.width,y),strokeWidth=1.dp.toPx())
            }
            val pts=points.mapIndexed{i,p->Offset(size.width*i/(points.size-1),size.height*(1-((p.balance-floor)/range).toFloat()))}
            val area=Path().apply{moveTo(pts.first().x,size.height);pts.forEach{lineTo(it.x,it.y)};lineTo(pts.last().x,size.height);close()}
            drawPath(area,Brush.verticalGradient(listOf(ink.copy(alpha=.26f),ink.copy(alpha=.02f))))
            pts.zipWithNext().forEach{(a,b)->drawLine(ink,a,b,strokeWidth=2.dp.toPx(),cap=StrokeCap.Round)}
            drawCircle(ink,3.dp.toPx(),pts.last())
        }
        Column(Modifier.width(54.dp).fillMaxHeight(),verticalArrangement=Arrangement.SpaceBetween,horizontalAlignment=Alignment.End){
            for(i in 0..4)Text(money(ceiling-range*i/4),style=MaterialTheme.typography.labelSmall,color=muted,textAlign=TextAlign.End)
        }
    }
    val date=java.text.SimpleDateFormat("dd.MM HH:mm",Locale.getDefault())
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        Text(date.format(java.util.Date(points.first().time)),style=MaterialTheme.typography.labelSmall,color=muted)
        Text(points.size.toString()+" точек",style=MaterialTheme.typography.labelSmall,color=muted)
        Text(date.format(java.util.Date(points.last().time)),style=MaterialTheme.typography.labelSmall,color=muted)
    }
}
@Composable internal fun StatMethodCard(name:String,version:String,r:ResultStats,unit:String,scale:Double){
    val muted=MaterialTheme.colorScheme.onSurfaceVariant
    Surface(modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(9.dp),color=CoreBackground.copy(alpha=.55f),contentColor=MaterialTheme.colorScheme.onSurface){
        Column(Modifier.padding(11.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Column(Modifier.weight(1f)){
                    Text(name,style=MaterialTheme.typography.titleSmall,fontWeight=FontWeight.Bold)
                    Text("v"+version+" · "+r.count+" завершено",style=MaterialTheme.typography.labelSmall,color=muted)
                }
                Text(signedStat(r.net)+" "+unit,style=MaterialTheme.typography.titleMedium,color=statTint(r.net),fontWeight=FontWeight.Bold)
            }
            Canvas(Modifier.fillMaxWidth().height(9.dp)){
                val center=size.width/2
                drawRoundRect(CoreBorder.copy(alpha=.6f),cornerRadius=androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
                val w=(kotlin.math.abs(r.net)/scale.coerceAtLeast(.000001)).coerceIn(0.0,1.0).toFloat()*center
                if(w>0)drawRoundRect(if(r.net<0)Negative else Positive,topLeft=Offset(if(r.net<0)center-w else center,0f),size=androidx.compose.ui.geometry.Size(w,size.height),cornerRadius=androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
                drawLine(Color.White.copy(alpha=.45f),Offset(center,0f),Offset(center,size.height),1.dp.toPx())
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                StatValue("Win rate",r.winRate?.let{money(it)+"%"}?:"—",Modifier.weight(1f))
                StatValue("Profit factor",r.profitFactor?.let(::money)?:"—",Modifier.weight(1f))
            }
            if(r.count>0)ResultDistribution(r.wins,r.losses,r.flat)
        }
    }
}

@Composable internal fun ClosedTradeReport(p:PaperPosition,detail:VirtualExecutionHistory?){
    val muted=MaterialTheme.colorScheme.onSurfaceVariant
    var show by remember(p.id){mutableStateOf(false)}
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(11.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                Text(p.asset,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                StatusPill(p.side.name,if(p.side==Side.LONG)Positive else Negative)
                Text(signedStat(p.realized)+" $",style=MaterialTheme.typography.titleMedium,color=statTint(p.realized),fontWeight=FontWeight.Bold)
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text(p.closeReason?:"CLOSED",style=MaterialTheme.typography.labelSmall,color=muted)
                Text(p.endedAt?.let{java.text.SimpleDateFormat("dd.MM.yy HH:mm",Locale.getDefault()).format(java.util.Date(it))}?:"—",style=MaterialTheme.typography.labelSmall,color=muted)
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                StatValue("Вход",price(p.entry),Modifier.weight(1f))
                StatValue("Выход",p.exit?.let{price(it)}?:"—",Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                for(i in 1..3)Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                    Box(Modifier.fillMaxWidth().height(5.dp).background(if(i<=p.hits)Positive else CoreBorder,RoundedCornerShape(3.dp)))
                    Text("TP"+i+if(i>p.targetCount)" —" else if(i<=p.hits)" ✓" else "",style=MaterialTheme.typography.labelSmall,color=if(i<=p.hits)Positive else muted)
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                StatValue("Комиссии",money(p.fees)+" $",Modifier.weight(1f))
                StatValue("Плечо",p.leverage.toString()+"×",Modifier.weight(1f))
            }
            Text(if(BookExecution.usesBook(p.id))"Модель стакана" else "Прежняя модель",style=MaterialTheme.typography.labelSmall,color=muted)
            if(detail!=null){
                Text(if(detail.state=="VERIFIED")"Funding: "+money(detail.funding?:0.0)+" USDT · сверено" else "Funding: "+detail.reason,color=if(detail.state=="VERIFIED")muted else Amber,style=MaterialTheme.typography.labelSmall)
                if(detail.state in setOf("PENDING","UNVERIFIED"))Text(if(detail.state=="UNVERIFIED")"P&L предварительный · сверка невозможна" else "P&L предварительный",style=MaterialTheme.typography.labelSmall,color=Amber)
                TextButton(onClick={show=!show},modifier=Modifier.fillMaxWidth(),contentPadding=PaddingValues(0.dp)){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Исполнения · "+detail.fills.size);Text(if(show)"−" else "›")}
                }
                if(show){
                    detail.fills.forEach{f->
                        HorizontalDivider(color=CoreBorder)
                        Text(f.kind+" · "+java.text.SimpleDateFormat("dd.MM HH:mm:ss",Locale.getDefault()).format(java.util.Date(f.time)),style=MaterialTheme.typography.labelMedium)
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            StatValue("Объём / цена",f.quantity.toString()+" @ "+f.price,Modifier.weight(1.5f))
                            StatValue("Комиссия",f.fee.toString(),Modifier.weight(1f))
                        }
                    }
                    detail.charges.forEach{r->Text("Funding · "+java.util.Date(r.time)+" · объём "+r.quantity+" · "+r.amount+" USDT",style=MaterialTheme.typography.labelSmall)}
                }
            }else if(BookExecution.usesBook(p.id))Text("Прежняя модель · funding не учитывался",style=MaterialTheme.typography.labelSmall,color=muted)
        }
    }
}
@Composable internal fun ReportBar(label:String,value:Double?,scale:Double,tint:Color,unit:String=""){
    val muted=MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text(label,Modifier.weight(1f),style=MaterialTheme.typography.labelMedium,color=muted)
            Text(value?.let{(if(unit=="%")money(it) else signedStat(it))+unit}?:"—",color=tint,style=MaterialTheme.typography.labelMedium,fontWeight=FontWeight.SemiBold)
        }
        Box(Modifier.fillMaxWidth().height(6.dp).background(CoreBorder,RoundedCornerShape(4.dp))){
            val fraction=if(value==null||scale<=0)0f else (kotlin.math.abs(value)/scale).coerceIn(0.0,1.0).toFloat()
            if(fraction>0)Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(tint,RoundedCornerShape(4.dp)))
        }
    }
}
@Composable internal fun ReportComparison(aLabel:String,a:Double?,bLabel:String,b:Double?,unit:String=" R"){
    val scale=maxOf(kotlin.math.abs(a?:0.0),kotlin.math.abs(b?:0.0))
    ReportBar(aLabel,a,scale,a?.let{statTint(it)}?:MaterialTheme.colorScheme.onSurfaceVariant,unit)
    ReportBar(bLabel,b,scale,CoreLightBlue,unit)
}
@Composable internal fun ReportCurve(values:List<Pair<Long,Double>>,label:String,tint:Color=CoreLightBlue){
    if(values.isEmpty())return
    val ordered=values.sortedBy{it.first}
    var net=0.0
    val points=listOf(BalancePoint(ordered.first().first,0.0))+ordered.map{(time,value)->net+=value;BalancePoint(time,net)}
    Text(label,style=MaterialTheme.typography.labelMedium)
    BalanceHistoryChart(points,tint)
}
