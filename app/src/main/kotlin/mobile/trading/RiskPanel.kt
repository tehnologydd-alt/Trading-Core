package mobile.trading
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import core.*
import kotlinx.coroutines.*
import java.math.BigDecimal

@Composable internal fun RiskPanel(manager:PaperManager,account:PaperAccount?=null,onChanged:()->Unit={},showWallet:Boolean=true){
    var saved by remember(manager){mutableStateOf<RiskPolicy?>(null)}
    var draft by remember(manager){mutableStateOf<RiskPolicy?>(null)}
    var amount by remember(manager){mutableStateOf("")}
    var loss by remember(manager){mutableStateOf("")}
    var error by remember(manager){mutableStateOf<String?>(null)}
    var busy by remember(manager){mutableStateOf(false)}
    var wallet by remember(manager){mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(manager){
        try{val p=withContext(Dispatchers.IO){manager.risk()};saved=p;draft=p.copy(sizing=PositionSizing.AMOUNT);amount=tradeNumber(p.maxNotional);loss=if(p.maxTradeLoss>0)tradeNumber(p.maxTradeLoss)else ""}
        catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Ошибка чтения"}
    }
    error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    val p=draft?:return
    SimpleTradeSettings("VIRTUAL",p,amount,loss,account?.balance?.let{BigDecimal.valueOf(it)},account?.available?.let{BigDecimal.valueOf(it)},false,busy,{amount=it},{loss=it},{draft=it}){
        if(showWallet){TextButton(onClick={wallet=!wallet}){Text(if(wallet)"Скрыть кошелёк" else "Изменить капитал")}
        if(wallet)WalletPanel(manager,account,onChanged)}
    }
    TradeProtectionDetails(p,busy,{draft=it},false)
    val m=tradeInput(amount,1.0);val l=tradeInput(loss,0.01)
    val next=if(m!=null&&l!=null)p.copy(maxNotional=m,maxTradeLoss=l)else null
    if(saved?.maxTradeLoss==0.0)Text("Укажите лимит убытка и сохраните новые настройки. До сохранения действует прежний профиль.",color=Amber,style=MaterialTheme.typography.bodySmall)
    Button(onClick={val n=next?:return@Button;busy=true;scope.launch{try{withContext(Dispatchers.IO){manager.configureRisk(n)};saved=n;draft=n;error=null;onChanged()}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Ошибка сохранения"}finally{busy=false}}},enabled=!busy&&next!=null&&next!=saved,modifier=Modifier.fillMaxWidth()){Text("Сохранить настройки")}
}
