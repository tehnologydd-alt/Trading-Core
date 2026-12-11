package mobile.trading

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.*
import kotlin.math.roundToInt

internal data class PreEntryIssue(val asset:String,val id:String,val reason:String,val entryAudit:String)
internal data class PreEntryCheckpoint(val evaluated:Long,val sample:Int,val sourceSeq:Long,val fit:AdaptiveFit)
internal data class PreEntryProfile(val created:Long,val reviewed:Long,val weights:List<Double>,val stage:DeploymentStage,val samples:Int)
internal data class PreEntryScore(val measured:Long,val profileCreated:Long,val stage:DeploymentStage,val baseline:Double,val trial:Double,val effective:Double)
internal data class PreEntryStudy(val setup:String,val tf:Long,val version:String,val counts:Map<String,Int>,val sample:Int,val fit:AdaptiveFit,val issues:List<PreEntryIssue>,val evaluated:Long=0L,val sourceSeq:Long=0L,val profile:PreEntryProfile?=null,val forward:DeploymentDecision?=null,val renewal:Int=0)
private fun preEntryReason(reason:String)=when(reason){
    "WAITING"->"Ожидает исполнения"
    "NO_EXECUTION"->"Нет виртуальной позиции"
    "OPEN"->"Позиция открыта"
    "UNVERIFIED"->"Закрытие не подтверждено"
    "FUNDING"->"Ожидается сверка funding"
    "UNVERIFIED_FUNDING"->"Funding окончательно не подтверждён"
    "LEGACY_EXECUTION"->"Архив прежнего исполнения"
    "NO_RESULT"->"Нет проверенного финансового результата"
    "NOT_YET"->"Результат ещё недоступен"
    "NO_MEASUREMENT"->"Нет сохранённого измерения"
    "LEGACY_MODEL"->"Несовместимая версия оценки"
    "NO_ENTRY_TIME"->"Нет времени входа"
    "ARCHIVE_CURRENT"->"Архивный полный снимок: версия захвата неизвестна"
    "NO_FULL_PREENTRY"->"Нет полного предвходового снимка"
    "INVALID_TIME"->"Снимок вне допустимого окна или нарушена хронология"
    "ELIGIBLE"->"Пригодно"
    else->reason
}
@Composable private fun PreEntryReadiness(rows:List<PreEntryStudy>){
    var expanded by remember{mutableStateOf(false)}
    Text("Предвходовые снимки · отдельное обучение",style=MaterialTheme.typography.titleSmall)
    Text("Последний полный снимок до входа, не старше 30 с на момент входа модели. Только подтверждённые рабочие VIRTUAL-результаты. Исходная оценка не заменяется.",style=MaterialTheme.typography.labelSmall)
    if(rows.isEmpty())Text("Нет рабочих прогнозов",color=Amber,style=MaterialTheme.typography.labelSmall)
    rows.forEach{r->
        Text("TF "+r.tf/60_000+"м · "+r.version,style=MaterialTheme.typography.labelSmall)
        Text("Пригодно сейчас: "+(r.counts["ELIGIBLE"]?:0)+" · последняя выборка (до 240): "+r.sample,style=MaterialTheme.typography.bodySmall)
        Text(if(r.evaluated==0L)"Фоновый расчёт ещё не выполнен" else "Последний фоновый расчёт: "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(r.evaluated)),color=if(r.evaluated==0L)Amber else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelSmall)
        Text("Обучение: "+r.fit.training+" / 60",style=MaterialTheme.typography.labelSmall)
        LinearProgressIndicator(progress={(r.fit.training/60f).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
        Text("Историческая проверка: "+r.fit.validation+" / 40",style=MaterialTheme.typography.labelSmall)
        LinearProgressIndicator(progress={(r.fit.validation/40f).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
        Text(adaptiveReason(r.fit.reason),color=if(r.fit.accepted)Positive else Amber,style=MaterialTheme.typography.labelSmall)
        if(r.fit.accepted){
            Text("Контрольные веса: "+r.fit.weights.joinToString(" / "){String.format(java.util.Locale.US,"%.1f%%",it*100)},style=MaterialTheme.typography.labelSmall)
            Text("Корреляция с net R: "+(r.fit.baselineCorrelation?.let{price(it)}?:"—")+" → "+(r.fit.trialCorrelation?.let{price(it)}?:"—"),style=MaterialTheme.typography.labelSmall)
        }
        val p=r.profile
        Text("Последующая проверка: "+(p?.samples?:0)+" / 60",style=MaterialTheme.typography.labelSmall)
        LinearProgressIndicator(progress={((p?.samples?:0)/60f).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
        Text(p?.let{deploymentLabel(it.stage)}?:"Исходные веса · профиль ещё не принят",color=if(p?.stage==DeploymentStage.ACTIVE)Positive else Amber,style=MaterialTheme.typography.bodySmall)
        if(p!=null){
            Text("Зафиксированные веса: "+p.weights.joinToString(" / "){String.format(java.util.Locale.US,"%.1f%%",it*100)},style=MaterialTheme.typography.labelSmall)
            Text("Профиль от "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(p.created)),style=MaterialTheme.typography.labelSmall)
        }
        r.counts.filterKeys{it!="ELIGIBLE"}.toList().sortedByDescending{it.second}.forEach{(reason,n)->
            Text(preEntryReason(reason)+": "+n,style=MaterialTheme.typography.labelSmall)
        }
    }
    OutlinedButton(onClick={expanded=!expanded},modifier=Modifier.fillMaxWidth()){Text(if(expanded)"Скрыть причины исключений" else "Причины исключений по прогнозам")}
    if(expanded)rows.forEach{r->
        Text("TF "+r.tf/60_000+"м · "+r.version+" · последние 20",style=MaterialTheme.typography.labelSmall)
        if(r.issues.isEmpty())Text("Нет исключённых завершённых записей",style=MaterialTheme.typography.labelSmall)
        r.issues.forEach{i->
            Text(i.asset+" · "+preEntryReason(i.reason),style=MaterialTheme.typography.bodySmall)
            Text(i.id+(if(i.entryAudit.isBlank())"" else " · сохранённый статус входа: "+i.entryAudit),style=MaterialTheme.typography.labelSmall)
        }
    }
    Text("Профиль включается для предвходовой оценки после двух последовательных проверок по 30 сделок; при ухудшении возвращаются исходные веса. Допуск и исполнение не изменяются.",style=MaterialTheme.typography.labelSmall)
}
internal data class TrainingProgress(val setup:String,val tf:Long,val version:String,val measured:Int,val complete:Int,val verified:Int,val fit:AdaptiveFit)
internal data class VariantReview(val setup:String,val tf:Long,val version:String,val variant:String,val review:PairReview)
@Composable private fun TrainingReadiness(rows:List<TrainingProgress>){
    Text("Готовность адаптации · исполнение v3",style=MaterialTheme.typography.titleSmall)
    if(rows.isEmpty())Text("Нет сохранённых измерений v2",color=Amber,style=MaterialTheme.typography.labelSmall)
    rows.forEach{p->
        Text("TF "+p.tf/60_000+"м · версия сигнала "+p.version,style=MaterialTheme.typography.labelSmall)
        Text("Рабочих измерений: "+p.measured+" · полных: "+p.complete+" · закрытых с полным баллом: "+p.verified,style=MaterialTheme.typography.labelSmall)
        Text("Обучение: "+p.fit.training+" / 60",style=MaterialTheme.typography.labelSmall)
        LinearProgressIndicator(progress={ (p.fit.training/60f).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
        Text("Историческая проверка: "+p.fit.validation+" / 40",style=MaterialTheme.typography.labelSmall)
        LinearProgressIndicator(progress={ (p.fit.validation/40f).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
        Text(adaptiveReason(p.fit.reason),style=MaterialTheme.typography.labelSmall,color=if(p.fit.accepted)Positive else Amber)
        Text("Расчёт готовности на текущих данных; действующий профиль отдельно в деталях. Для обучения используются только полные снимки при публикации.",style=MaterialTheme.typography.labelSmall)
    }
}
@Composable private fun VariantReadiness(rows:List<VariantReview>){
    Text("Проверка вариантов · вся история",style=MaterialTheme.typography.titleSmall)
    if(rows.isEmpty())Text("Нет сохранённых пар исполнения",color=Amber,style=MaterialTheme.typography.labelSmall)
    rows.forEach{v->
        val r=v.review
        Text(v.variant+" · "+v.tf/60_000+"м · "+v.version,style=MaterialTheme.typography.bodyMedium)
        Text("Подтверждённых пар: "+r.n+" (до 240) · окна "+r.firstCount+"/30 и "+r.secondCount+"/30",style=MaterialTheme.typography.labelSmall)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            MetricTile("ΔR окно 1",r.firstDelta?.let{price(it)}?:"—",Modifier.weight(1f))
            MetricTile("ΔR окно 2",r.secondDelta?.let{price(it)}?:"—",Modifier.weight(1f))
        }
        Text(when(r.stage){PairReviewStage.COLLECTING->"Накопление непересекающихся выборок";PairReviewStage.NOT_IMPROVED->"Улучшение не подтверждено в обоих окнах";PairReviewStage.CONSISTENT->"Положительная средняя разница в обоих окнах"},color=if(r.stage==PairReviewStage.CONSISTENT)Positive else Amber,style=MaterialTheme.typography.labelSmall)
    }
    Text("Описательная проверка, не доказательство будущей прибыли; рабочие TP и SL не заменяются.",style=MaterialTheme.typography.labelSmall)
}
internal data class DeploymentView(val stage:DeploymentStage,val score:Double,val trial:Double,val samples:Int,val weights:List<Double>)
private fun deploymentLabel(stage:DeploymentStage)=when(stage){
    DeploymentStage.BASELINE->"Исходная оценка"
    DeploymentStage.PENDING->"Контрольный профиль · накопление"
    DeploymentStage.ACTIVE->"Адаптивная оценка активна"
    DeploymentStage.REJECTED->"Возврат к исходной оценке"
}
internal data class AdaptiveView(val measured:Long,val weights:List<Double>,val baseline:Double,val adjusted:Double,val training:Int,val validation:Int,val baseCorr:Double?,val trialCorr:Double?,val accepted:Boolean,val reason:AdaptiveReason,val deployment:DeploymentView?=null)
private fun adaptiveReason(reason:AdaptiveReason)=when(reason){
    AdaptiveReason.NOT_ENOUGH->"Недостаточно закрытых измеренных сделок"
    AdaptiveReason.NO_VARIATION->"Недостаточный разброс данных"
    AdaptiveReason.NOT_IMPROVED->"Проверка не подтвердила улучшение"
    AdaptiveReason.ACCEPTED->"Контрольные веса прошли историческую проверку"
}
@Composable private fun AdaptiveWeights(v:AdaptiveView?,forward:AdaptiveForward?=null){
    Text("Адаптивные веса · контроль",style=MaterialTheme.typography.titleSmall)
    Text(v?.let{adaptiveReason(it.reason)}?:"Ожидание полных оценок",color=if(v?.accepted==true)Positive else Amber,style=MaterialTheme.typography.labelSmall)
    QualityComponent.entries.forEachIndexed{i,c->
        val w=v?.weights?.getOrNull(i)?.times(100)?:c.weight.toDouble()
        val delta=w-c.weight
        val change=if(kotlin.math.abs(delta)<.05)"" else " ("+(if(delta>0)"+" else "")+String.format(java.util.Locale.US,"%.1f",delta)+")"
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text(c.label,Modifier.weight(1f),style=MaterialTheme.typography.labelSmall)
            Text(String.format(java.util.Locale.US,"%.1f%%",w)+change,color=CoreLightBlue,style=MaterialTheme.typography.labelSmall)
        }
        Box(Modifier.fillMaxWidth().height(5.dp).background(CoreBorder,RoundedCornerShape(4.dp))){
            Box(Modifier.fillMaxWidth((w/100).toFloat().coerceIn(0f,1f)).fillMaxHeight().background(CoreLightBlue,RoundedCornerShape(4.dp)))
        }
    }
    if(v!=null){
        Text("Обучение: "+v.training+" · проверка: "+v.validation,style=MaterialTheme.typography.labelSmall)
        Text("Корреляция с net R на проверке: "+(v.baseCorr?.let{price(it)}?:"—")+" → "+(v.trialCorr?.let{price(it)}?:"—"),style=MaterialTheme.typography.labelSmall)
    }
    if(forward!=null){
        Text("Последующие закрытия: "+forward.n+" · корреляция исходной / адаптивной оценки: "+(forward.baseCorrelation?.let{price(it)}?:"—")+" / "+(forward.adaptiveCorrelation?.let{price(it)}?:"—"),style=MaterialTheme.typography.labelSmall)
    }
    v?.deployment?.let{d->
        HorizontalDivider()
        Text(deploymentLabel(d.stage),style=MaterialTheme.typography.titleSmall,color=if(d.stage==DeploymentStage.ACTIVE)Positive else Amber)
        Text("Действующая оценка: "+fmtScore(d.score)+" · контроль: "+fmtScore(d.trial)+" · подтверждено: "+d.samples+" / 60",style=MaterialTheme.typography.labelSmall)
        Text("Фиксированный профиль: "+d.weights.joinToString(" / "){String.format(java.util.Locale.US,"%.1f%%",it*100)},style=MaterialTheme.typography.labelSmall)
    }
    Text("Вес — вклад в оценку, не вероятность прибыли. Торговые правила не меняются.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}
internal data class StructuralTrialView(val targets:List<Double>,val status:String,val hits:Int,val netR:Double?)
internal data class StructuralStatsRow(val key:String,val proposed:Int,val paired:Int,val baseline:Double?,val alternative:Double?,val better:Int,val unverified:Int)
internal data class QualityStatsRow(val key:String,val forecasts:Int,val working:Int,val measured:Int,val score:Double?,val complete:Int,val parts:List<Double?>,val coverage:List<Int>,val results:Int,val wins:Int,val meanR:Double?,val partialScore:Double?=null,val partial:Int=0,val weightCoverage:Double?=null,val v1:Int=0,val v2:Int=0,val refreshed:Int=0,val losses:Int=0,val neutral:Int=0,val knownTargets:Int=0,val targetHits:List<Int> = List(3){0},val targetEligible:List<Int> = List(3){0})
private fun fmtScore(v:Double?)=v?.roundToInt()?.toString()?:"—"
@Composable private fun QualityGauge(score:Double?,title:String,detail:String,preliminary:Boolean=false){
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)){
        Box(Modifier.size(120.dp),contentAlignment=Alignment.Center){
            Canvas(Modifier.fillMaxSize().padding(5.dp)){
                drawCircle(CoreBorder,style=Stroke(9.dp.toPx()))
                if(score!=null)drawArc(CoreLightBlue,-90f,(score*3.6).toFloat().coerceIn(0f,360f),false,style=Stroke(9.dp.toPx(),cap=StrokeCap.Round))
            }
            Column(horizontalAlignment=Alignment.CenterHorizontally){
                Text(fmtScore(score),style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Bold)
                Text("из 100",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)){
            Text(title,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold,color=if(score==null||preliminary)Amber else if(score>=75)Positive else CoreLightBlue)
            Text(detail,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
@Composable private fun OutcomeBreakdown(wins:Int,losses:Int,neutral:Int,results:Int,known:Int,hits:List<Int>,eligible:List<Int>){
    Text("Итоги закрытых сделок · VIRTUAL",style=MaterialTheme.typography.titleSmall)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        MetricTile("В плюс",wins.toString(),Modifier.weight(1f))
        MetricTile("В минус",losses.toString(),Modifier.weight(1f))
        MetricTile("Безубыток",neutral.toString(),Modifier.weight(1f))
    }
    if(results>0){
        Row(Modifier.fillMaxWidth().height(8.dp).background(CoreBorder,RoundedCornerShape(4.dp))){
            if(wins>0)Box(Modifier.weight(wins.toFloat()).fillMaxHeight().background(Positive))
            if(losses>0)Box(Modifier.weight(losses.toFloat()).fillMaxHeight().background(Negative))
            if(neutral>0)Box(Modifier.weight(neutral.toFloat()).fillMaxHeight().background(Amber))
        }
    }
    Text("Win rate = прибыльные / все подтверждённые закрытия, включая безубыток.",style=MaterialTheme.typography.labelSmall)
    Text("Исполнение целей TP",style=MaterialTheme.typography.titleSmall)
    (0..2).forEach{i->
        val n=eligible[i];val h=hits[i]
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text("TP"+(i+1),color=Positive)
            Text(if(n>0)h.toString()+" / "+n+" · "+String.format(java.util.Locale.US,"%.1f%%",100.0*h/n) else "—",style=MaterialTheme.typography.bodyMedium)
        }
        Box(Modifier.fillMaxWidth().height(6.dp).background(CoreBorder,RoundedCornerShape(4.dp))){
            if(n>0&&h>0)Box(Modifier.fillMaxWidth((h.toFloat()/n).coerceIn(0f,1f)).fillMaxHeight().background(CoreLightBlue,RoundedCornerShape(4.dp)))
        }
    }
    Text("Полностью исполненные части позиции / сделки, где цель предусмотрена. Не касания цены.",style=MaterialTheme.typography.labelSmall)
    if(results>known)Text("Без сохранённой детализации исполнения: "+(results-known),style=MaterialTheme.typography.labelSmall,color=Amber)
}
@Composable private fun QualityBars(parts:List<Double?>,counts:List<Int>?=null){
    QualityComponent.entries.forEachIndexed{i,c->
        val v=parts.getOrNull(i)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text(c.label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
            Text(if(v==null)"—" else fmtScore(v)+"/100",color=CoreLightBlue,style=MaterialTheme.typography.bodyMedium)
        }
        Box(Modifier.fillMaxWidth().height(6.dp).background(CoreBorder,RoundedCornerShape(4.dp))){
            if(v!=null)Box(Modifier.fillMaxWidth((v/100).toFloat().coerceIn(0f,1f)).fillMaxHeight().background(CoreLightBlue,RoundedCornerShape(4.dp)))
        }
        if(counts!=null)Text("Измерений: "+counts[i],style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        else if(v==null)Text("Недостаточно данных",style=MaterialTheme.typography.labelSmall,color=Amber)
    }
}
@Composable internal fun ForecastQualityPanel(c:Candidate){
    val context=LocalContext.current.applicationContext
    var q by remember(c.id){mutableStateOf<ForecastQuality?>(null)}
    var current by remember(c.id){mutableStateOf<ForecastQuality?>(null)}
    var adaptive by remember(c.id){mutableStateOf<AdaptiveView?>(null)}
    var preScore by remember(c.id){mutableStateOf<PreEntryScore?>(null)}
    var trial by remember(c.id){mutableStateOf<StructuralTrialView?>(null)}
    var sl by remember(c.id){mutableStateOf<Double?>(null)}
    var loaded by remember(c.id){mutableStateOf(false)}
    var error by remember(c.id){mutableStateOf(false)}
    var expanded by rememberSaveable(c.id){mutableStateOf(false)}
    LaunchedEffect(c.id){
        while(isActive){
            try{
                val ledger=TradingRuntime.get(context).ledger
                val pair=withContext(Dispatchers.IO){
                    Triple((ledger.qualityContext(c.id,"INITIAL")?:ledger.quality(c.id)) to ledger.qualityContext(c.id,"CURRENT"),ledger.structuralTrial(c.id),ledger.stopTrial(c.id) to ledger.adaptiveQuality(c.id)) to ledger.preEntryScore(c.id)
                }
                q=pair.first.first.first;current=pair.first.first.second;trial=pair.first.second;sl=pair.first.third.first;adaptive=pair.first.third.second;preScore=pair.second;error=false
            }
            catch(e:CancellationException){throw e}catch(_:Exception){error=true}finally{loaded=true}
            delay(5000L)
        }
    }
    TradeVisualCard("Качество прогноза"){
        val item=current?:q
        if(item==null){Text(if(error)"Не удалось прочитать оценку" else if(loaded)"Оценка при публикации не сохранялась" else "Загрузка",style=MaterialTheme.typography.labelSmall,color=Amber)}
        else{
            val recorded=preScore?.takeIf{current!=null&&it.measured==item.measured&&item.score!=null}
            val full=if(current==null)adaptive?.deployment?.score?:item.score else recorded?.effective?:item.score
            val effective=full?:item.preliminaryScore
            QualityGauge(effective,if(effective==null)"Недостаточно данных" else if(full==null)"Предварительная оценка" else if(effective>=75)"Высокая оценка" else "Оценка анализа",c.key.asset+" · "+c.key.side.name+"\n"+setupLabel(c.key.setup)+" · "+item.coverage+"/6 компонентов",full==null)
            Text("Покрытие по весам: "+item.weightCoverage+"% · "+if(current!=null)if(recorded?.stage==DeploymentStage.ACTIVE)"адаптивная оценка на момент снимка" else "последняя базовая оценка до входа" else "при публикации",style=MaterialTheme.typography.labelSmall,color=if(full==null)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
            if(current!=null)Text("При публикации: "+fmtScore(q?.score?:q?.preliminaryScore)+" / 100 · покрытие "+(q?.weightCoverage?:0)+"% · последнее измерение "+java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.MEDIUM).format(java.util.Date(item.measured)),style=MaterialTheme.typography.labelSmall)
            recorded?.let{Text("Предвходовой профиль: "+deploymentLabel(it.stage)+" · исходная "+fmtScore(it.baseline)+" · контрольная "+fmtScore(it.trial),style=MaterialTheme.typography.labelSmall)}
            if(error)Text("Не удалось обновить оценку · показано последнее сохранённое измерение",style=MaterialTheme.typography.labelSmall,color=Amber)
            adaptive?.deployment?.let{d->Text(deploymentLabel(d.stage)+" · "+d.samples+" / 60",style=MaterialTheme.typography.labelSmall,color=if(d.stage==DeploymentStage.ACTIVE)Positive else Amber)}
            TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Свернуть компоненты" else "Компоненты качества")}
            adaptive?.let{v->Text("Исходная: "+fmtScore(v.baseline)+" / 100 · адаптивная: "+fmtScore(v.adjusted)+" / 100",style=MaterialTheme.typography.bodyMedium,color=CoreLightBlue)}
            if(expanded){
                QualityBars(item.parts)
                Text("Ликвидность: "+(item.liquidityDetail?:"Диагностика старой записи отсутствует"),style=MaterialTheme.typography.labelSmall)
                Text("Выборка опыта: "+item.sample+" · "+(item.experienceDetail?:"Старая запись · точное совпадение"),style=MaterialTheme.typography.labelSmall)
                adaptive?.let{AdaptiveWeights(it)}
            }
            Text("Предварительная оценка не участвует в обучении. Не вероятность прибыли.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    sl?.let{stop->TradeVisualCard("Структурный SL · контроль"){
        Text(price(c.invalidation)+" → "+price(stop),color=Negative,style=MaterialTheme.typography.titleMedium)
        Text("Те же TP и вход · контрольный вариант по тикам, не ордер",style=MaterialTheme.typography.labelSmall)
    }}
    trial?.let{a->
        TradeVisualCard("Структурные цели · контроль"){
            Text("Вход и SL те же · рабочие TP не изменены",style=MaterialTheme.typography.labelSmall)
            a.targets.forEachIndexed{i,p->Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("TP"+(i+1),color=Positive);Text(price(c.targets[i])+" → "+price(p),style=MaterialTheme.typography.bodySmall)}}
            Text("Отдельное наблюдение по тикам, не исполнение позиции",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
@Composable internal fun StrategyQualityPanel(ledger:SqlLedger,historyRefresh:Int=0){
    var period by rememberSaveable{mutableStateOf("7д")}
    var modelLabel by rememberSaveable{mutableStateOf("Все")}
    val model=when(modelLabel){"v1"->1;"v2"->2;else->null}
    var selected by rememberSaveable{mutableStateOf<String?>(null)}
    var epochCounts by remember(ledger){mutableStateOf<Pair<Int,Int>?>(null)}
    var preEntry by remember{mutableStateOf<Map<String,List<PreEntryStudy>>>(emptyMap())}
    var progress by remember{mutableStateOf<Map<String,List<TrainingProgress>>>(emptyMap())}
    var pairReviews by remember{mutableStateOf<Map<String,List<VariantReview>>>(emptyMap())}
    var rows by remember{mutableStateOf<List<QualityStatsRow>>(emptyList())}
    var details by remember{mutableStateOf<Map<String,List<QualityStatsRow>>>(emptyMap())}
    var trials by remember{mutableStateOf<List<StructuralStatsRow>>(emptyList())}
    var stopRows by remember{mutableStateOf<List<StructuralStatsRow>>(emptyList())}
    var expectancy by remember{mutableStateOf<Map<String,ExperienceEstimate>>(emptyMap())}
    var adaptiveRows by remember{mutableStateOf<Map<String,AdaptiveView>>(emptyMap())}
    var forwardRows by remember{mutableStateOf<Map<String,AdaptiveForward>>(emptyMap())}
    var executionRows by remember{mutableStateOf<Map<String,List<ExecutionPairStats>>>(emptyMap())}
    var error by remember{mutableStateOf<String?>(null)}
    var loading by remember{mutableStateOf(true)}
    LaunchedEffect(ledger,period,selected,model,historyRefresh){
        loading=true;preEntry=emptyMap();progress=emptyMap();pairReviews=emptyMap();rows=emptyList();details=emptyMap();trials=emptyList();stopRows=emptyList();expectancy=emptyMap();adaptiveRows=emptyMap();forwardRows=emptyMap();executionRows=emptyMap()
        while(isActive){
            try{
                val now=System.currentTimeMillis()
                val since=when(period){"24ч"->now-86_400_000L;"7д"->now-7*86_400_000L;"30д"->now-30*86_400_000L;else->0L}
                epochCounts=withContext(Dispatchers.IO){ledger.executionEvidenceCounts()}
                val result=withContext(Dispatchers.IO){
                    val all=ledger.qualityStats(since,model=model)
                    val setup=selected?.let{Setup.valueOf(it)}
                    Triple(all,if(setup==null)emptyMap() else listOf("asset","hour","day").associateWith{ledger.qualityStats(since,it,setup,model)},Triple(ledger.structuralStats(since),ledger.stopStats(since),ledger.expectation(since) to (Triple(ledger.adaptiveOverview(),ledger.adaptiveForward(since),ledger.executionPairStats(since))))) to Triple(ledger.analyticsProgress(now),ledger.pairReviews(now),ledger.preEntryStudies(now,evaluate=false))
                }
                val stats=result.first
                rows=stats.first;details=stats.second;trials=stats.third.first;stopRows=stats.third.second;expectancy=stats.third.third.first;adaptiveRows=stats.third.third.second.first;forwardRows=stats.third.third.second.second;executionRows=stats.third.third.second.third;progress=result.second.first;pairReviews=result.second.second;preEntry=result.second.third;error=null
            }catch(e:CancellationException){throw e}catch(_:Exception){error="Не удалось прочитать статистику"}
            finally{loading=false}
            delay(5000)
        }
    }
    CoreSegments(listOf("24ч","7д","30д","Всё"),period){period=it}
    CoreSegments(listOf("Все","v1","v2"),modelLabel){modelLabel=it}
    Text(if(model==null)"Все сохранённые измерения · архив v1 и текущая v2 · только описательная статистика" else "Измерения модели "+modelLabel+" · количество прогнозов и сделок за весь выбранный период",style=MaterialTheme.typography.labelSmall)
    TradeVisualCard("Достоверность опыта"){
        val counts=epochCounts
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            StatValue("Архив",counts?.first?.toString()?:"—",Modifier.weight(1f))
            StatValue("Исполнение v3",counts?.second?.toString()?:"—",Modifier.weight(1f))
        }
        Text("Все периоды. Архив финансовых наблюдений сохранён; только новые подтверждённые исполнения участвуют в обучении и фильтрации.",style=MaterialTheme.typography.labelSmall)
    }
    TradeVisualCard("Общее качество анализа"){
        val n=rows.sumOf{it.complete}
        val p=rows.sumOf{it.partial}
        val total=if(n==0)null else rows.sumOf{(it.score?:0.0)*it.complete}/n
        val preliminary=if(p==0)null else rows.sumOf{(it.partialScore?:0.0)*it.partial}/p
        QualityGauge(total?:preliminary,if(total!=null)"Средний полный балл" else if(preliminary!=null)"Средний предварительный балл" else "Нет сохранённых баллов", "VIRTUAL · полных: "+n+" · предварительных: "+p+" / "+rows.sumOf{it.forecasts},total==null&&preliminary!=null)
        if(total!=null&&preliminary!=null)Text("Предварительный балл отдельно: "+fmtScore(preliminary)+"/100",style=MaterialTheme.typography.labelSmall,color=Amber)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            StatValue("Рабочие",rows.sumOf{it.working}.toString(),Modifier.weight(1f))
            StatValue("Измерено",rows.sumOf{it.measured}.toString(),Modifier.weight(1f))
        }
        QualityBars((0..5).map{i->
            val count=rows.sumOf{it.coverage[i]}
            if(count==0)null else rows.sumOf{(it.parts[i]?:0.0)*it.coverage[i]}/count
        },(0..5).map{i->rows.sumOf{it.coverage[i]}})
        Text("Измерения v1: "+rows.sumOf{it.v1}+" · v2: "+rows.sumOf{it.v2}+" · обновлено до входа: "+rows.sumOf{it.refreshed},style=MaterialTheme.typography.labelSmall)
        if(model==null)Text("Без сохранённого измерения: "+(rows.sumOf{it.forecasts}-rows.sumOf{it.measured}),style=MaterialTheme.typography.labelSmall)
        Text("Период по дате публикации. Результаты только рабочих виртуальных исполнений из журнала фильтра; не касания TP.",style=MaterialTheme.typography.labelSmall)
        OutcomeBreakdown(rows.sumOf{it.wins},rows.sumOf{it.losses},rows.sumOf{it.neutral},rows.sumOf{it.results},rows.sumOf{it.knownTargets},(0..2).map{i->rows.sumOf{it.targetHits[i]}},(0..2).map{i->rows.sumOf{it.targetEligible[i]}})
    }
    if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let{Text(it,color=Amber)}
    if(!loading&&error==null)Setup.entries.forEach{setup->
        val row=rows.firstOrNull{it.key==setup.name}
        TradeVisualCard(setupLabel(setup)){
            val full=row?.score
            val preliminary=row?.partialScore
            val score=full?:preliminary
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(if(full!=null)"Среднее полное качество" else if(preliminary!=null)"Предварительная оценка" else "Нет сохранённых баллов",Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
                Text(fmtScore(score)+"/100",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold,color=if(full==null)Amber else CoreLightBlue)
            }
            if(score!=null)LinearProgressIndicator(progress={(score/100.0).toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth().height(6.dp),color=if(full==null)Amber else CoreLightBlue,trackColor=CoreBorder)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                StatValue("Прогнозы",(row?.forecasts?:0).toString(),Modifier.weight(1f))
                StatValue("Полные",(row?.complete?:0).toString(),Modifier.weight(1f))
                StatValue("Предварит.",(row?.partial?:0).toString(),Modifier.weight(1f))
            }
            if(full!=null&&preliminary!=null)Text("Предварительный балл отдельно: "+fmtScore(preliminary)+"/100",style=MaterialTheme.typography.labelSmall,color=Amber)
            Text("Измерено: "+(row?.measured?:0)+" · v1: "+(row?.v1?:0)+" · v2: "+(row?.v2?:0),style=MaterialTheme.typography.labelSmall)
            Text("Среднее покрытие: "+(row?.weightCoverage?.let{fmtScore(it)+"%"}?:"—")+" · обновлено до входа: "+(row?.refreshed?:0),style=MaterialTheme.typography.labelSmall)
            if(model==null)Text("Без сохранённого измерения: "+(row?.let{it.forecasts-it.measured}?:0),style=MaterialTheme.typography.labelSmall)
            if((row?.measured?:0)==0)Text(if((row?.forecasts?:0)==0)"Нет прогнозов за период" else if(model!=null)"Нет измерений выбранной версии. Выберите «Все» для архива." else "Прогнозы есть, но измерения при публикации не сохранены. Старые данные не реконструируются.",style=MaterialTheme.typography.labelSmall,color=Amber)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                MetricTile("Рабочие",(row?.working?:0).toString(),Modifier.weight(1f))
                MetricTile("Контроль",(row?.let{it.forecasts-it.working}?:0).toString(),Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                MetricTile("Win rate",row?.takeIf{it.results>0}?.let{String.format(java.util.Locale.US,"%.1f%%",100.0*it.wins/it.results)}?:"—",Modifier.weight(1f))
                MetricTile("Средний net R",row?.meanR?.let{price(it)}?:"—",Modifier.weight(1f))
                MetricTile("Сделок",(row?.results?:0).toString(),Modifier.weight(1f))
            }
            OutcomeBreakdown(row?.wins?:0,row?.losses?:0,row?.neutral?:0,row?.results?:0,row?.knownTargets?:0,row?.targetHits?:List(3){0},row?.targetEligible?:List(3){0})
            HorizontalDivider()
            QualityBars(row?.parts?:List(6){null},row?.coverage?:List(6){0})
            HorizontalDivider()
            TrainingReadiness(progress[setup.name].orEmpty())
            HorizontalDivider()
            PreEntryReadiness(preEntry[setup.name].orEmpty())
            val t=trials.firstOrNull{it.key==setup.name}
            Text("Сравнение целей · по тикам",style=MaterialTheme.typography.titleSmall)
            ReportComparison("Исходные TP",t?.baseline,"Структурные TP",t?.alternative)
            Text("Парных завершений: "+(t?.paired?:0)+" / "+(t?.proposed?:0)+" · лучше: "+(t?.better?:0)+" · прерываний: "+(t?.unverified?:0),style=MaterialTheme.typography.labelSmall)
            Text("Одинаковые входы · 3 равные части · модельное R с комиссиями; не результат VIRTUAL-сделок.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            val st=stopRows.firstOrNull{it.key==setup.name}
            Text("Сравнение SL · одинаковые TP",style=MaterialTheme.typography.titleSmall)
            ReportComparison("Исходный SL",st?.baseline,"Структурный SL",st?.alternative)
            Text("Парных завершений: "+(st?.paired?:0)+" / "+(st?.proposed?:0)+" · лучше: "+(st?.better?:0)+" · прерываний: "+(st?.unverified?:0),style=MaterialTheme.typography.labelSmall)
            Text("Общий знаменатель — исходный риск цены. Модель по тикам, не исполнение.",style=MaterialTheme.typography.labelSmall)
            HorizontalDivider()
            Text("Парное исполнение · VIRTUAL",style=MaterialTheme.typography.titleSmall)
            val comparisons=executionRows[setup.name].orEmpty()
            if(comparisons.isEmpty())Text("Ожидание двух допустимых входов по одному стакану",style=MaterialTheme.typography.labelSmall,color=Amber)
            comparisons.forEach{p->
                Text(p.variant+" · "+p.verified+" / "+p.total+" подтверждено",style=MaterialTheme.typography.bodyMedium)
                ReportComparison("Исходный",p.baseR,"Контроль",p.altR)
                Text("Лучше: "+p.better+" · funding ожидается: "+p.pending+" · неполных: "+p.unverified,style=MaterialTheme.typography.labelSmall)
            }
            Text("Один снимок, одинаковый бюджет риска; R относительно этого бюджета. Комиссии и funding. Не баланс счёта.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            VariantReadiness(pairReviews[setup.name].orEmpty())
            val e=expectancy[setup.name]
            HorizontalDivider()
            Text("Математическое ожидание · VIRTUAL",style=MaterialTheme.typography.titleSmall)
            Text(e?.mean?.let{price(it)+" R"}?:"—",style=MaterialTheme.typography.headlineSmall,color=if((e?.mean?:0.0)>0)Positive else if((e?.mean?:0.0)<0)Negative else Amber)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                MetricTile("Средний плюс",e?.avgWin?.let{price(it)+" R"}?:"—",Modifier.weight(1f))
                MetricTile("Средний минус",e?.avgLoss?.let{price(it)+" R"}?:"—",Modifier.weight(1f))
            }
            Text("Последних сделок: "+(e?.n?:0)+" / максимум 100 · "+if(e?.ready==true)"30+ наблюдений; оценка описательная" else "мало данных (<30)",style=MaterialTheme.typography.labelSmall,color=if(e?.ready==true)MaterialTheme.colorScheme.onSurfaceVariant else Amber)
            OutlinedButton(onClick={selected=if(selected==setup.name)null else setup.name},modifier=Modifier.fillMaxWidth()){Text(if(selected==setup.name)"Свернуть детали" else "Подробнее")}
            if(selected==setup.name){
                Text("Последний сохранённый профиль · вне фильтра периода",style=MaterialTheme.typography.labelSmall)
                AdaptiveWeights(adaptiveRows[setup.name],forwardRows[setup.name])
                HorizontalDivider()
                for((k,title) in listOf("asset" to "По активам","hour" to "По часам UTC","day" to "По дням UTC")){
                    Text(title,style=MaterialTheme.typography.titleSmall)
                    details[k].orEmpty().takeLast(if(k=="day")30 else 100).forEach{d->
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                            Text(d.key,Modifier.weight(1.3f),style=MaterialTheme.typography.labelSmall)
                            Text(fmtScore(d.score?:d.partialScore)+"/100"+if(d.score==null&&d.partialScore!=null)" предв." else "",Modifier.weight(1f),style=MaterialTheme.typography.labelSmall)
                            Text((d.meanR?.let{price(it)+" R"}?:"—")+" · "+d.results,Modifier.weight(1.3f),style=MaterialTheme.typography.labelSmall)
                        }
                    }
                    if(details[k].isNullOrEmpty())Text("Нет данных",style=MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
    CoreDetails("Методика оценки","Веса: структура 20%, старшие ТФ 15%, ликвидность 20%, импульс 15%, вход 15%, опыт 15%. Компоненты — эвристические измерения; полный балл только при всех шести. Средние компонентов могут иметь разные выборки. Архив v1 и v2 доступен в режиме «Все»; смешанные средние только описательные. Предварительные баллы рассчитываются по сохранённым компонентам каждого прогноза (3 и более, покрытие от 50%) и усредняются отдельно от полных. Шкалы отражают снимки при публикации, обновления до входа считаются отдельно. Старые прогнозы без измерений не оцениваются задним числом. Контрольные адаптивные веса рассчитываются только из ранее завершённых VIRTUAL-сделок, после временного разделения обучения и проверки. Фильтр автовходов использует зафиксированную полную оценку при включённом пороге; статистика не меняет настройки допуска. DEMO и LIVE не смешиваются с VIRTUAL.")
}
