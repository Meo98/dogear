package app.dogear.app

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import app.dogear.app.lesen.readium.NavigatorFragmente
import app.dogear.app.ui.DogearThema
import app.dogear.app.ui.Navigation

// FragmentActivity, weil die Readium-Navigatoren Fragmente sind.
class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Alte Navigatoren nicht wiederherstellen: der Leser baut sie selbst neu (siehe NavigatorFragmente).
        NavigatorFragmente.lieferant = null
        supportFragmentManager.fragmentFactory = NavigatorFragmente
        super.onCreate(savedInstanceState)
        NavigatorFragmente.platzhalterEntfernen(supportFragmentManager)
        enableEdgeToEdge()
        val app = application as App
        setContent {
            DogearThema {
                Navigation(sitzung = app.sitzung, api = app.api, wiedergabe = app.wiedergabe, schlaftimer = app.schlaftimer)
            }
        }
    }
}
