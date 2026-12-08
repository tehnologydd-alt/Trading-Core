package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import core.*
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

internal data class VirtualChartBudget(val account:PaperAccount,val policy:RiskPolicy,val dailyNet:Double=0.0,val checkedAt:Long=0L)
internal data class ChartLevel(val label:String,val price:Double,val net:BigDecimal?=null,val detail:String?=null){
    fun ink(entry:Color)=when{label=="SL"->Negative;label.startsWith("TP")->Positive;else->entry}
}
internal data class ForecastChartPlan(val caption:String,val entry:Double,val stop:Double,val levels:List<ChartLevel>,val model:Boolean)
private fun decimal(n:Double)=BigDecimal.valueOf(n)
private fun displayNet(n:BigDecimal?):String{
    if(n==null)return "—"
    val rounded=n.setScale(6,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    return (if(n.signum()>0&&rounded!="0")"+" else "")+rounded+" $"
}
internal fun forecastChartPlan(f:TrackedForecast,info:ForecastExecution?,source:String,now:Long=System.currentTimeMillis(),rules:VirtualSymbolRules?=null):ForecastChartPlan{
    val c=f.candidate
    val long=c.key.side==Side.LONG
    fun plan(entry:Double,stop:Double,prices:List<Double>,q:List<Double>?,fee:Double?,caption:String,model:Boolean,labels:List<String> = prices.indices.map{"TP"+(it+1)}):ForecastChartPlan{
        val est=if(q!=null&&fee!=null)runCatching{TradeEstimate.calculate(long,decimal(entry),decimal(stop),q.map(::decimal),prices.map(::decimal),decimal(fee))}.getOrNull()else null
        val quantity=q?.sum()?.takeIf{it.isFinite()&&it>0}?.let{(if(model)"≈ " else "")+decimal(it).setScale(8,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()+" "+c.key.asset.removeSuffix("USDT")}
        return ForecastChartPlan(caption,entry,stop,listOf(ChartLevel("Вход",entry,detail=quantity),ChartLevel("SL",stop,est?.stopNet))+prices.mapIndexed{i,p->ChartLevel(labels.getOrElse(i){"TP"+(i+1)},p,est?.targets?.getOrNull(i)?.net)},model)
    }
    val note=" · TP: часть позиции, SL: весь исходный объём · оценка с комиссиями, без funding"
    if(source=="VIRTUAL"){
        val p=info?.paper
        if(p!=null){
            val selected=c.targets.mapIndexedNotNull{i,t->p.targetQuantity(i).takeIf{it>0}?.let{Triple(i,t,it)}}
            if(selected.isNotEmpty())return plan(p.entry,c.invalidation,selected.map{it.second},selected.map{it.third},p.feeRate,"VIRTUAL · сохранённый исходный план"+note,false,selected.map{"TP"+(it.first+1)})
        }
        val b=info?.virtualPreview
        val retry=VirtualEntryWindow.visibleResult(f,info?.virtualEntry,now)
        if(b!=null&&(f.status==ForecastStatus.WAITING||retry==VirtualEntryResult.WAITING_RETRY&&VirtualEntryWindow.active(f,now))){
            if(b.policy.sizing==PositionSizing.AMOUNT){
                val preview=AmountCalculator.preview(c,b.policy,rules,BigDecimal("0.0005"))
                if(preview!=null)return plan(preview.entry.toDouble(),preview.stop.toDouble(),preview.prices.map{it.toDouble()},preview.quantities.map{it.toDouble()},.0005,"VIRTUAL · предварительный план"+(if(preview.filtersChecked)"" else " · без фильтров")+note,true)
                return plan(c.referencePrice,c.invalidation,c.targets,null,null,"VIRTUAL · нет прибыльного плана TP",true)
            }
            val ep=c.referencePrice;val stop=c.invalidation;val fee=.0005
            val risk=abs(ep-stop)+fee*(ep+stop)
            val requested=b.policy.maxNotional*b.policy.leverage/ep
            val cap=minOf(requested,if(b.policy.sizing==PositionSizing.AMOUNT)Double.POSITIVE_INFINITY else b.account.balance*b.policy.riskPercent/100/risk,b.account.available/(ep*(1.0/b.policy.leverage+fee)))
            if(b.policy.sizing.exact&&cap+1e-9<requested)return plan(ep,stop,c.targets,null,null,"VIRTUAL · фиксированная маржа не проходит предварительный риск или баланс",true)
            val quantity=if(b.policy.sizing.exact)requested else cap
            val n=if(b.policy.targetCount==0)3 else b.policy.targetCount
            if(quantity.isFinite()&&quantity>0&&risk>0)return plan(ep,stop,c.targets.take(n),List(n){quantity/n},fee,"VIRTUAL · предварительно, без фильтров объёма и ликвидности"+(if(b.policy.targetCount==0)" · Авто: условно 3 TP" else "")+note,true)
        }
    }
    if(source=="LIVE"){
        val s=info?.live?.state
        val p=s?.plan?:info?.liveTest
        if(p!=null){
            val allocated=s?.allocation.orEmpty()
            val quantities=if(allocated.isNotEmpty())allocated.map{it.qty.toDouble()}else if(s!=null&&s.filled.signum()>0)null else p.quantities.map{it.toDouble()}
            val prices=if(allocated.isNotEmpty())allocated.map{it.price.toDouble()}else p.targets.map{it.toDouble()}
            return plan((s?.average?:p.entry).toDouble(),p.stop.toDouble(),prices,quantities,p.fee.toDouble(),(if(s==null)"LIVE · тестовый план, не сделка" else if(allocated.isEmpty()&&s.filled.signum()>0)"LIVE · фактический объём TP ещё не подтверждён" else if(s.filled.signum()==0)"LIVE · план, вход не исполнен" else "LIVE · исходный план")+note,s==null||s.filled.signum()==0)
        }
    }
    if(source=="DEMO"){
        val s=info?.demo
        if(s!=null){
            val e=(s.optString("avgPrice").toDoubleOrNull()?:s.optString("entry").toDoubleOrNull())?.takeIf{it.isFinite()&&it>0}
            val stop=s.optString("stop").toDoubleOrNull()?.takeIf{it.isFinite()&&it>0}
            val rows=s.optJSONArray("plan")
            val originals=s.optJSONArray("targets")
            val pair=if(rows==null)emptyList()else (0 until rows.length()).mapNotNull{i->
                val j=rows.optJSONObject(i)?:return@mapNotNull null
                val px=j.optString("p").toDoubleOrNull()?.takeIf{it.isFinite()&&it>0}?:return@mapNotNull null
                val q=j.optString("q").toDoubleOrNull()?.takeIf{it.isFinite()&&it>0}?:return@mapNotNull null
                px to q
            }
            val fee=s.optString("feeRate").toDoubleOrNull()?.takeIf{it.isFinite()&&it>=0}
            if(e!=null&&stop!=null&&pair.isNotEmpty()&&pair.size==rows?.length()){
                val labels=pair.map{(px,_)->val idx=(0 until (originals?.length()?:0)).firstOrNull{i->originals?.optString(i)?.toDoubleOrNull()==px};if(idx==null)"Цель" else "TP"+(idx+1)}
                return plan(e,stop,pair.map{it.first},pair.map{it.second},fee,"DEMO · исходный план"+note,false,labels)
            }
        }
    }
    val profile=when(source){"VIRTUAL"->info?.virtualPreview?.policy;"DEMO"->info?.demoPolicy;else->info?.livePolicy}
    if(f.open&&profile?.sizing?.exact==true){
        val preview=AmountCalculator.preview(c,profile,rules,BigDecimal("0.0005"))
        if(preview!=null)return plan(preview.entry.toDouble(),preview.stop.toDouble(),preview.prices.map{it.toDouble()},preview.quantities.map{it.toDouble()},.0005,source+" · предварительный план"+(if(preview.filtersChecked)"" else " · без фильтров")+note,true)
    }
    return plan(c.referencePrice,c.invalidation,c.targets,null,null,source+" · уровни прогноза, нет рассчитанного объёма / комиссии",true)
}
internal fun DrawScope.chartPlotWidth()=(size.width-minOf(120.dp.toPx(),size.width*.42f)).coerceAtLeast(1f)
internal fun DrawScope.drawChartLabels(levels:List<ChartLevel>,plot:Float,entry:Color,y:(Double)->Float){
    if(levels.isEmpty())return
    val ordered=levels.sortedBy{y(it.price)}
    val spacing=minOf(37.dp.toPx(),size.height/(ordered.size+1))
    val half=spacing/2
    val centers=FloatArray(ordered.size)
    ordered.forEachIndexed{i,l->centers[i]=maxOf(y(l.price).coerceIn(half,size.height-half),if(i==0)half else centers[i-1]+spacing)}
    centers[centers.lastIndex]=minOf(centers.last(),size.height-half)
    for(i in centers.lastIndex-1 downTo 0)centers[i]=minOf(centers[i],centers[i+1]-spacing)
    val canvas=drawContext.canvas.nativeCanvas
    val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{typeface=android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.BOLD)}
    val width=size.width-plot-7.dp.toPx()
    val x=plot+5.dp.toPx()
    fun drawLabel(text:String,baseline:Float,ink:Color,font:Float){
        paint.color=ink.toArgb();paint.textSize=font
        if(paint.measureText(text)>width)paint.textSize=font*(width/paint.measureText(text)).coerceIn(.55f,1f)
        canvas.drawText(text,x,baseline,paint)
    }
    ordered.forEachIndexed{i,l->
        val center=centers[i];val ink=l.ink(entry)
        drawLine(ink.copy(alpha=.7f),Offset(plot,y(l.price)),Offset(x-1.dp.toPx(),center),1.dp.toPx())
        drawRect(Color(0xFF192838),Offset(x-2.dp.toPx(),center-half+1.dp.toPx()),Size((size.width-x+2.dp.toPx()).coerceAtLeast(0f),spacing-2.dp.toPx()))
        drawLabel(l.label+" "+price(l.price),center-2.dp.toPx(),ink,11.sp.toPx())
        val netInk=when{l.net==null->Color(0xFFB8CDDF);l.net.signum()<0->Negative;else->Positive}
        drawLabel(if(l.label=="Вход")l.detail?:"USDT" else displayNet(l.net),center+11.dp.toPx(),netInk,10.sp.toPx())
    }
}
@Composable internal fun ChartLevelFallback(plan:ForecastChartPlan){
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
        plan.levels.forEach{l->
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text(l.label,Modifier.weight(.8f),color=l.ink(MaterialTheme.colorScheme.primary),style=MaterialTheme.typography.labelMedium)
                Text(price(l.price),Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
                Text(if(l.label=="Вход")l.detail?:"—" else displayNet(l.net),color=if(l.net==null)MaterialTheme.colorScheme.onSurfaceVariant else if(l.net.signum()<0)Negative else Positive,style=MaterialTheme.typography.labelMedium)
            }
        }
    }
}
