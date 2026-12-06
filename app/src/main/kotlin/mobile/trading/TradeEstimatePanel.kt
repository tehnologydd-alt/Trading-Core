package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.RoundingMode
import core.TradeEstimate

@Composable internal fun TradeEstimatePanel(long:Boolean,entry:BigDecimal,stop:BigDecimal,quantities:List<BigDecimal>,targets:List<BigDecimal>,fee:BigDecimal,labels:List<String> = targets.indices.map{"TP"+(it+1)}){
    val estimate=remember(long,entry,stop,quantities,targets,fee){runCatching{TradeEstimate.calculate(long,entry,stop,quantities,targets,fee)}.getOrNull()}?:return
    fun money(n:BigDecimal)=n.setScale(6,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    var expanded by remember{mutableStateOf(false)}
    OutlinedButton(onClick={expanded=!expanded}){Text(if(expanded)"Скрыть расчёт TP / SL" else "Расчёт TP / SL · USDT")}
    if(expanded){
        Text("Расчёт полного плана · не фактические исполнения",style=MaterialTheme.typography.labelSmall)
        estimate.targets.forEachIndexed{i,t->
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text((labels.getOrNull(i)?:"Цель")+" · "+t.price.stripTrailingZeros().toPlainString(),style=MaterialTheme.typography.bodySmall)
                Text(money(t.net)+" USDT",color=if(t.net.signum()>=0)Positive else Negative)
            }
            Text("Объём "+t.qty.stripTrailingZeros().toPlainString()+" · накоплено "+money(t.cumulative)+" USDT",style=MaterialTheme.typography.labelSmall)
        }
        Text("Исходный SL · "+money(estimate.stopNet)+" USDT",color=if(estimate.stopNet.signum()>=0)Positive else Negative)
        Text("Все цели · "+money(estimate.totalNet)+" USDT",color=if(estimate.totalNet.signum()>=0)Positive else Negative)
        Text("Комиссии всех целей ≈ "+money(estimate.totalFees)+" USDT · без funding и проскальзывания",style=MaterialTheme.typography.labelSmall)
    }
}
