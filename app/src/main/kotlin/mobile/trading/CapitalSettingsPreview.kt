package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import core.CapitalCalculator
import core.RiskPolicy
import core.PositionSizing
import java.math.BigDecimal
import java.math.RoundingMode

@Composable internal fun CapitalSettingsPreview(policy:RiskPolicy,balance:BigDecimal?,available:BigDecimal?,exchange:Boolean,stale:Boolean=false,saved:Boolean=true){
    val c=CapitalCalculator.preview(BigDecimal.valueOf(policy.maxNotional),policy.leverage,balance,available,exchange)
    fun fmt(v:BigDecimal?)=v?.setScale(4,RoundingMode.HALF_UP)?.stripTrailingZeros()?.toPlainString()?:"—"
    fun money(v:BigDecimal?)=fmt(v)+(if(v!=null)" USDT" else "")
    TradeVisualCard("Расчёт капитала"){
        Text(if(saved)"По сохранённым настройкам" else "Черновик · сохраните, чтобы применить к новым сделкам",style=MaterialTheme.typography.labelSmall,color=if(saved)Positive else Amber)
        if(stale)Text("Последний снимок баланса · устарел",color=Amber,style=MaterialTheme.typography.labelSmall)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            TradeMetric("Капитал",money(balance),Modifier.weight(1f))
            TradeMetric("Свободно",money(available),Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            TradeMetric(if(policy.sizing.exact)"Сумма входа" else "Макс. маржа",money(c.margin),Modifier.weight(1f))
            TradeMetric("Плечо",policy.leverage.toString()+"×",Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            TradeMetric("Номинал заявки",money(c.nominal),Modifier.weight(1f))
            TradeMetric("Комиссия входа ≈",money(c.entryFee),Modifier.weight(1f))
        }
        Text("Нужно на вход ≈ "+money(c.entryFunds),style=MaterialTheme.typography.bodyMedium)
        if(exchange)Text("С учётом резерва 5%: свободно нужно ≥ "+money(c.minimumAvailable),style=MaterialTheme.typography.bodySmall)
        Text("После входа останется ≈ "+money(c.availableAfter),style=MaterialTheme.typography.bodySmall)
        Text("Доля капитала: "+(c.capitalSharePercent?.let{fmt(it)+"%"}?:"—"),style=MaterialTheme.typography.bodySmall)
        Text("По доступным средствам: "+(c.affordableCount?.toString()?:"—")+" поз. · настройка максимум "+policy.maxPositions+" одновременно",style=MaterialTheme.typography.bodySmall)
        if(c.nominalCapExceeded)Text("Номинал превышает действующий предел 1000 USDT DEMO/LIVE.",color=Amber,style=MaterialTheme.typography.bodySmall)
        if(available!=null&&available<c.minimumAvailable)Text("Недостаточно свободных средств для полной заданной суммы.",color=Amber,style=MaterialTheme.typography.bodySmall)
        else if(available!=null&&!stale&&!c.nominalCapExceeded)Text("По свободным средствам сумма помещается · это не допуск к сделке.",color=Positive,style=MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("Пример движения цены на 1% · LONG",style=MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            TradeMetric("Рост +1% ≈",money(c.exampleUpNet),Modifier.weight(1f))
            TradeMetric("Падение −1% ≈",money(c.exampleDownNet),Modifier.weight(1f))
        }
        Text("Модельная комиссия 0,05% за сторону. Это пример, не прогноз и не максимальный убыток. Конкретные SL, TP, объёмы и чистый P&L — в карточке прогноза. Без funding, проскальзывания и проверки ликвидации.",style=MaterialTheme.typography.labelSmall)
        if(policy.sizing==PositionSizing.RISK)Text("Выбран режим по риску: фактическая маржа может быть меньше. Для заданной суммы выберите «По сумме».",color=Amber,style=MaterialTheme.typography.bodySmall)
    }
}
