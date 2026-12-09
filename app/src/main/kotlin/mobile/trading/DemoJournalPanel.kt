package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.math.BigDecimal
import core.AccountEnvironment

@Composable internal fun DemoJournalPanel(assets:List<String>,environment:AccountEnvironment=AccountEnvironment.DEMO){
    val context=LocalContext.current.applicationContext
    val client=remember(environment){DemoHistoryClient(context,environment)}
    DisposableEffect(client){onDispose{client.close()}}
    var expanded by remember{mutableStateOf(false)}
    var request by remember{mutableIntStateOf(0)}
    var result by remember{mutableStateOf<DemoJournalSnapshot?>(null)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    var show by remember{mutableIntStateOf(20)}
    LaunchedEffect(expanded,request,assets){
        if(!expanded)return@LaunchedEffect
        busy=true;error=null;result=null
        try{result=client.cached(assets);result=client.load(assets)}
        catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.message?:"Журнал "+environment.name+" недоступен"}
        finally{busy=false}
    }
    CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("Журнал исполнений "+environment.name,style=MaterialTheme.typography.titleMedium)
        if(environment==AccountEnvironment.DEMO)DemoVerifiedResults()
        else Text("Фактические исполнения счёта Binance, отдельный локальный журнал. Не подтверждение принадлежности к прогнозу.",style=MaterialTheme.typography.bodySmall)
        Text("Последние 24 часа · выбранные активы и активы открытых позиций. Комиссии по фактическим исполнениям Binance.",style=MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Button(onClick={expanded=!expanded},enabled=!busy){Text(if(expanded)"Скрыть" else "Открыть журнал")}
            if(expanded)OutlinedButton(onClick={request++},enabled=!busy){Text("Обновить")}
        }
        if(expanded){
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let{Text(it,color=Amber)}
            result?.let{s->
                Text("Активы: "+s.coverage,style=MaterialTheme.typography.labelSmall)
                Text(if(s.syncedAt==0L)"Локальный кэш · полнота не подтверждена" else "Синхронизация: "+java.util.Date(s.syncedAt),style=MaterialTheme.typography.labelSmall)
                if(s.truncated)Text("Полнота не подтверждена: итоги только по полученным записям.",color=Amber)
                fun sum(values:List<String>)=values.fold(BigDecimal.ZERO){a,b->a+b.toBigDecimal()}.stripTrailingZeros().toPlainString()
                val fees=s.fills.groupBy{it.commissionAsset}
                val funding=s.funding.groupBy{it.asset}
                StatValue("Реализованный P&L",sum(s.fills.map{it.pnl})+" USDT",Modifier.fillMaxWidth(),statTint(sum(s.fills.map{it.pnl}).toDouble()))
                fees.forEach{(asset,fs)->StatValue("Комиссии",sum(fs.map{it.commission})+" "+asset,Modifier.fillMaxWidth())}
                funding.forEach{(asset,fs)->StatValue("Funding",sum(fs.map{it.amount})+" "+asset,Modifier.fillMaxWidth())}
                if((environment==AccountEnvironment.DEMO||!s.truncated)&&fees.keys.all{it=="USDT"}&&funding.keys.all{it=="USDT"}){
                    val net=s.fills.sumOf{it.pnl.toBigDecimal()}-s.fills.sumOf{it.commission.toBigDecimal()}+s.funding.sumOf{it.amount.toBigDecimal()}
                    Text("Итог по полученным записям: "+net.stripTrailingZeros().toPlainString()+" USDT",color=if(net.signum()>=0)Positive else Negative,style=MaterialTheme.typography.titleMedium)
                }else Text("Итог не рассчитан: неполнота истории или разные валюты.",style=MaterialTheme.typography.labelSmall)
                Text("Исполнений: "+s.fills.size+" · funding: "+s.funding.size)
                s.fills.take(show).forEach{f->
                    HorizontalDivider()
                    Text(f.symbol+" · "+f.side+" · "+if(f.maker)"Maker" else "Taker",style=MaterialTheme.typography.titleSmall)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        StatValue("Цена",f.price,Modifier.weight(1f))
                        StatValue("Объём",f.qty,Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        StatValue("P&L",f.pnl+" USDT",Modifier.weight(1f),statTint(f.pnl.toDouble()))
                        StatValue("Комиссия",f.commission+" "+f.commissionAsset,Modifier.weight(1f))
                    }
                    Text("Trade "+f.id+" · Order "+f.orderId+" · "+java.util.Date(f.time),style=MaterialTheme.typography.labelSmall)
                }
                if(show<s.fills.size)TextButton(onClick={show+=20}){Text("Ещё исполнения")}
                if(s.fills.isEmpty()&&s.funding.isEmpty())CoreListSection("Исполнения","Выбранный период",0,"timeline","Нет записей")
            }
        }
    }}
}
