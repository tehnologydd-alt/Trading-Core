package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.util.Date

@Composable internal fun DemoPanel(){
    val context=LocalContext.current
    val vault=remember{DemoVault(context.applicationContext)}
    val client=remember{DemoClient()}
    var configured by remember{mutableStateOf(vault.exists())}
    var api by remember{mutableStateOf("")}
    var secret by remember{mutableStateOf("")}
    var snapshot by remember{mutableStateOf<DemoSnapshot?>(null)}
    var error by remember{mutableStateOf<String?>(null)}
    var busy by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    fun refresh(){
        if(busy)return
        busy=true;error=null;snapshot=null
        scope.launch{
            try{val pair=withContext(Dispatchers.IO){vault.read()};try{snapshot=client.snapshot(pair.first,pair.second)}finally{pair.second.fill(0)}}
            catch(e:CancellationException){throw e}
            catch(e:Exception){error=if(e is IllegalStateException)e.message?:"Ошибка DEMO" else "Ошибка DEMO: "+e.javaClass.simpleName}
            finally{busy=false}
        }
    }
    SectionHeading("Binance DEMO","USDⓈ-M Futures · чтение тестового счёта")
    Card(Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            StatusPill(if(busy)"Подключение" else if(snapshot!=null)"Снимок получен" else if(configured)"Ключ сохранён" else "Не подключён",if(snapshot!=null)Positive else Amber)
            Text("Вводите только HMAC API-ключи тестового счёта Binance. Хранение на телефоне с Android Keystore. Ключи не включаются в архив Trading Core.")
            if(!configured){
                OutlinedTextField(api,{api=it},label={Text("DEMO API key")},singleLine=true,visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth(),enabled=!busy)
                OutlinedTextField(secret,{secret=it},label={Text("DEMO secret key")},singleLine=true,visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth(),enabled=!busy)
                Button(enabled=!busy&&api.isNotBlank()&&secret.isNotBlank(),onClick={
                    val key=api.trim();val token=secret.trim();busy=true;error=null
                    scope.launch{
                        val bytes=token.toByteArray(Charsets.UTF_8)
                        try{
                            val data=client.snapshot(key,bytes)
                            withContext(Dispatchers.IO){vault.save(key,token)}
                            configured=true;snapshot=data;api="";secret=""
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){error=if(e is IllegalStateException)e.message?:"Ошибка DEMO" else "Ошибка DEMO: "+e.javaClass.simpleName}
                        finally{bytes.fill(0);busy=false}
                    }
                }){Text("Проверить и подключить")}
            }else{
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Button(onClick={refresh()},enabled=!busy){Text("Обновить")}
                    OutlinedButton(onClick={busy=true;scope.launch{
                        try{withContext(Dispatchers.IO){vault.clear()};configured=false;snapshot=null;error=null}
                        catch(e:CancellationException){throw e}
                        catch(e:Exception){error="Не удалось удалить ключ"}
                        finally{busy=false}
                    }},enabled=!busy){Text("Отключить")}
                }
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        }
    }
    snapshot?.let{s->
        Card(Modifier.fillMaxWidth()){
            Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("DEMO · баланс USDT",style=MaterialTheme.typography.titleMedium)
                Text(s.wallet,style=MaterialTheme.typography.headlineMedium)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){MetricTile("Доступно",s.available,Modifier.weight(1f));MetricTile("Плавающий P&L",s.pnl,Modifier.weight(1f))}
                Text("Снимок: "+Date(s.received).toString(),style=MaterialTheme.typography.bodySmall)
            }
        }
        SectionHeading("Позиции · ${s.positions.size}","Все активы тестового счёта")
        if(s.positions.isEmpty())Text("Открытых позиций нет")
        s.positions.forEach{p->Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text("${p.symbol} · ${p.side}",style=MaterialTheme.typography.titleMedium)
            Text("Объём ${p.amount} · вход ${p.entry}")
            Text("Mark ${p.mark} · P&L ${p.pnl} USDT")
            Text("Ликвидация ${p.liquidation}")
        }}}
        SectionHeading("Обычные ордера · ${s.orders.size}","Данные Binance DEMO")
        if(s.orders.isEmpty())Text("Нет открытых ордеров")
        s.orders.forEach{DemoOrderCard(it)}
        SectionHeading("Условные ордера","TP/SL и другие algo-ордера")
        if(s.conditionalOrders==null)Text(s.conditionalError?:"Не проверены",color=Amber)
        else if(s.conditionalOrders.isEmpty())Text("Нет открытых условных ордеров")
        else s.conditionalOrders.forEach{DemoOrderCard(it)}
    }
    Text("Отдельный снимок DEMO; не смешивается с виртуальной статистикой. Отправка, изменение и отмена биржевых ордеров пока отключены. Virtual продолжает работать независимо.",style=MaterialTheme.typography.bodySmall)
}
@Composable private fun DemoOrderCard(o:DemoOrder){
    Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
        Text("${o.symbol} · ${o.side} · ${o.type}",style=MaterialTheme.typography.titleMedium)
        Text("Цена/триггер ${o.price} · объём ${o.quantity}")
        Text("ID ${o.id} · ${o.status}",style=MaterialTheme.typography.bodySmall)
    }}
}
