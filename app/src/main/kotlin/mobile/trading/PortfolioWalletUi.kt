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

@Composable internal fun WalletPanel(manager:PaperManager,account:PaperAccount?,onChanged:()->Unit){
    var action by remember { mutableStateOf(0) }
    var amount by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var archived by remember { mutableStateOf<List<ArchivedAccount>>(emptyList()) }
    var archivesOpen by remember { mutableStateOf(false) }
    var experimentsOpen by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Управление счётом",style=MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Button(onClick={amount="";error=null;action=1},modifier=Modifier.weight(1f),enabled=account!=null&&!busy){Text("Пополнить")}
                OutlinedButton(onClick={amount="";error=null;action=3},modifier=Modifier.weight(1f),enabled=account!=null&&!busy&&account.uncertain==0&&account.available>=0.01){Text("Снять")}
            }
            Text("Свободно: "+(account?.available?.let{price(it.coerceAtLeast(0.0))}?:"—")+" USDT",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={experimentsOpen=!experimentsOpen},enabled=!busy){Text(if(experimentsOpen)"Скрыть отдельные эксперименты" else "Отдельные эксперименты")}
            if(experimentsOpen){
                OutlinedButton(onClick={amount="";error=null;action=2},enabled=account!=null&&!busy){Text("Новый счёт")}
                Text("Новый счёт отделяет статистику; предыдущие данные сохраняются.",style=MaterialTheme.typography.bodySmall)
                TextButton(onClick={scope.launch{try{archived=withContext(Dispatchers.IO){manager.archives()};archivesOpen=true}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Ошибка истории"}}}){Text("Предыдущие счета")}
            }
            if(action==0)error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        }
    }
    if(action!=0){
        val value=amount.trim().replace(',','.').toDoubleOrNull()
        AlertDialog(onDismissRequest={if(!busy)action=0},title={Text(when(action){1->"Пополнить виртуальный счёт";3->"Снять виртуальные средства";else->"Начать новый счёт"})},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedTextField(amount,{amount=it},label={Text("Сумма USDT")},singleLine=true,enabled=!busy)
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){listOf(100,500,1000).forEach{n->FilterChip(selected=amount==n.toString(),onClick={amount=n.toString()},enabled=!busy,label={Text(n.toString())})}}
                Text(when(action){1->"Пополнение не является торговой прибылью.";3->"Снять можно только свободные средства. Сумма не учитывается как торговый убыток.";else->"Открытые позиции должны быть завершены. Автовход выключится; включите его после настройки риска. Фильтр прогнозов сохраняется."},style=MaterialTheme.typography.bodySmall)
                error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            }
        },confirmButton={TextButton(enabled=value!=null&&validVirtualAmount(value)&&!busy&&(action!=3||(account!=null&&account.uncertain==0&&value<=account.available)),onClick={val kind=action;val v=checkNotNull(value);busy=true;scope.launch{try{withContext(Dispatchers.IO){when(kind){1->manager.deposit(v);3->manager.withdraw(v);else->manager.newAccount(v)}};action=0;error=null;onChanged()}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Ошибка операции"}finally{busy=false}}}){Text(when(action){1->"Пополнить";3->"Снять";else->"Создать"})}},dismissButton={TextButton(enabled=!busy,onClick={action=0}){Text("Отмена")}})
    }
    if(archivesOpen) AlertDialog(onDismissRequest={archivesOpen=false},title={Text("Архив виртуальных счетов")},text={
        LazyColumn(Modifier.heightIn(max=320.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            if(archived.isEmpty())item{CoreListSection("Архив счетов","",0,"wallet","Архив пуст")}
            items(archived,key={it.id}){a->Column{Text("Счёт №${a.id} · ${a.closed} сделок",style=MaterialTheme.typography.titleMedium);Text("Старт ${price(a.initial)} · пополнено ${price(a.deposits)} · снято ${price(a.withdrawals)}");Text("Чистый P&L ${price(a.net)} USDT")}}
        }
    },confirmButton={TextButton(onClick={archivesOpen=false}){Text("Закрыть")}})
}
