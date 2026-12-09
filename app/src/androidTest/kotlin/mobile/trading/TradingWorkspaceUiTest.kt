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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.assertEquals
import java.io.File

@RunWith(AndroidJUnit4::class)
class TradingWorkspaceUiTest {
    @get:Rule val compose=createComposeRule()
    private fun capture(name:String){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=checkNotNull(context.getExternalFilesDir("trading-visual"))
        dir.mkdirs()
        File(dir,name+".png").outputStream().use{out->check(compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,out))}
    }
    @Test fun navigationAndCapitalCards(){
        var page by mutableStateOf("control")
        compose.setContent{CoreDesignTheme{
            Column(Modifier.width(340.dp).fillMaxHeight().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                TradingNavigation(page){page=it}
                if(page=="control")TradingCapital("VIRTUAL",100.0,80.0,20.0,1.61)
                if(page=="positions")TradingPositionTotals(2,20.0,1.61,1)
                if(page=="settings")TradingProfile("VIRTUAL",RiskPolicy(maxNotional=10.0,leverage=75,maxTradeLoss=5.0),2,60){}
                if(page=="system")TradingReadiness(listOf("Фоновое наблюдение" to true,"Сверка позиций" to null))
            }
        }}
        compose.onNodeWithText("Торговый капитал").assertIsDisplayed()
        capture("01-control")
        for(v in listOf("positions","settings","system","control")){
            compose.onNodeWithTag("trading-"+v).performClick()
            compose.runOnIdle{assertEquals(v,page)}
            if(v!="control")capture("02-"+v)
        }
    }
    @Test fun fastParametersChangeDraft(){
        var policy by mutableStateOf(RiskPolicy(maxNotional=10.0,leverage=5,maxTradeLoss=5.0))
        var amount by mutableStateOf("10")
        var loss by mutableStateOf("5")
        compose.setContent{CoreDesignTheme{
            Column(Modifier.width(340.dp).fillMaxHeight().verticalScroll(rememberScrollState())){
                SimpleTradeSettings("VIRTUAL",policy,amount,loss,java.math.BigDecimal("100"),java.math.BigDecimal("80"),false,false,{amount=it},{loss=it},{policy=it})
            }
        }}
        compose.onNodeWithText("20 $").performClick()
        compose.runOnIdle{assertEquals("20",amount)}
        compose.onNodeWithText("75×").performClick()
        compose.runOnIdle{assertEquals(75,policy.leverage)}
        compose.onNodeWithText("1500.00 $").assertExists()
        capture("03-parameters")
        compose.onNodeWithText("3 TP").performScrollTo().performClick()
        compose.runOnIdle{assertEquals(3,policy.targetCount)}
    }
    @Test fun positionMilestonesDoNotInventUnconfirmedTargets(){
        compose.setContent{CoreDesignTheme{Column(Modifier.width(340.dp)){
            PositionPlanTrack(1,2,1)
        }}}
        compose.onNodeWithText("TP1").assertExists()
        compose.onNodeWithText("TP2").assertExists()
        compose.onNodeWithText("TP3").assertDoesNotExist()
        compose.onNodeWithText("Защита · безубыток").assertExists()
        capture("04-plan")
    }
}
