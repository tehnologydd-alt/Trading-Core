package mobile.trading
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.*

@Composable internal fun DemoRiskPanel(store:DemoRiskStore,mode:String="DEMO",snapshot:DemoSnapshot?=null,stale:Boolean=false,visual:VisualCycle?=null,afterSummary:@Composable (Int)->Unit={}){
    var saved by remember(store){mutableStateOf<RiskPolicy?>(null)}
    var draft by remember(store){mutableStateOf<RiskPolicy?>(null)}
    var amount by remember(store){mutableStateOf("")}
    var loss by remember(store){mutableStateOf("")}
    var error by remember(store){mutableStateOf<String?>(null)}
    var busy by remember(store){mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(store){
        try{val p=withContext(Dispatchers.IO){store.read()};saved=p;draft=p.copy(sizing=PositionSizing.AMOUNT);amount=tradeNumber(p.maxNotional);loss=if(p.maxTradeLoss>0)tradeNumber(p.maxTradeLoss)else ""}
        catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Ошибка чтения"}
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        val p=draft?:return@Column
        SimpleTradeSettings(mode,p,amount,loss,snapshot?.wallet?.toBigDecimalOrNull(),snapshot?.available?.toBigDecimalOrNull(),stale,busy,{amount=it},{loss=it},{draft=it})
        TradeProtectionDetails(p,busy,{draft=it},true)
        val m=tradeInput(amount,1.0);val l=tradeInput(loss,0.01)
        val next=if(m!=null&&l!=null)p.copy(maxNotional=m,maxTradeLoss=l)else null
        if(saved?.maxTradeLoss==0.0)Text("Укажите лимит убытка и сохраните новые настройки. До сохранения действует прежний профиль.",color=Amber,style=MaterialTheme.typography.bodySmall)
        Button(onClick={val n=next?:return@Button;busy=true;scope.launch{try{withContext(Dispatchers.IO){store.save(n)};saved=n;draft=n;error=null}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Ошибка сохранения"}finally{busy=false}}},enabled=!busy&&next!=null&&next!=saved,modifier=Modifier.fillMaxWidth()){Text("Сохранить настройки "+mode)}
        afterSummary(saved?.targetCount?:p.targetCount)
    }
}
