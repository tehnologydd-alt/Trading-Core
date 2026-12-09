package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VirtualFilterDashboardUiTest {
    @get:Rule val compose=createComposeRule()

    @Test fun separatesWalletAndControlAndSelectsHistoricalThreshold(){
        val rows=listOf(
            QualityCohort(60,"CONTROL",20,0,16,11,3,-6.86,0.0,-21.51,listOf(3,1,0)),
            QualityCohort(60,"PASS",5,3,0,3,0,-3.01,-12.73,0.0,listOf(0,0,0)),
            QualityCohort(60,"UNKNOWN",6,0,4,3,0,-3.02,0.0,-11.59,listOf(0,0,0)),
            QualityCohort(70,"PASS",2,1,0,1,1,0.5,2.25,0.0,listOf(1,0,0))
        )
        compose.setContent{
            CoreDesignTheme{
                Column(Modifier.width(320.dp).fillMaxHeight().verticalScroll(rememberScrollState())){
                    VirtualFilterDashboard(rows,60)
                }
            }
        }
        compose.onNodeWithText("Прошли порог").assertIsDisplayed()
        compose.onNodeWithText("-12.73 USDT").assertIsDisplayed()
        compose.onNodeWithText("-21.51 USDT").assertExists()
        compose.onNodeWithText("-11.59 USDT").assertExists()
        compose.onNodeWithText("+2.25 USDT").assertDoesNotExist()
        compose.onNodeWithTag("quality-threshold-selector").performClick()
        compose.onNodeWithText("От 70/100").performClick()
        compose.onNodeWithText("+2.25 USDT").assertIsDisplayed()
        compose.onNodeWithText("-12.73 USDT").assertDoesNotExist()
        compose.onNodeWithText("-21.51 USDT").assertDoesNotExist()
    }
}
