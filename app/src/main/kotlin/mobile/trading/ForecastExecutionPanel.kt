package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import core.*
import java.math.BigDecimal
import org.json.JSONObject

@Composable internal fun ForecastExecutionPanel(info:ForecastExecution?,now:Long,candidate:Candidate){
    var expanded by remember{mutableStateOf(false)}
    val p=info?.paper
    val s=info?.demo
    val phase=s?.optString("phase").orEmpty()
    val filled=s?.optString("filled")?.toBigDecimalOrNull()
    val verifiedFlat=s?.optLong("flatConfirmedAt",0)?.let{it>0}==true
    val checkedAt=s?.optLong("positionCheckedAt",0)?:0
    val fresh=checkedAt>0&&now-checkedAt in 0..30_000
    val remaining=s?.optString("remaining")?.toBigDecimalOrNull()
    val open=fresh&&remaining?.signum()==1
    val settlement=info?.settlement
    val settled=settlement?.optString("status")=="VERIFIED"
    val net=settlement?.optString("net")?.toBigDecimalOrNull()
    val demoText=when{
        info==null->"Загрузка"
        s==null->"Нет связанного ордера"
        settled->"Закрыта · результат сверён"
        phase=="DONE"&&filled?.signum()==0->"Вход не исполнен"
        phase=="DONE"&&verifiedFlat->"Цикл завершён · позиции нет"
        phase=="DONE"->"Цикл завершён · детали не подтверждены"
        phase=="ENTRY_PENDING"->"Ожидает подтверждения"
        open->"Позиция подтверждена Binance"
        filled?.signum()==1->"Вход исполнен · сверка позиции"
        else->"Статус уточняется"
    }
    val virtualText=when{
        info==null->"Загрузка"
        p==null->"Не открывалась"
        p.status==PaperStatus.OPEN->"Открыта · симуляция"
        p.status==PaperStatus.UNVERIFIED->"Разрыв данных"
        else->"Закрыта · симуляция"
    }
    HorizontalDivider()
    Text("Исполнение прогноза",style=MaterialTheme.typography.titleMedium)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
        Text("VIRTUAL");Text(virtualText,color=if(p?.status==PaperStatus.OPEN)Positive else if(p?.status==PaperStatus.UNVERIFIED)Amber else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelMedium)
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
        Text("DEMO");Text(demoText,color=if(open&&phase!="DONE")Positive else if(s!=null&&phase!="DONE")Amber else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelMedium)
    }
    if(p?.status==PaperStatus.OPEN)Text("VIRTUAL · SL "+price(virtualProtectiveStop(p,candidate))+" · "+when{p.hits>=2->"TP1";p.hits>=1->"безубыток";else->"исходный"},style=MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("LIVE");Text("Ручной режим · только чтение",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}
    Text("План защиты LIVE: TP1 → безубыток, TP2 → SL на TP1. Пока без отправки ордеров.",style=MaterialTheme.typography.labelSmall)
    if(s!=null&&phase!="DONE"){
        val slAt=s.optLong("slCheckedAt",0)
        val slFresh=slAt>0&&now-slAt in 0..30_000
        Text("SL: "+when{slFresh&&s.optString("slStatus")=="NEW"->"подтверждён Binance";s.optString("slStatus").isNotEmpty()->"последний статус "+s.optString("slStatus")+" · требуется сверка";else->"не подтверждён"},style=MaterialTheme.typography.bodySmall,color=if(slFresh&&s.optString("slStatus")=="NEW")Positive else Amber)
        val plan=s.optJSONArray("plan")
        val targets=s.optJSONObject("targetResults")
        Text("Цели DEMO · только биржевые исполнения",style=MaterialTheme.typography.labelMedium)
        for(goal in 0..2){
            val i=TargetObservation.planIndex(goal,plan?.length()?:0)
            val item=i?.let{targets?.optJSONObject(it.toString())}
            val at=item?.optLong("checkedAt",0)?:0
            val recent=at>0&&now-at in 0..30_000
            val status=item?.optString("status").orEmpty()
            val label="TP"+(goal+1)
            val message=when{
                plan==null->"план не подтверждён"
                i==null->"не выставлялся"
                status=="FILLED"->"исполнен Binance"
                status=="PARTIALLY_FILLED"->"частично исполнен · "+item?.optString("filled").orEmpty()
                status.isEmpty()->"не подтверждён"
                status=="NEW"&&recent->"размещён"
                recent->status
                else->status+" · требуется сверка"
            }
            Text(label+": "+message,style=MaterialTheme.typography.bodySmall,color=if(status=="FILLED"||recent&&status=="NEW")Positive else if(i==null&&plan!=null)MaterialTheme.colorScheme.onSurfaceVariant else Amber)
        }
        if(plan?.length()==1)Text("Объём не позволил разделить позицию: весь объём запланирован на TP3. Касания TP1/TP2 не закрывают часть позиции.",style=MaterialTheme.typography.bodySmall,color=Amber)
        val stage=s.optInt("trailStage",if(s.optString("beState")=="ACTIVE")1 else 0)
        val reached=s.optInt("trailReached",0)
        Text("Ступенчатый SL: "+when(stage){2->"TP1 · "+s.optString("activeStopPrice");1->"безубыток · "+s.optString("activeStopPrice",s.optString("bePrice"));else->"исходный SL"},style=MaterialTheme.typography.bodySmall,color=if(stage>0&&slFresh&&s.optString("slStatus")=="NEW")Positive else Amber)
        Text("Достигнутая ступень DEMO: "+if(reached>0)"TP"+reached else "ожидание TP1",style=MaterialTheme.typography.labelSmall)
        if(s.optString("trailPending").isNotBlank())Text("Новый SL ожидает подтверждения Binance",color=Amber,style=MaterialTheme.typography.bodySmall)
        if(s.optString("moveState").isNotBlank())Text("Перенос SL: "+s.optString("moveState")+" · защита требует подтверждения",color=Negative,style=MaterialTheme.typography.bodySmall)
        s.optString("trailMessage").takeIf{it.isNotBlank()}?.let{Text(it,color=Amber,style=MaterialTheme.typography.bodySmall)}
        s.optString("lastError").takeIf{it.isNotBlank()}?.let{Text(it,color=Negative,style=MaterialTheme.typography.bodySmall)}
    }
    if(settled&&net!=null)Text("Чистый результат DEMO: "+net.stripTrailingZeros().toPlainString()+" USDT",color=if(net.signum()>0)Positive else if(net.signum()<0)Negative else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.titleMedium)
    else if(phase=="DONE"&&filled?.signum()==1)Text("DEMO: окончательная сверка · "+(settlement?.optString("reason")?.ifBlank{"ожидается"}?:"ожидается"),color=Amber,style=MaterialTheme.typography.bodySmall)
    if(p!=null||s!=null)TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Скрыть исполнение" else "Подробнее об исполнении")}
    if(expanded){
        p?.let{
            Text("VIRTUAL · вход "+price(it.entry)+" USDT · "+it.leverage+"×")
            Text("Объём "+it.quantity+" "+it.asset.removeSuffix("USDT")+" · комиссия "+price(it.fees)+" USDT",style=MaterialTheme.typography.bodySmall)
            Text("Реализованный P&L "+price(it.realized)+" USDT",style=MaterialTheme.typography.bodySmall)
        }
        if(s!=null){
            Text("DEMO · "+s.optString("symbol"),style=MaterialTheme.typography.titleSmall)
            listOf("Статус входа" to "entryStatus","Биржевой ID входа" to "entryOrderId").forEach{(label,key)->val v=s.optString(key);if(v.isNotBlank())TextPlaceholder(label,v)}
            Text("Client ID: "+s.optString("base")+"-e",style=MaterialTheme.typography.labelSmall)
            val avg=s.optString("avgPrice").toBigDecimalOrNull()
            Text("Фактическая цена: "+(avg?.takeIf{it.signum()>0}?.toPlainString()?:"не подтверждена")+" USDT",style=MaterialTheme.typography.bodySmall)
            Text("Исполненный объём: "+(filled?.toPlainString()?:"—")+" "+s.optString("symbol").removeSuffix("USDT"),style=MaterialTheme.typography.bodySmall)
            if(fresh&&phase!="DONE")Text("Остаток: "+(remaining?.toPlainString()?:"—"),style=MaterialTheme.typography.bodySmall)
            Text("Плечо: "+s.optString("actualLeverage").ifBlank{"не получено из API"},style=MaterialTheme.typography.bodySmall)
            if(open&&phase!="DONE"&&s.optString("positionPnl").isNotBlank())Text("Плавающий P&L по последней сверке: "+s.optString("positionPnl")+" USDT",style=MaterialTheme.typography.bodySmall)
            if(settled&&settlement!=null){
                Text("Реализованный P&L: "+settlement.optString("pnl")+" USDT")
                Text("Комиссии: "+settlement.optString("fees")+" USDT")
                Text("Funding: "+settlement.optString("funding")+" USDT")
                Text("Закрытие: "+java.util.Date(settlement.optLong("closed"))+" · исполнений "+settlement.optInt("fills"),style=MaterialTheme.typography.labelSmall)
            }
            val fills=if(settled)emptyList()else info?.fills.orEmpty()
            if(!settled&&fills.isEmpty())Text("Комиссии: ожидается импорт фактических исполнений.",style=MaterialTheme.typography.bodySmall,color=Amber)
            else if(!settled){
                val groups=fills.groupBy{it.commissionAsset}
                groups.forEach{(asset,rows)->Text("Комиссии известных исполнений: "+rows.fold(BigDecimal.ZERO){a,b->a+b.commission.toBigDecimal()}.stripTrailingZeros().toPlainString()+" "+asset,style=MaterialTheme.typography.bodySmall)}
                Text("Реализованный P&L известных исполнений: "+fills.fold(BigDecimal.ZERO){a,b->a+b.pnl.toBigDecimal()}.stripTrailingZeros().toPlainString()+" USDT",style=MaterialTheme.typography.bodySmall)
                Text("Связано исполнений: "+fills.size+". Это не окончательный итог: funding и исполнения без сохранённого ID здесь не включены.",style=MaterialTheme.typography.labelSmall)
            }
        }
    }
}
@Composable private fun TextPlaceholder(label:String,value:String){Text(label+": "+value,style=MaterialTheme.typography.bodySmall)}
