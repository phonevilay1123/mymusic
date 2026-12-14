package la.mymusic.app

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil.load
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import la.mymusic.app.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val controller: MediaController?
        get() = controllerFuture?.takeIf { it.isDone && !it.isCancelled }?.let { runCatching { it.get() }.getOrNull() }
    private var progressJob: Job? = null

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        ViewCompat.setOnApplyWindowInsetsListener(b.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.updatePadding(top = bars.top)
            b.bottomNav.updatePadding(bottom = bars.bottom)
            // compact bar: 64dp plus the phone's gesture/navigation area
            val barH = (64 * resources.displayMetrics.density).toInt() + bars.bottom
            if (b.bottomNav.layoutParams.height != barH) {
                b.bottomNav.layoutParams = b.bottomNav.layoutParams.apply { height = barH }
            }
            v.updatePadding(bottom = if (ime.bottom > 0) ime.bottom else 0)
            b.bottomNav.visibility = if (ime.bottom > 0) View.GONE else View.VISIBLE
            insets
        }

        b.toolbar.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.action_search -> openSearch()
            }
            true
        }

        b.bottomNav.setOnItemSelectedListener {
            // EQ and settings open on top of the current tab; the tab stays selected.
            when (it.itemId) {
                R.id.nav_eq -> { EqSheet().show(supportFragmentManager, "eq"); return@setOnItemSelectedListener false }
                R.id.nav_settings -> { SettingsDialog.show(this); return@setOnItemSelectedListener false }
            }
            supportFragmentManager.popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
            when (it.itemId) {
                R.id.nav_home -> showTab(TAG_HOME) { HomeFragment() }
                R.id.nav_library -> showTab(TAG_LIBRARY) { LibraryFragment() }
            }
            true
        }

        if (savedInstanceState == null) {
            showTab(TAG_HOME) { HomeFragment() }
            handleIntent(intent)
        }

        b.miniPlayer.setOnClickListener { startActivity(Intent(this, WatchActivity::class.java)) }
        b.btnPlayPause.setOnClickListener {
            controller?.let { if (it.isPlaying) it.pause() else it.play() }
        }
        b.btnNext.setOnClickListener { controller?.seekToNextMediaItem() }

        askNotificationPermission()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getIntExtra(EXTRA_TAB, -1) == TAB_LIBRARY) {
            b.bottomNav.selectedItemId = R.id.nav_library
        }
    }

    /** Keeps each tab alive so switching back does not reload it. */
    private fun showTab(tag: String, create: () -> Fragment) {
        val fm = supportFragmentManager
        val tx = fm.beginTransaction()
        listOf(TAG_HOME, TAG_LIBRARY).forEach { t ->
            fm.findFragmentByTag(t)?.let { if (t == tag) tx.show(it) else tx.hide(it) }
        }
        if (fm.findFragmentByTag(tag) == null) tx.add(R.id.container, create(), tag)
        tx.commit()
    }

    private fun openSearch() {
        if (supportFragmentManager.findFragmentByTag("search") != null) return
        val tx = supportFragmentManager.beginTransaction()
        // Hide the tab underneath, or its videos show through the search results.
        // Going back undoes this together with the search screen.
        listOf(TAG_HOME, TAG_LIBRARY).forEach { t ->
            supportFragmentManager.findFragmentByTag(t)?.let { if (!it.isHidden) tx.hide(it) }
        }
        tx.add(R.id.container, SearchFragment(), "search")
            .addToBackStack("search")
            .commit()
    }

    /** The search screen has its own search box, so hide the top bar there. */
    fun setSearchMode(on: Boolean) {
        b.toolbar.visibility = if (on) View.GONE else View.VISIBLE
    }

    // ---------------------------------------------------------------- mini player

    override fun onStart() {
        super.onStart()
        Updater.resumePendingInstall(this)
        Updater.check(this, lifecycleScope)
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            val c = controller ?: return@addListener
            c.addListener(playerListener)
            refreshMiniPlayer(c)
        }, MoreExecutors.directExecutor())

        progressJob = lifecycleScope.launch {
            while (true) {
                controller?.let { c ->
                    val d = c.duration
                    b.miniProgress.progress = if (d > 0) (c.currentPosition * 1000 / d).toInt() else 0
                }
                delay(500)
            }
        }
    }

    override fun onStop() {
        progressJob?.cancel()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refreshMiniPlayer(player)
    }

    private fun refreshMiniPlayer(player: Player) {
        val has = player.mediaItemCount > 0
        b.miniPlayer.visibility = if (has) View.VISIBLE else View.GONE
        if (!has) return
        val meta = player.mediaMetadata
        b.miniTitle.text = meta.title
        b.miniArtist.text = meta.artist
        if (b.miniThumb.tag != meta.artworkUri) {
            b.miniThumb.tag = meta.artworkUri
            b.miniThumb.load(meta.artworkUri)
        }
        b.btnPlayPause.setImageResource(
            if (player.playWhenReady) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    companion object {
        const val EXTRA_TAB = "tab"
        const val TAB_LIBRARY = 1
        private const val TAG_HOME = "home"
        private const val TAG_LIBRARY = "library"
    }
}
