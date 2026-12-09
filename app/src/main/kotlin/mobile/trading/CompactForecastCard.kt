package mobile.trading

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import core.*

/** List summary only: forecast levels and TP touches are not execution evidence. */
@Composable internal fun CompactForecastCard(f:TrackedForecast,execution:ForecastExecution?,now:Long,marked:Boolean=false,onMark:(()->Unit)?=null,onDetails:()->Unit){
    val c=f.candidate
    val source=AccountEnvironment.forForecast(c.id).name
    val status=when(f.status){
        ForecastStatus.WAITING->"Ожидает входа"
        ForecastStatus.ACTIVE->if(f.hits>0)"TP"+f.hits+" · активен" else "Активен"
        ForecastStatus.TARGETS->"Цели достигнуты"
        ForecastStatus.STOP->if(f.hits>0)"Частично / SL" else "SL"
        ForecastStatus.EXPIRED->"Срок истёк"
        ForecastStatus.CANCELLED->"Отменён"
        ForecastStatus.UNVERIFIED->"Не подтверждён"
    }
    val color=when(f.status){
        ForecastStatus.TARGETS->Positive
        ForecastStatus.STOP->if(f.hits>0)Amber else Negative
        ForecastStatus.WAITING,ForecastStatus.ACTIVE->CoreLightBlue
        else->MaterialTheme.colorScheme.onSurfaceVariant
    }
    val decision=execution?.qualityDecision
    val quality=execution?.compactQuality
    val score=if(decision!=null)decision.score else quality?.score
    val preliminary=decision==null&&quality?.preliminary==true
    val scoreText=if(score==null)"—" else score.toString()+"/100"+if(preliminary)"*" else ""
    val muted=MaterialTheme.colorScheme.onSurfaceVariant
    val p=execution?.paper
    val control=execution?.qualityControl
    val v=when{
        execution==null->"Загрузка" to muted
        p?.status==PaperStatus.OPEN->"Открыта" to Positive
        p?.status==PaperStatus.CLOSED->"Закрыта" to muted
        p?.status==PaperStatus.UNVERIFIED->"Сверка" to Amber
        control?.status==PaperStatus.OPEN->"Контроль" to CoreLightBlue
        control?.status==PaperStatus.CLOSED->"Контр. закрыт" to CoreLightBlue
        control?.status==PaperStatus.UNVERIFIED->"Контр. сверка" to Amber
        execution.virtualEntry==VirtualEntryResult.SHADOW_OPENED->"Теневой тест" to CoreLightBlue
        execution.virtualEntry==VirtualEntryResult.WAITING_RETRY&&VirtualEntryWindow.active(f,now)->"Ожидание" to Amber
        decision?.virtualAllowed==false->"Не допущен" to Amber
        else->"Нет входа" to muted
    }
    val live=execution?.live?.state
    val l=when{
        execution==null->"Загрузка" to muted
        live?.phase==LiveCyclePhase.REVIEW->"Сверка" to Amber
        live?.phase==LiveCyclePhase.DONE->if(live.filled.signum()>0)"Закрыта" to muted else "Без сделки" to muted
        live?.phase==LiveCyclePhase.READY->"Не отправлен" to muted
        live?.phase==LiveCyclePhase.ENTRY_PENDING->"Сверка входа" to Amber
        live?.phase==LiveCyclePhase.CLEANUP->"Сверка выхода" to Amber
        live!=null&&live.filled.signum()>0->"Исполнен" to Positive
        live!=null->"Сверка" to Amber
        decision?.liveAllowed==false->"Авто: отказ" to Amber
        else->"Нет входа" to muted
    }
    val demo=execution?.demo
    val demoFilled=demo?.optString("filled")?.toBigDecimalOrNull()?.signum()==1
    val demoFresh=demo?.optLong("positionCheckedAt",0)?.let{it>0&&now-it in 0..30_000L}==true
    val demoOpen=demoFresh&&demo?.optString("remaining")?.toBigDecimalOrNull()?.signum()==1
    val d=when{
        execution==null->"Загрузка" to muted
        demo==null->"Нет входа" to muted
        demo.optString("phase")=="DONE"->if(demoFilled)"Цикл завершён" to muted else "Без сделки" to muted
        demoOpen->"Открыта" to Positive
        demoFilled->"Исполнен" to Amber
        else->"Сверка" to Amber
    }
    CoreFrame(Modifier.fillMaxWidth().testTag("forecast-"+c.id).clickable(onClick=onDetails)){
        Column(Modifier.padding(horizontal=10.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Column(Modifier.weight(1f)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text(c.key.asset,modifier=Modifier.weight(1f,fill=false),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                        if(onMark!=null)ForecastStar(c.id,marked,onMark)
                    }
                    Text(source+" · M"+c.key.timeframeMs/60000+" · "+setupLabel(c.key.setup),style=MaterialTheme.typography.labelSmall,color=muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                StatusPill(c.key.side.name,if(c.key.side==Side.LONG)Positive else Negative)
                if(source=="LIVE")Column(horizontalAlignment=Alignment.End){
                    Text(scoreText,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold,color=if(preliminary||score==null)Amber else CoreLightBlue)
                    Text(if(preliminary)"Предв. оценка" else if(decision!=null)"На входе" else "Качество",style=MaterialTheme.typography.labelSmall,color=muted)
                }
                Text("›",style=MaterialTheme.typography.titleLarge,color=CoreLightBlue)
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                Text(status,color=color,style=MaterialTheme.typography.labelMedium,modifier=Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(java.text.SimpleDateFormat("dd.MM HH:mm",java.util.Locale.getDefault()).format(java.util.Date(f.publishedAt)),style=MaterialTheme.typography.labelSmall,color=muted)
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                CompactMode("VIRTUAL",v,Modifier.weight(1f))
                CompactMode("LIVE",l,Modifier.weight(1f))
                CompactMode("DEMO",d,Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                CompactLevel("Вход",f.entry?:c.referencePrice,muted,Modifier.weight(1f))
                CompactLevel("SL",c.invalidation,Negative,Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                c.targets.forEachIndexed{i,level->
                    val hit=f.hits>i
                    CompactLevel("TP"+(i+1)+(if(hit)" ✓" else ""),level,if(hit)Positive else muted,Modifier.weight(1f))
                }
            }
        }
    }
}
@Composable private fun CompactMode(name:String,state:Pair<String,Color>,modifier:Modifier){
    Column(modifier.background(state.second.copy(alpha=0.10f),RoundedCornerShape(6.dp)).padding(horizontal=5.dp,vertical=4.dp)){
        Text(name,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1)
        Text(state.first,style=MaterialTheme.typography.labelSmall,fontWeight=FontWeight.SemiBold,color=state.second,maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}
@Composable private fun CompactLevel(label:String,value:Double,color:Color,modifier:Modifier){
    Row(modifier,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(3.dp)){
        Text(label,style=MaterialTheme.typography.labelSmall,color=color,maxLines=1)
        Text(price(value),style=MaterialTheme.typography.labelSmall,color=color,maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}

/** Independent click target inside the forecast card; it must not open details. */
@Composable internal fun ForecastStar(id:String,marked:Boolean,onMark:()->Unit){
    IconButton(onClick=onMark,modifier=Modifier.size(32.dp).testTag("forecast-star-"+id).semantics{
        contentDescription=if(marked)"Снять отметку" else "Отметить прогноз"
        selected=marked
    }){
        Text(if(marked)"★" else "☆",fontSize=24.sp,color=if(marked)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
