package la.mymusic.app

import android.app.Application
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization

class MyMusicApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        DownloadStore.init(this)
        PlaylistStore.init(this)
        // Lao results and Lao dates ("2 ມື້ກ່ອນ") where YouTube has them.
        NewPipe.init(OkHttpDownloader.instance, Localization("lo", "LA"), ContentCountry("LA"))
    }
}
