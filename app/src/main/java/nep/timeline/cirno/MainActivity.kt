package nep.timeline.cirno

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import nep.timeline.cirno.screen.AnnouncementHost
import nep.timeline.cirno.screen.MainScreen
import nep.timeline.cirno.ui.AppBackground
import nep.timeline.cirno.ui.CirnoTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CirnoTheme {
                AppBackground {
                    // 公告横条叠在整个主界面之上: 启动时后台拉一次, 拿到就显示小横条.
                    AnnouncementHost {
                        MainScreen()
                    }
                }
            }
        }
    }
}
