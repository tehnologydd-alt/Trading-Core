package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.*
import java.util.Locale

@Composable internal fun AssetTile(asset:String,status:FeedStatus?,selected:Boolean,onClick:()->Unit){
    Surface(onClick=onClick,modifier=Modifier.fillMaxWidth(),shape=androidx.compose.foundation.shape.RoundedCornerShape(13.dp),color=if(selected)MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,border=androidx.compose.foundation.BorderStroke(1.dp,if(selected)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)){
        Row(Modifier.padding(10.dp).fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            TradeGlyph("layers")
            Spacer(Modifier.width(7.dp))
            Column(Modifier.weight(1f)){Text(asset,style=MaterialTheme.typography.titleMedium);Text(if(status?.flow!=null)"Поток синхронизирован" else "Ожидание данных",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
            Text(status?.price?.let{price(it)}?:"—",style=MaterialTheme.typography.titleMedium)
        }
    }
}
@Composable internal fun AssetPicker(portfolio:MarketPortfolio,onClose:()->Unit){
    val favorites by portfolio.favorites.collectAsState()
    var draft by remember { mutableStateOf(favorites.toList()) }
    var catalog by remember { mutableStateOf<List<String>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val scope=rememberCoroutineScope()
    LaunchedEffect(reload){loading=true;try{catalog=portfolio.catalog();error=null}catch(e:CancellationException){throw e}catch(e:Exception){error="Каталог Binance недоступен: "+(e.message?:"ошибка")}finally{loading=false}}
    AlertDialog(onDismissRequest={if(!saving)onClose()},title={Text("Избранные активы · ${draft.size}/3")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("До трёх USDT perpetual. Все выбранные анализируются одновременно.",style=MaterialTheme.typography.bodySmall)
            OutlinedTextField(query,{query=it},label={Text("Поиск актива")},singleLine=true,modifier=Modifier.fillMaxWidth())
            if(loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let{Text(it,color=MaterialTheme.colorScheme.error);TextButton(onClick={reload++},enabled=!saving&&!loading){Text("Повторить загрузку")}}
            val filtered=(draft+favorites+catalog).distinct().filter{it.contains(query.trim().uppercase(Locale.ROOT))}
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=300.dp)){
                items(filtered,key={it}){asset->
                    val checked=asset in draft
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Checkbox(checked=checked,onCheckedChange={v->draft=if(v)(draft+asset).distinct() else draft-asset},enabled=!saving&&(checked||draft.size<3))
                        Text(asset,Modifier.weight(1f))
                    }
                }
            }
            Text("Актив с незавершённым прогнозом или позицией нельзя убрать.",style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={TextButton(enabled=draft.isNotEmpty()&&!saving&&draft!=favorites,onClick={saving=true;scope.launch{try{portfolio.save(draft);onClose()}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Ошибка сохранения"}finally{saving=false}}}){Text("Сохранить")}},dismissButton={TextButton(enabled=!saving,onClick=onClose){Text("Отмена")}})
}

@Composable internal fun WalletPanel(manager:PaperManager,account:PaperAccount?,onChanged:()->Unit,section:String="all"){
    var action by remember { mutableIntStateOf(0) }
    var amount by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var cycle by remember { mutableStateOf<CapitalCycle?>(null) }
    var policy by remember { mutableStateOf<AutoWithdrawal?>(null) }
    var enabled by remember { mutableStateOf(false) }
    var threshold by remember { mutableStateOf("") }
    var autoAmount by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    val scope=rememberCoroutineScope()
    fun number(s:String)=s.trim().replace(',','.').toDoubleOrNull()
    LaunchedEffect(manager,account?.balance,refresh){
        try{
            val result=withContext(Dispatchers.IO){manager.cycle() to manager.autoWithdrawal()}
            cycle=result.first
            if(policy!=result.second){policy=result.second;enabled=result.second.enabled;threshold=result.second.threshold.toString();autoAmount=result.second.amount.toString()}
        }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Ошибка кошелька"}
    }
    val body:@Composable ()->Unit={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(section!="auto"){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Button(onClick={amount="";error=null;action=1},modifier=Modifier.weight(1f),enabled=account!=null&&!busy){Text("Пополнить")}
                OutlinedButton(onClick={amount="";error=null;action=2},modifier=Modifier.weight(1f),enabled=account!=null&&!busy){Text("Снять")}
            }
            }
            if(section=="all")cycle?.let{c->
                Text("Цикл №"+c.number+" · старт "+price(c.startBalance)+" USDT")
                Text("P&L закрытых сделок цикла: "+price(c.net)+" USDT")
                Text("Снято всего: "+price(c.withdrawn)+" USDT")
                if(c.deposits>0)Text("Пополнено в цикле: "+price(c.deposits)+" USDT")
                c.returnPercent?.let{Text("Доходность цикла: "+price(it)+"%")}
                if(!c.settled)Text("Автоснятие только после полной сверки; ручное снятие допускается из предварительного виртуального баланса после завершения очереди проверок.",style=MaterialTheme.typography.bodySmall)
            }
            if(section=="all")Text("Снятие начинает новый финансовый цикл. Опыт и история сохраняются.",style=MaterialTheme.typography.bodySmall)
            if(section!="actions"){
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("Автоснятие прибыли",Modifier.weight(1f));Switch(checked=enabled,onCheckedChange={enabled=it},enabled=!busy&&policy!=null)
            }
            if(enabled){
                OutlinedTextField(threshold,{threshold=it},label={Text("Порог прибыли, USDT")},singleLine=true,enabled=!busy,modifier=Modifier.fillMaxWidth())
                OutlinedTextField(autoAmount,{autoAmount=it},label={Text("Сумма снятия, USDT")},singleLine=true,enabled=!busy,modifier=Modifier.fillMaxWidth())
            }
            val t=number(threshold);val a=number(autoAmount)
            val next=if(!enabled)policy?.copy(enabled=false)else if(t!=null&&a!=null&&validVirtualAmount(t)&&validVirtualAmount(a)&&a<=t)AutoWithdrawal(true,t,a)else null
            TextButton(enabled=!busy&&next!=null&&next!=policy,onClick={
                val v=next?:return@TextButton;busy=true;scope.launch{
                    try{withContext(Dispatchers.IO){manager.configureAutoWithdrawal(v)};policy=v;error=null;refresh++;onChanged()}
                    catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Ошибка настройки"}finally{busy=false}
                }
            }){Text("Сохранить автоснятие")}
            Text("Автоснятие проверяется при работающем наблюдении. Сумма не превышает прибыль цикла; денежные операции не являются P&L.",style=MaterialTheme.typography.bodySmall)
            }
            if(action==0)error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        }
    }
    if(section=="actions")body() else TradingCard(if(section=="auto")"Автоснятие прибыли" else "Управление счётом","wallet"){body()}
    if(action!=0){
        val value=number(amount)
        AlertDialog(onDismissRequest={if(!busy)action=0},title={Text(if(action==1)"Пополнить виртуальный счёт" else "Снять виртуальные средства")},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedTextField(amount,{amount=it},label={Text("Сумма USDT")},singleLine=true,enabled=!busy)
                Text(if(action==1)"Пополнение не является торговой прибылью." else "Снятие начинает новый финансовый цикл, не удаляя ни одной сделки. Требуется закрытие позиций и завершение текущей сверки. При окончательно неподтверждённом Funding баланс предварительный; ручное снятие не означает подтверждение прибыли.",style=MaterialTheme.typography.bodySmall)
                error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            }
        },confirmButton={TextButton(enabled=value!=null&&validVirtualAmount(value)&&!busy,onClick={val kind=action;val v=checkNotNull(value);busy=true;scope.launch{try{withContext(Dispatchers.IO){if(kind==1)manager.deposit(v)else manager.withdraw(v)};action=0;error=null;refresh++;onChanged()}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Ошибка операции"}finally{busy=false}}}){Text(if(action==1)"Пополнить" else "Снять")}},dismissButton={TextButton(enabled=!busy,onClick={action=0}){Text("Отмена")}})
    }
}
