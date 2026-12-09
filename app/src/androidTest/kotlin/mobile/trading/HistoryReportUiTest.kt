package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import core.*
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HistoryReportUiTest {
    @get:Rule val compose=createComposeRule()
    private fun capture(name:String){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=checkNotNull(context.getExternalFilesDir("history-visual"))
        dir.mkdirs()
        File(dir,name+".png").outputStream().use{out->
            check(compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,out))
        }
    }
    @Test fun capitalChartIsVisibleWithoutExpansion(){
        val totals=ResultStats().add(5.0).add(-20.0).add(-41.37)
        val points=listOf(BalancePoint(1700000000000,100.0),BalancePoint(1700000060000,105.0),BalancePoint(1700000120000,85.0),BalancePoint(1700000180000,43.63))
        val data=StatisticsSnapshot(TradingStats(totals,emptyMap(),points,61.37,100.0),ForecastMethodStats(emptyMap(),emptyMap()),CapitalCycle(1,100.0,0.0,-56.37,0.0,false))
        compose.setContent{CoreDesignTheme{
            Column(Modifier.width(320.dp).fillMaxHeight().verticalScroll(rememberScrollState())){
                CapitalDynamicsCard(data)
            }
        }}
        compose.onNodeWithText("Капитал и динамика").assertIsDisplayed()
        compose.onNodeWithTag("capital-history-chart").assertIsDisplayed()
        compose.onNodeWithText("43.63").assertIsDisplayed()
        compose.onNodeWithText("-56.37%").assertIsDisplayed()
        compose.onNodeWithText("Финансовый цикл №1").assertExists()
        capture("01-capital")
    }
    @Test fun methodsAndTradeReportUseVisibleFinancialCards(){
        val stats=ResultStats().add(2.84).add(-4.21)
        val p=PaperPosition("book:history-visual","DOGEUSDT",Side.SHORT,1700000000000L,.05028,100.0,.0005,realized=-4.21,fees=.005,status=PaperStatus.CLOSED,endedAt=1700000180000L,exit=.05061,closeReason="STOP")
        compose.setContent{CoreDesignTheme{
            Column(Modifier.width(320.dp).fillMaxHeight().verticalScroll(rememberScrollState())){
                StatMethodCard("Пробой","1.0",stats,"USDT",4.21)
                ClosedTradeReport(p,null)
            }
        }}
        compose.onNodeWithText("Пробой").assertIsDisplayed()
        compose.onNodeWithText("-1.37 USDT").assertIsDisplayed()
        compose.onNodeWithText("DOGEUSDT").assertExists()
        compose.onNodeWithText("-4.21 $").assertExists()
        compose.onNodeWithText("TP1").assertExists()
        capture("02-methods-journal")
    }
    @Test fun filterComparisonKeepsRealAndControlAmountsSeparate(){
        compose.setContent{CoreDesignTheme{
            Column(Modifier.width(320.dp).fillMaxHeight().verticalScroll(rememberScrollState())){
                VirtualFilterDashboard(listOf(
                    QualityCohort(60,"PASS",5,3,0,3,0,-3.01,-12.73,0.0,listOf(0,0,0)),
                    QualityCohort(60,"CONTROL",20,0,16,11,3,-6.86,0.0,-21.51,listOf(3,1,0)),
                    QualityCohort(60,"UNKNOWN",6,0,4,3,0,-3.02,0.0,-11.59,listOf(0,0,0))
                ),60)
            }
        }}
        compose.onNodeWithText("-12.73 USDT").assertIsDisplayed()
        compose.onNodeWithText("-21.51 USDT").assertExists()
        compose.onNodeWithText("-11.59 USDT").assertExists()
        compose.onNodeWithText("TP3").assertExists()
        capture("03-filter")
    }
}
