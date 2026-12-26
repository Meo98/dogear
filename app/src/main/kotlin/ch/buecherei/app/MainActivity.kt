package ch.buecherei.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import ch.buecherei.app.ui.BuechereiThema
import ch.buecherei.app.ui.Navigation

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as App
        setContent {
            BuechereiThema {
                Navigation(sitzung = app.sitzung, api = app.api)
            }
        }
    }
}
