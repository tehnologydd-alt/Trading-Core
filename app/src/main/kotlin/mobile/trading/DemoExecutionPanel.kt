package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.*

@Composable internal fun DemoExecutionPanel(favorites:List<String>,onUpdated:()->Unit){
    val context=LocalContext.current.applicationContext
    val journal=remember{DemoIntentJournal(context)}
    val client=remember{DemoOrderClient(context,journal)}
    var intent by remember{mutableStateOf(journal.read())}
    var symbol by remember{mutableStateOf(favorites.firstOrNull()?:"BTCUSDT")}
    var side by remember{mutableStateOf("BUY")}
    var qty by remember{mutableStateOf("")}
    var priceInput by remember{mutableStateOf("")}
    var draft by remember{mutableStateOf<DemoLimitDraft?>(null)}
    var confirmCancel by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    val pending=intent?.let{!DemoOrderProtocol.terminal(it.status)}==true
    fun execute(block:suspend ()->DemoIntent){
        if(busy)return
        busy=true;error=null
        scope.launch{
            try{intent=block();onUpdated()}
            catch(e:CancellationException){throw e}
            catch(e:Exception){error=e.message?:"Ошибка DEMO";intent=journal.read()}
            finally{busy=false}
        }
    }
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("DEMO · тест исполнения",style=MaterialTheme.typography.titleMedium)
            Text("Лимитный GTC, One-way, ручное подтверждение. Номинал до 1000 USDT тестового счёта. Плечо и TP/SL не меняются автоматически.",style=MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                favorites.forEach{asset->FilterChip(selected=symbol==asset,onClick={symbol=asset},enabled=!busy&&!pending,label={Text(asset.removeSuffix("USDT"))})}
            }
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                listOf("BUY","SELL").forEach{s->FilterChip(selected=side==s,onClick={side=s},enabled=!busy&&!pending,label={Text(s)})}
            }
            OutlinedTextField(qty,{qty=it},label={Text("Объём в "+symbol.removeSuffix("USDT"))},singleLine=true,enabled=!busy&&!pending,modifier=Modifier.fillMaxWidth())
            OutlinedTextField(priceInput,{priceInput=it},label={Text("Лимитная цена USDT")},singleLine=true,enabled=!busy&&!pending,modifier=Modifier.fillMaxWidth())
            Button(enabled=!busy&&!pending&&symbol in favorites,onClick={
                try{
                    draft=DemoLimitDraft(symbol,side,qty.trim().replace(',','.').toBigDecimal(),priceInput.trim().replace(',','.').toBigDecimal())
                    error=null
                }catch(e:Exception){error=e.message?:"Проверьте цену и объём"}
            }){Text("Проверить параметры")}
            intent?.let{i->
                HorizontalDivider()
                Text("Последний ордер: "+i.symbol+" · "+i.status,style=MaterialTheme.typography.titleMedium)
                Text("ID: "+i.id,style=MaterialTheme.typography.labelSmall)
                if(i.side.isNotEmpty())Text(i.side+" · "+i.quantity+" "+i.symbol.removeSuffix("USDT")+" · "+i.price+" USDT")
                Text("Исполнено: "+i.executed+" "+i.symbol.removeSuffix("USDT"))
                if(i.exchangeId.isNotEmpty())Text("Биржевой ID: "+i.exchangeId,style=MaterialTheme.typography.labelSmall)
                if(pending)Text("Новый ордер заблокирован до подтверждения завершения предыдущего. При UNKNOWN сначала запросите статус.",color=Amber,style=MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedButton(onClick={execute{client.reconcile()}},enabled=!busy){Text("Проверить статус")}
                    OutlinedButton(onClick={confirmCancel=true},enabled=!busy&&pending){Text("Отменить")}
                }
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        }
    }
    draft?.let{d->AlertDialog(onDismissRequest={draft=null},title={Text("Отправить DEMO-ордер?")},text={Text(d.symbol+" · "+d.side+"\nОбъём: "+d.quantity.toPlainString()+"\nЦена: "+d.price.toPlainString()+" USDT\nНоминал: "+d.notional.toPlainString()+" USDT\nТолько тестовая биржа. Без автоматического TP/SL.")},confirmButton={TextButton(onClick={draft=null;execute{client.submit(d)}}){Text("Отправить DEMO")}},dismissButton={TextButton(onClick={draft=null}){Text("Отмена")}})}
    if(confirmCancel)AlertDialog(onDismissRequest={confirmCancel=false},title={Text("Отменить остаток ордера?")},text={Text("Уже исполненный объём не закрывается отменой ордера.")},confirmButton={TextButton(onClick={confirmCancel=false;execute{client.reconcile(true)}}){Text("Отменить ордер")}},dismissButton={TextButton(onClick={confirmCancel=false}){Text("Назад")}})
}
