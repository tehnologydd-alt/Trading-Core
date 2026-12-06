package mobile.trading

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal data class VisualCycle(val plan:LiveOrderPlan,val record:LiveCycleRecord?,val targets:Map<String,LiveJournalRow>,val settlement:JSONObject?,val checked:Long,val testedAt:Long?=null){
    fun quantities()=record?.state?.allocation?.takeIf{it.isNotEmpty()}?.map{it.qty}?:plan.quantities
    fun prices()=record?.state?.allocation?.takeIf{it.isNotEmpty()}?.map{it.price}?:plan.targets
    fun entry()=record?.state?.average?:plan.entry
    fun estimate()=runCatching{TradeEstimate.calculate(plan.side=="BUY",entry(),plan.stop,quantities(),prices(),plan.fee)}.getOrNull()
    fun label()=plan.symbol+" · "+when{
        record==null->"Тестовый план · не сделка"+(testedAt?.let{" · "+SimpleDateFormat("dd.MM HH:mm",Locale.getDefault()).format(Date(it))}?:"")
        record.state.phase==LiveCyclePhase.READY->"Подготовленный план · вход не отправлен"
        record.state.phase==LiveCyclePhase.DONE->"Последний закрытый цикл"
        else->"Активный цикл · исходный план"
    }
}
@Composable internal fun rememberLiveVisualCycle(context:Context,account:String):Pair<VisualCycle?,Boolean>{
    var data by remember(account){mutableStateOf<VisualCycle?>(null)}
    var error by remember(account){mutableStateOf(false)}
    LaunchedEffect(account){
        if(account.isBlank())return@LaunchedEffect
        while(isActive){
            try{
                data=withContext(Dispatchers.IO){
                    LiveCycleDb(context).use{db->
                        val active=db.active().singleOrNull{it.account==account}
                        val last=active?:db.latest(account).firstOrNull()
                        val latest=if(active==null)LiveValidationJournal(context).use{it.latestAcceptedPlan(account)} else null
                        val now=System.currentTimeMillis()
                        val useTest=active==null&&latest!=null&&(last==null||(last.state.plan.signal!=latest.first.signal&&latest.second>db.updatedAt(last)))
                        if(useTest&&latest!=null)VisualCycle(latest.first,null,emptyMap(),null,now,latest.second)
                        else last?.let{r->
                            VisualCycle(r.state.plan,r,LiveOrderJournal(context).use{it.cycleTargets(r)},db.settlements(account)[r.state.plan.signal],now)
                        }
                    }
                }
                error=false
            }catch(e:CancellationException){throw e}catch(_:Exception){data=null;error=true}
            delay(3000)
        }
    }
    return data to error
}
@Composable internal fun LiveVisualCyclePanel(item:VisualCycle?,error:Boolean,count:Int){
    if(item==null){
        EmptyTradeEstimate(count,if(error)"Не удалось прочитать план" else "Нет рассчитанной сделки · выполните проверку готовности прогноза")
        EmptyLiveProgress(count)
    }else{
        TradeEstimatePanel(item.plan.side=="BUY",item.entry(),item.plan.stop,item.quantities(),item.prices(),item.plan.fee)
        val r=item.record
        if(r!=null)LiveProgressVisual(r.state,item.targets,item.checked,item.settlement)
        else EmptyLiveProgress(item.plan.targets.size)
    }
    Text("Расчёты оценочные, без funding и проскальзывания. Исполнения подтверждаются биржей.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}
@Composable private fun EmptyLiveProgress(count:Int){
    TradeVisualCard("Сопровождение позиции"){
        val n=if(count in 1..3)count else 3
        val names=buildList{
            add("Вход исполнен");add("Stop Loss установлен");add("Цели размещены")
            repeat(n){i->add("TP"+(i+1)+" исполнен");if(i<n-1)add(if(i==0)"SL перенесён в безубыток" else "SL перенесён на TP1")}
        }
        names.forEach{label->
            Row(Modifier.fillMaxWidth().heightIn(min=26.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Text("○",color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.titleMedium)
                Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                Text("—",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text("Нет подтверждённого входа LIVE",style=MaterialTheme.typography.labelSmall,color=Amber)
    }
}
@Composable internal fun LiveProgressVisual(s:LiveCycleState,targets:Map<String,LiveJournalRow>,now:Long,settlement:JSONObject?){
    TradeVisualCard("Сопровождение позиции"){
        fun time(ms:Long?):String=ms?.takeIf{it>0}?.let{SimpleDateFormat("HH:mm:ss",Locale.getDefault()).format(Date(it))}?:"—"
        @Composable fun step(title:String,detail:String,done:Boolean,at:Long?=null,last:Boolean=false){
            val ink=if(done)Positive else MaterialTheme.colorScheme.onSurfaceVariant
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Canvas(Modifier.width(23.dp).height(34.dp)){
                    val c=Offset(size.width/2,10.dp.toPx());val radius=8.dp.toPx()
                    if(!last)drawLine(ink.copy(alpha=.35f),Offset(c.x,c.y+radius),Offset(c.x,size.height),2.dp.toPx(),StrokeCap.Round)
                    if(done){
                        drawCircle(ink,radius,c)
                        val check=ColorForCheck
                        drawLine(check,Offset(c.x-radius*.45f,c.y),Offset(c.x-radius*.1f,c.y+radius*.35f),1.8.dp.toPx(),StrokeCap.Round)
                        drawLine(check,Offset(c.x-radius*.1f,c.y+radius*.35f),Offset(c.x+radius*.5f,c.y-radius*.4f),1.8.dp.toPx(),StrokeCap.Round)
                    }else drawCircle(ink.copy(alpha=.7f),radius,c,style=androidx.compose.ui.graphics.drawscope.Stroke(1.6.dp.toPx()))
                }
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
                    Text(title,style=MaterialTheme.typography.bodySmall,color=if(done)MaterialTheme.colorScheme.onSurface else ink)
                    Text(detail,style=MaterialTheme.typography.labelSmall,color=ink)
                }
                Text(time(at),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant,textAlign=TextAlign.End)
            }
        }
        step("Вход исполнен",if(s.filled.signum()>0)"Объём "+s.filled.toPlainString() else "Нет подтверждённого исполнения",s.filled.signum()>0)
        step("Stop Loss установлен",s.activePrice?.let{"Последний подтверждённый уровень "+it.toPlainString()}?:"Нет подтверждения",s.activeStop!=null&&s.activePrice!=null)
        val rows=s.allocation.mapIndexed{i,t->
            targets[s.child("t"+i)]?.takeIf{r->
                val v=r.value
                v.symbol==s.plan.symbol&&v.clientId==s.child("t"+i)&&v.side==s.opposite&&v.positionSide=="BOTH"&&v.reduceOnly&&v.quantity.compareTo(t.qty)==0
            }
        }
        val allPlaced=rows.isNotEmpty()&&rows.all{it?.value?.status in setOf("NEW","PARTIALLY_FILLED","FILLED")}
        step("Цели размещены",if(s.allocation.isEmpty())"Фактический план ещё не подтверждён" else rows.count{it?.value?.status in setOf("NEW","PARTIALLY_FILLED","FILLED")}.toString()+" / "+rows.size+" · по последним ответам",allPlaced)
        rows.forEachIndexed{i,row->
            val t=s.allocation[i]
            val v=row?.value
            val filled=v?.let{it.status=="FILLED"&&it.executed.compareTo(t.qty)==0}==true
            val fresh=row!=null&&now-row.checked in 0..30_000
            val detail=when{
                v==null->"Нет подтверждения"
                filled->"Исполнено "+v.executed.toPlainString()+" / "+t.qty.toPlainString()
                !fresh->"Последний статус: "+v.status+" · устарел"
                else->v.status+" · "+v.executed.toPlainString()+" / "+t.qty.toPlainString()
            }
            step("TP"+(i+1)+" · "+t.price.stripTrailingZeros().toPlainString(),detail,filled,if(filled)v?.updated else null)
            if(i<rows.lastIndex&&i<2)step(if(i==0)"SL в безубыток" else "SL на TP1",if(s.stage>=i+1)"Ступень подтверждена в цикле" else "Ожидание подтверждения",s.stage>=i+1)
        }
        val verified=settlement?.optString("status")=="VERIFIED"
        step("Финансовая сверка",if(verified)"Чистый результат "+settlement?.optString("net")+" USDT" else "Результат ещё не подтверждён",verified,if(verified)settlement?.optLong("closed") else null,true)
        Text("Последние сохранённые подтверждения, не гарантия текущего состояния ордеров. Время показано только при наличии биржевой отметки. ",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
private val ColorForCheck=androidx.compose.ui.graphics.Color(0xFF09261E)
