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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.*
import java.util.Locale

internal val TradingInset=Color(0xFF101B27)
internal val tradingPages=listOf("control","positions","settings","system")
internal fun tradeMoney(n:Double?):String=n?.takeIf{it.isFinite()}?.let{String.format(Locale.US,"%.2f",it)}?:"—"
internal fun tradeSigned(n:Double?):String=n?.takeIf{it.isFinite()}?.let{(if(it>0)"+" else "")+tradeMoney(it)+" $"}?:"—"

@Composable internal fun TradingNavigation(page:String,onPage:(String)->Unit){
    val labels=listOf("Управление","Позиции","Параметры","Система")
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
        tradingPages.forEachIndexed{i,v->
            val active=page==v
            val tint=if(active)CoreLightBlue else MaterialTheme.colorScheme.onSurfaceVariant
            Surface(onClick={onPage(v)},modifier=Modifier.weight(1f).testTag("trading-"+v),shape=RoundedCornerShape(9.dp),color=if(active)Color(0xFF173C61)else CoreSurface,contentColor=tint,border=BorderStroke(1.dp,if(active)CoreLightBlue else CoreBorder)){
                Column(Modifier.padding(vertical=10.dp,horizontal=2.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Canvas(Modifier.size(24.dp)){
                        val w=size.width;val h=size.height;val stroke=1.8.dp.toPx()
                        fun line(x:Float,y:Float,xx:Float,yy:Float)=drawLine(tint,Offset(w*x,h*y),Offset(w*xx,h*yy),stroke,StrokeCap.Round)
                        when(i){
                            0->for(r in 0..1)for(c in 0..1)drawRect(tint,Offset(w*(.08f+.49f*c),h*(.08f+.49f*r)),Size(w*.34f,h*.34f),style=Stroke(stroke))
                            1->{for(j in 0..2){val x=.18f+j*.32f;val top=.15f+j*.09f;line(x,top,x,.89f);drawRect(tint,Offset(w*(x-.08f),h*(top+.17f)),Size(w*.16f,h*.35f),style=Stroke(stroke))}}
                            2->{for(j in 0..2){val y=.18f+j*.32f;val x=if(j==1).68f else .32f;line(.08f,y,.92f,y);drawCircle(tint,w*.085f,Offset(w*x,h*y))}}
                            else->{line(.05f,.52f,.28f,.52f);line(.28f,.52f,.40f,.12f);line(.40f,.12f,.61f,.88f);line(.61f,.88f,.74f,.52f);line(.74f,.52f,.95f,.52f)}
                        }
                    }
                    Text(labels[i],style=MaterialTheme.typography.labelSmall,fontWeight=FontWeight.SemiBold,textAlign=TextAlign.Center,maxLines=1)
                }
            }
        }
    }
}
@Composable internal fun TradingCard(title:String,glyph:String,content:@Composable ColumnScope.()->Unit){
    CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){TradeGlyph(glyph);Text(title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)}
        content()
    }}
}
@Composable internal fun TradingValue(label:String,value:String,modifier:Modifier=Modifier,tint:Color=MaterialTheme.colorScheme.onSurface){
    Column(modifier.background(TradingInset,RoundedCornerShape(8.dp)).padding(9.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
        Text(label,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold,color=tint)
    }
}
@Composable internal fun TradingCapital(mode:String,balance:Double?,available:Double?,reserved:Double?,pnl:Double?,stale:Boolean=false,actions:@Composable ColumnScope.()->Unit={}){
    TradingCard("Торговый капитал","wallet"){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Баланс счёта",style=MaterialTheme.typography.labelMedium);StatusPill(mode,CoreLightBlue)}
        Text(tradeMoney(balance)+" USDT",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
        if(stale)Text("Снимок устарел · требуется обновление",color=Amber,style=MaterialTheme.typography.labelSmall)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            TradingValue("Доступно",tradeMoney(available)+" $",Modifier.weight(1f))
            TradingValue("Плавающий P&L",tradeSigned(pnl),Modifier.weight(1f),pnl?.let{statTint(it)}?:MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            TradingValue("В позициях",tradeMoney(reserved)+" $",Modifier.weight(1f),CoreLightBlue)
            TradingValue("Equity",tradeMoney(if(balance!=null&&pnl!=null)balance+pnl else null)+" $",Modifier.weight(1f))
        }
        if(balance!=null&&balance>0&&reserved!=null){
            val fraction=(reserved/balance).coerceIn(0.0,1.0)
            TradingBar(fraction,CoreLightBlue)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Маржа "+tradeMoney(reserved)+" $",style=MaterialTheme.typography.labelSmall);Text(String.format(Locale.US,"%.1f%%",reserved/balance*100),style=MaterialTheme.typography.labelSmall)}
        }
        actions()
    }
}
@Composable internal fun TradingBar(fraction:Double,tint:Color){
    Box(Modifier.fillMaxWidth().height(7.dp).background(CoreBorder,RoundedCornerShape(5.dp))){
        if(fraction>0)Box(Modifier.fillMaxWidth(fraction.coerceIn(0.0,1.0).toFloat()).fillMaxHeight().background(tint,RoundedCornerShape(5.dp)))
    }
}
@Composable internal fun TradingProfile(mode:String,policy:RiskPolicy?,count:Int?,minimum:Int?,onSettings:()->Unit){
    TradingCard("Рабочий профиль","layers"){
        val p=policy
        if(p==null)Text("Настройки загружаются",style=MaterialTheme.typography.labelMedium)
        else{
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                TradingValue("Сумма входа",tradeMoney(p.maxNotional)+" $",Modifier.weight(1f))
                TradingValue("Плечо",p.leverage.toString()+"×",Modifier.weight(1f))
                TradingValue("Номинал",tradeMoney(p.maxNotional*p.leverage)+" $",Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                TradingValue("Лимит SL",if(p.maxTradeLoss>0)tradeMoney(p.maxTradeLoss)+" $" else "Не задан",Modifier.weight(1f))
                TradingValue("Цели",if(p.targetCount==0)"Авто" else p.targetCount.toString()+" TP",Modifier.weight(1f))
                TradingValue("Позиций",(count?.toString()?:"—")+"/"+p.maxPositions,Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Дневной лимит убытка",style=MaterialTheme.typography.labelMedium);Text(tradeMoney(p.dailyLoss)+" $",color=Negative,style=MaterialTheme.typography.titleSmall)}
        }
        if(mode!="DEMO")Text("Фильтр качества · "+(minimum?.let{if(it==0)"выключен" else "от "+it+"/100"}?:"нет данных"),style=MaterialTheme.typography.labelMedium,color=CoreLightBlue)
        OutlinedButton(onClick=onSettings,modifier=Modifier.fillMaxWidth()){Text("Изменить параметры  ›")}
    }
}
@Composable internal fun rememberTradingProfile(mode:String,ledger:SqlLedger,read:()->RiskPolicy):Pair<RiskPolicy?,Int?>{
    var p by remember(mode){mutableStateOf<RiskPolicy?>(null)}
    var q by remember(mode){mutableStateOf<Int?>(null)}
    val latestRead by rememberUpdatedState(read)
    LaunchedEffect(mode,ledger){while(isActive){
        try{val result=withContext(Dispatchers.IO){latestRead() to if(mode=="DEMO")null else ledger.qualityMinimum(mode)};p=result.first;q=result.second}
        catch(e:CancellationException){throw e}catch(_:Exception){p=null;q=null}
        delay(2000)
    }}
    return p to q
}
@Composable internal fun TradingPositionSummary(asset:String,side:String,leverage:String,margin:Double?,pnl:Double?,hits:Int?,targetCount:Int?,onOpen:()->Unit){
    Surface(onClick=onOpen,modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(9.dp),color=TradingInset,contentColor=MaterialTheme.colorScheme.onSurface){
        Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                Text(asset,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                StatusPill(side,if(side=="LONG")Positive else Negative)
                Text(tradeSigned(pnl),style=MaterialTheme.typography.titleMedium,color=pnl?.let{statTint(it)}?:MaterialTheme.colorScheme.onSurfaceVariant)
                Text("›",color=CoreLightBlue)
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Маржа "+tradeMoney(margin)+" $ · "+leverage+"×",style=MaterialTheme.typography.labelSmall);Text(if(hits!=null&&targetCount!=null)"TP "+hits+"/"+targetCount else "TP · сверка",style=MaterialTheme.typography.labelSmall)}
            if(hits!=null&&targetCount!=null)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){repeat(targetCount.coerceIn(1,3)){i->Box(Modifier.weight(1f).height(5.dp).background(if(i<hits)Positive else CoreBorder,RoundedCornerShape(3.dp)))}}
        }
    }
}
@Composable internal fun TradingPositionTotals(count:Int?,margin:Double?,pnl:Double?,wins:Int?){
    TradingCard("Открытые позиции","wallet"){
        Text("Суммарный плавающий P&L",style=MaterialTheme.typography.labelMedium)
        Text(tradeSigned(pnl),style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold,color=pnl?.let{statTint(it)}?:MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            TradingValue("Позиций",count?.toString()?:"—",Modifier.weight(1f))
            TradingValue("Маржа",tradeMoney(margin)+" $",Modifier.weight(1f))
            TradingValue("В плюс",if(wins!=null&&count!=null)wins.toString()+"/"+count else "—",Modifier.weight(1f))
        }
    }
}
@Composable internal fun TradingReadiness(checks:List<Pair<String,Boolean?>>){
    TradingCard("Готовность системы","timeline"){
        val n=checks.count{it.second==true}
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            Box(Modifier.size(88.dp),contentAlignment=Alignment.Center){
                Canvas(Modifier.fillMaxSize().padding(4.dp)){val stroke=7.dp.toPx();drawCircle(CoreBorder,style=Stroke(stroke));drawArc(if(n==checks.size)Positive else Amber,-90f,360f*n/checks.size.coerceAtLeast(1),false,style=Stroke(stroke,cap=StrokeCap.Round))}
                Column(horizontalAlignment=Alignment.CenterHorizontally){Text(n.toString()+"/"+checks.size,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold);Text("проверок",style=MaterialTheme.typography.labelSmall)}
            }
            Column(Modifier.weight(1f)){Text(if(n==checks.size)"Проверки пройдены" else "Требуется проверка",style=MaterialTheme.typography.titleMedium,color=if(n==checks.size)Positive else Amber);Text("Не является разрешением новых входов",style=MaterialTheme.typography.labelSmall)}
        }
        checks.forEach{(label,ok)->Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(if(ok==true)"✓" else "○",color=if(ok==true)Positive else Amber);Spacer(Modifier.width(8.dp));Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodySmall);Text(if(ok==true)"Работает" else if(ok==false)"Ожидание" else "Нет данных",color=if(ok==true)Positive else Amber,style=MaterialTheme.typography.labelSmall)}}
    }
}

/** Milestones, not a price-distance chart. Only confirmed completed targets are coloured. */
@Composable internal fun PositionPlanTrack(hits:Int,count:Int,stage:Int){
    val labels=listOf("SL","Вход")+(1..count.coerceIn(1,3)).map{"TP"+it}
    val colors=labels.indices.map{i->when{ i==0->Negative;i==1->CoreLightBlue;i-1<=hits->Positive;else->CoreBorder}}
    Canvas(Modifier.fillMaxWidth().height(22.dp)){
        val pad=size.width/labels.size/2
        val step=(size.width-2*pad)/(labels.size-1)
        val y=size.height/2
        drawLine(CoreBorder,Offset(pad,y),Offset(size.width-pad,y),5.dp.toPx(),StrokeCap.Round)
        drawLine(CoreLightBlue,Offset(pad,y),Offset(pad+step*(1+hits.coerceIn(0,count.coerceIn(1,3))),y),3.dp.toPx(),StrokeCap.Round)
        colors.forEachIndexed{i,c->drawCircle(c,5.dp.toPx(),Offset(pad+i*step,y))}
    }
    Row(Modifier.fillMaxWidth()){labels.forEachIndexed{i,label->Text(label,Modifier.weight(1f),textAlign=TextAlign.Center,style=MaterialTheme.typography.labelSmall,color=if(i==0)Negative else if(i==1)CoreLightBlue else if(i-1<=hits)Positive else MaterialTheme.colorScheme.onSurfaceVariant)}}
    Text(if(stage>=2)"Защита · TP1" else if(stage>=1)"Защита · безубыток" else "Защита · исходный SL",style=MaterialTheme.typography.labelSmall)
}
