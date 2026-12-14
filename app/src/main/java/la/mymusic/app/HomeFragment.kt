package la.mymusic.app

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import la.mymusic.app.databinding.FragmentListBinding
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler

/** Home feed: topics picked with chips at the top. */
class HomeFragment : Fragment() {

    private var _b: FragmentListBinding? = null
    private val b get() = _b!!

    private val adapter = VideoAdapter(compact = false) { WatchActivity.open(requireContext(), it) }
    private var tab = YtRepository.homeTabs.first()

    // paging state for whichever kind of list is showing
    private var kioskUrl: String? = null
    private var searchHandler: SearchQueryHandler? = null
    private var nextPage: Page? = null
    private var loadJob: Job? = null
    private var moreJob: Job? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentListBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.list.layoutManager = requireContext().feedLayoutManager()
        b.list.adapter = adapter
        b.list.onNearEnd(::loadMore)
        b.swipe.setOnRefreshListener { load(refresh = true) }

        b.chips.isSingleSelection = true
        b.chips.isSelectionRequired = true
        YtRepository.homeTabs.forEach { t ->
            b.chips.addView(Chip(requireContext()).apply {
                id = View.generateViewId()
                text = getString(t.label)
                isCheckable = true
                isCheckedIconVisible = false
                setOnClickListener {
                    if (tab != t) {
                        tab = t
                        load(refresh = false)
                    }
                }
            })
        }
        (b.chips.getChildAt(YtRepository.homeTabs.indexOf(tab)) as Chip).isChecked = true

        if (adapter.items.isEmpty()) load(refresh = false)
    }

    private fun load(refresh: Boolean) {
        loadJob?.cancel()
        moreJob?.cancel()
        val t = tab
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            b.status.visibility = View.GONE
            if (!refresh) {
                adapter.submit(emptyList())
                b.progress.visibility = View.VISIBLE
            }
            try {
                val page = if (t.kiosk != null) {
                    val (p, url) = YtRepository.kiosk(t.kiosk)
                    kioskUrl = url; searchHandler = null
                    p
                } else {
                    val (p, h) = YtRepository.search(t.query.orEmpty(), music = false)
                    searchHandler = h; kioskUrl = null
                    p
                }
                nextPage = page.next
                adapter.submit(page.items)
                b.list.scrollToPosition(0)
                if (page.items.isEmpty()) showStatus(getString(R.string.no_results))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                adapter.submit(emptyList())
                showStatus(getString(R.string.error_load, e.message ?: e.javaClass.simpleName))
            } finally {
                // The view may already be gone if the screen closed while loading.
                _b?.progress?.visibility = View.GONE
                _b?.swipe?.isRefreshing = false
            }
        }
    }

    private fun loadMore() {
        val page = nextPage ?: return
        if (moreJob?.isActive == true || loadJob?.isActive == true) return
        val url = kioskUrl
        val handler = searchHandler
        moreJob = viewLifecycleOwner.lifecycleScope.launch {
            runCatching {
                when {
                    url != null -> YtRepository.kioskMore(url, page)
                    handler != null -> YtRepository.searchMore(handler, page)
                    else -> null
                }
            }.onSuccess {
                nextPage = it?.next
                it?.let { p -> adapter.append(p.items) }
            }.onFailure { if (it is CancellationException) throw it; nextPage = null }
        }
    }

    private fun showStatus(text: String) {
        b.status.text = text
        b.status.visibility = View.VISIBLE
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }
}
