package mobile.trading
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.math.BigDecimal

@Composable internal fun DemoVerifiedResults(){
    val context=LocalContext.current.applicationContext
    var results by remember{mutableStateOf<List<org.json.JSONObject>>(emptyList())}
    LaunchedEffect(Unit){
        while(true){
            results=withContext(Dispatchers.IO){
                try{
                    val (api,key)=DemoVault(context).read()
                    try{DemoExecutionArchive(context).use{it.settlements(demoFingerprint(api)).values.toList()}}finally{key.fill(0)}
                }catch(e:CancellationException){throw e}catch(_:Exception){emptyList()}
            }
            delay(10_000)
        }
    }
    val verified=results.filter{it.optString("status")=="VERIFIED"}
    val nets=verified.map{it.getString("net").toBigDecimal()}
    val net=nets.fold(BigDecimal.ZERO){a,b->a+b}
    Text("Сверенные циклы: "+verified.size+" · ожидают сверки: "+results.count{it.optString("status")=="PENDING"},style=MaterialTheme.typography.bodySmall)
    if(verified.isNotEmpty()){
        Text("Чистый P&L: "+net.stripTrailingZeros().toPlainString()+" USDT",color=if(net.signum()>=0)Positive else Negative,style=MaterialTheme.typography.titleMedium)
        Text("Плюс: "+nets.count{it.signum()>0}+" · минус: "+nets.count{it.signum()<0}+" · ноль: "+nets.count{it.signum()==0},style=MaterialTheme.typography.bodySmall)
    }
    Text("Только полностью сверенные связанные циклы. Не весь счёт.",style=MaterialTheme.typography.labelSmall)
}
