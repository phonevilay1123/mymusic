package la.mymusic.app

import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import la.mymusic.app.databinding.FragmentListBinding
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler

class SearchFragment : Fragment() {

    private var _b: FragmentListBinding? = null
    private val b get() = _b!!

    private var music = false
    private val bigAdapter = VideoAdapter(compact = false, ::open)
    private val smallAdapter = VideoAdapter(compact = true, ::open)
    private val adapter get() = if (music) smallAdapter else bigAdapter
    private val suggestionAdapter = SuggestionAdapter { q ->
        b.searchInput.setText(q)
        b.searchInput.setSelection(q.length)
        search(q)
    }

    private var lastQuery = ""
    private var handler: SearchQueryHandler? = null
    private var nextPage: Page? = null
    private var searchJob: Job? = null
    private var moreJob: Job? = null
    private var suggestJob: Job? = null
    private var showSuggestions = true

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentListBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.searchBar.visibility = View.VISIBLE
        b.btnBack.setOnClickListener { parentFragmentManager.popBackStack() }
        b.swipe.isEnabled = false

        b.list.layoutManager = requireContext().feedLayoutManager(compact = music)
        b.list.adapter = adapter
        b.list.onNearEnd(::loadMore)
        b.suggestions.layoutManager = LinearLayoutManager(requireContext())
        b.suggestions.adapter = suggestionAdapter

        listOf(false to R.string.filter_videos, true to R.string.filter_music).forEach { (isMusic, label) ->
            b.chips.addView(Chip(requireContext()).apply {
                id = View.generateViewId()
                isCheckedIconVisible = false
                text = getString(label)
                isCheckable = true
                setOnClickListener {
                    isChecked = true
                    if (music != isMusic) {
                        music = isMusic
                        b.list.layoutManager = requireContext().feedLayoutManager(compact = music)
                        b.list.adapter = adapter
                        if (lastQuery.isNotBlank()) search(lastQuery)
                    }
                }
            })
        }
        b.chips.isSingleSelection = true
        b.chips.isSelectionRequired = true
        // Mark the current choice after the chips are in the group (set earlier, it is lost).
        (b.chips.getChildAt(if (music) 1 else 0) as Chip).isChecked = true

        b.searchInput.setOnEditorActionListener { v, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || enter) {
                search(v.text.toString())
                true
            } else false
        }
        b.searchInput.doAfterTextChanged { text -> suggest(text?.toString().orEmpty()) }

        if (lastQuery.isEmpty()) {
            b.searchInput.requestFocus()
            b.searchInput.post {
                requireContext().getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(b.searchInput, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun open(v: VideoItem) = WatchActivity.open(requireContext(), v)

    private fun suggest(text: String) {
        suggestJob?.cancel()
        if (!showSuggestions) {
            showSuggestions = true
            return
        }
        if (text.isBlank() || text == lastQuery) {
            b.suggestions.visibility = View.GONE
            return
        }
        suggestJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(250)
            val list = YtRepository.suggestions(text)
            suggestionAdapter.items = list
            b.suggestions.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun search(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        lastQuery = q
        suggestJob?.cancel()
        b.suggestions.visibility = View.GONE
        b.searchInput.clearFocus()
        requireContext().getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(b.searchInput.windowToken, 0)

        searchJob?.cancel()
        moreJob?.cancel()
        searchJob = viewLifecycleOwner.lifecycleScope.launch {
            b.status.visibility = View.GONE
            b.nearHint.visibility = View.GONE
            adapter.submit(emptyList())
            b.progress.visibility = View.VISIBLE
            try {
                val r = YtRepository.searchNear(q, music)
                val page = r.page
                handler = r.handler
                nextPage = page.next
                adapter.submit(page.items)
                b.list.scrollToPosition(0)
                if (page.items.isEmpty()) showStatus(getString(R.string.no_results))
                else r.nearQuery?.let { near ->
                    b.nearHint.text = getString(R.string.near_results, q, near)
                    b.nearHint.visibility = View.VISIBLE
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showStatus(getString(R.string.error_load, e.message ?: e.javaClass.simpleName))
            } finally {
                _b?.progress?.visibility = View.GONE
            }
        }
    }

    private fun loadMore() {
        val page = nextPage ?: return
        val h = handler ?: return
        if (moreJob?.isActive == true || searchJob?.isActive == true) return
        moreJob = viewLifecycleOwner.lifecycleScope.launch {
            runCatching { YtRepository.searchMore(h, page) }.onSuccess {
                nextPage = it.next
                adapter.append(it.items)
            }.onFailure { if (it is CancellationException) throw it; nextPage = null }
        }
    }

    private fun showStatus(text: String) {
        b.status.text = text
        b.status.visibility = View.VISIBLE
    }

    override fun onResume() {
        super.onResume()
        (activity as? MainActivity)?.setSearchMode(true)
    }

    override fun onPause() {
        (activity as? MainActivity)?.setSearchMode(false)
        super.onPause()
    }

    override fun onDestroyView() {
        // Coming back to this screen should not pop the suggestions up again.
        showSuggestions = false
        _b = null
        super.onDestroyView()
    }
}
