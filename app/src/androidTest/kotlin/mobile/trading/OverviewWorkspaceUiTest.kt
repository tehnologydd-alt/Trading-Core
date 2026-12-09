package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import core.*
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OverviewWorkspaceUiTest{
    @get:Rule val compose=createComposeRule()
    private fun capture(name:String){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=checkNotNull(context.getExternalFilesDir("overview-visual"))
        dir.mkdirs()
        File(dir,name+".png").outputStream().use{out->check(compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,out))}
    }
    private fun market(symbol:String,px:Double,source:AccountEnvironment=AccountEnvironment.LIVE)=FeedStatus(
        symbol=symbol,price=px,flow=Flow(1700000000000L,.18,-.12),phase=Phase.RANGE,reason="NO_CONFIRMED_SETUP",
        candles=(0..29).map{i->val v=px*(1+(i%7-3)*.001);Candle(1700000000000L+i*60000L,v,v*1.002,v*.998,v*1.001)},
        tradeAge=84,depthAge=32,marketEventAge=46,sampledElapsedMs=1000,environment=source
    )
    @Test fun freshnessDoesNotTreatStoppedOrOldFeedAsLive(){
        val m=market("SOLUSDT",62.84)
        assertTrue(overviewHealth(m,true,1000).trades)
        assertFalse(overviewHealth(m,true,1000).book)
        assertFalse(overviewHealth(m,false,1000).analysis)
        assertFalse(overviewHealth(m,true,7000).trades)
        assertEquals(1084L,overviewAge(84L,1000L,2000L))
        assertNull(overviewAge(null,1000L,2000L))
    }
    @Test fun selectionUpdatesAllMarketCardsAndSource(){
        val live=mapOf("SOLUSDT" to market("SOLUSDT",62.84),"DOGEUSDT" to market("DOGEUSDT",.05028))
        val demo=mapOf("SOLUSDT" to market("SOLUSDT",63.1,AccountEnvironment.DEMO))
        var source by mutableStateOf("LIVE")
        var symbol by mutableStateOf("SOLUSDT")
        compose.setContent{CoreDesignTheme{
            val data=if(source=="LIVE")live else demo
            Column(Modifier.width(340.dp).fillMaxHeight().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                CoreSegments(listOf("LIVE","DEMO"),source){source=it;symbol="SOLUSDT"}
                OverviewFavorites(data.keys.toList(),data,symbol,true,1000,{symbol=it},{})
                key(source,symbol){OverviewMarketCards(checkNotNull(data[symbol]),true,1000){}}
            }
        }}
        compose.onNodeWithTag("overview-market-SOLUSDT").assertExists()
        compose.onNodeWithTag("overview-candle-chart").assertExists()
        capture("01-market")
        compose.onNodeWithTag("overview-asset-DOGEUSDT").performClick()
        compose.onNodeWithTag("overview-market-DOGEUSDT").assertExists()
        compose.onNodeWithTag("overview-market-SOLUSDT").assertDoesNotExist()
        compose.onNodeWithText("DEMO").performClick()
        compose.onNodeWithText("Binance Futures · DEMO · M1").assertExists()
        compose.onNodeWithTag("overview-market-DOGEUSDT").assertDoesNotExist()
    }
    @Test fun overviewSummaryAndSystemAreVisible(){
        val m=market("SOLUSDT",62.84)
        val data=mapOf(m.symbol to m)
        var system by mutableStateOf(false)
        compose.setContent{CoreDesignTheme{
            Column(Modifier.width(340.dp).fillMaxHeight().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                OverviewMonitorCard(MonitorStatus(true),"LIVE",listOf(m.symbol),data,1000){system=true}
                if(!system){
                    OverviewForecasts("LIVE",LedgerSummary(24,18,42)){}
                    OverviewWallet(PaperAccount(43.63,20.0,2,0,40,1.0),true){}
                }else OverviewSystem(MonitorStatus(true),"LIVE",listOf(m.symbol),data,1000,null,0,{},{system=false})
            }
        }}
        compose.onNodeWithText("Прогнозы · LIVE").assertIsDisplayed()
        compose.onNodeWithText("Виртуальный счёт").assertExists()
        capture("02-summary")
        compose.onNodeWithText("›").performClick()
        compose.onNodeWithText("Состояние наблюдения").assertExists()
        compose.onNodeWithText("Подключение рынка · LIVE").assertExists()
        capture("03-system")
    }
}
