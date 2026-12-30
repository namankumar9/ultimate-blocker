package neth.iecal.curbox.ui.fragments.main.reducers

import android.app.Activity
import android.os.Bundle
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.R

import android.content.ActivityNotFoundException
import android.content.Intent
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.SieveLink
import neth.iecal.curbox.utils.ViewUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.grayscale.GrayscaleFragment
import neth.iecal.curbox.ui.fragments.main.focus.FocusFragment

class ReducersFragment : Fragment() {
    // Sieve asks the user itself, so the switch only turns on once they allowed it there.
    private val connectSieve = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            Toast.makeText(requireContext(), R.string.edge_paths_connect_failed, Toast.LENGTH_LONG).show()
            return@registerForActivityResult
        }
        val dataStore = DataStoreManager(requireContext())
        lifecycleScope.launch { dataStore.updateKeywordBlockerConfig { it.copy(blockEdgePaths = true) } }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_reducers, container, false)
        val focusCard = view.findViewById<MaterialCardView>(R.id.card_focus)
        val reelBlockerCard = view.findViewById<MaterialCardView>(R.id.card_reels_blocker)
        val autoDndCard = view.findViewById<MaterialCardView>(R.id.card_autodnd)
        setupEdgeSupport(view)
        setupEdgePaths(view)
        
        view.findViewById<MaterialButton>(R.id.btn_help).setOnClickListener {
            ViewUtils.showHelpPopup(it, getString(R.string.help_reducers), "https://curbox.app/docs/reducers/overview/")
        }

        focusCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", FocusFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }
        
        reelBlockerCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.blockertools.reelBlocker.ReelBlockerFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        autoDndCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.blockertools.autodnd.AutoDndFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val reelCounterCard = view.findViewById<MaterialCardView>(R.id.card_reel_counter)
        reelCounterCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.reel_counter.ReelCounterFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }
        
        val grayscaleCard = view.findViewById<MaterialCardView>(R.id.card_grayscale)
        grayscaleCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", GrayscaleFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }
        
        val intentsCard = view.findViewById<MaterialCardView>(R.id.card_intents)
        intentsCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.mindful_messages.MindfulMessagesFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val sipStretchCard = view.findViewById<MaterialCardView>(R.id.card_sip_stretch)
        sipStretchCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.sip_stretch.SipStretchFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val nudgesCard = view.findViewById<MaterialCardView>(R.id.card_nudges)
        nudgesCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.nudges.NudgesFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val scheduledNotificationsCard = view.findViewById<MaterialCardView>(R.id.card_scheduled_notifications)
        scheduledNotificationsCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.scheduled_notifications.ScheduledNotificationsFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val urgeSurfCard = view.findViewById<MaterialCardView>(R.id.card_urge_surf)
        urgeSurfCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.urge_surf.UrgeSurfFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val uiHiderCard = view.findViewById<MaterialCardView>(R.id.card_ui_hider)
        uiHiderCard.isVisible = BuildConfig.SUPPORTS_UI_HIDER
        uiHiderCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider.UiHiderFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val elementBlockerCard = view.findViewById<MaterialCardView>(R.id.card_element_blocker)
        elementBlockerCard.isVisible = BuildConfig.SUPPORTS_UI_HIDER
        elementBlockerCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.blockertools.elementBlocker.ElementBlockerFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val intentsLogCard = view.findViewById<MaterialCardView>(R.id.card_logged_intents)
        intentsLogCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.analytics.IntentsLogFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val advancedAnalyticsCard = view.findViewById<MaterialCardView>(R.id.card_advanced_analytics)
        advancedAnalyticsCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.analytics.AdvancedAnalyticsFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val apiCard = view.findViewById<MaterialCardView>(R.id.card_api)
        apiCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.api.ApiFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val tamperProtectionCard = view.findViewById<MaterialCardView>(R.id.card_tamper_protection)
        tamperProtectionCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.advanced.TamperProtectionFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val serviceProtectionCard = view.findViewById<MaterialCardView>(R.id.card_service_protection)
        serviceProtectionCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.advanced.ServiceProtectionFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val selfAwarenessHeader = view.findViewById<View>(R.id.self_awareness_header)
        val selfAwarenessContent = view.findViewById<View>(R.id.self_awareness_content)
        val selfAwarenessArrow = view.findViewById<ImageView>(R.id.self_awareness_arrow)
        selfAwarenessHeader.setOnClickListener {
            val isVisible = selfAwarenessContent.isVisible
            TransitionManager.beginDelayedTransition(view.findViewById(R.id.reducers_root), AutoTransition())
            selfAwarenessContent.isVisible = !isVisible
            selfAwarenessArrow.animate().rotation(if (isVisible) 0f else 90f).start()
        }

        val reducerLogsHeader = view.findViewById<View>(R.id.reducer_logs_header)
        val reducerLogsContent = view.findViewById<View>(R.id.reducer_logs_content)
        val reducerLogsArrow = view.findViewById<ImageView>(R.id.reducer_logs_arrow)
        reducerLogsHeader.setOnClickListener {
            val isVisible = reducerLogsContent.isVisible
            TransitionManager.beginDelayedTransition(view.findViewById(R.id.reducers_root), AutoTransition())
            reducerLogsContent.isVisible = !isVisible
            reducerLogsArrow.animate().rotation(if (isVisible) 0f else 90f).start()
        }

        val advancedHeader = view.findViewById<View>(R.id.advanced_header)
        val advancedContent = view.findViewById<View>(R.id.advanced_content)
        val advancedArrow = view.findViewById<ImageView>(R.id.advanced_arrow)
        advancedHeader.setOnClickListener {
            val isVisible = advancedContent.isVisible
            TransitionManager.beginDelayedTransition(view.findViewById(R.id.reducers_root), AutoTransition())
            advancedContent.isVisible = !isVisible
            advancedArrow.animate().rotation(if (isVisible) 0f else 90f).start()
        }

        return view
    }

    // The switch shows what works right now. A change that waits for the delay shows beside it.
    private fun setupEdgeSupport(view: View) {
        val switch = view.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switch_edge_support)
        val dataStore = neth.iecal.curbox.utils.DataStoreManager(requireContext())
        var live = false
        switch.setOnClickListener {
            val wanted = switch.isChecked
            switch.isChecked = live
            viewLifecycleOwner.lifecycleScope.launch {
                dataStore.updateKeywordBlockerConfig { it.copy(supportEdge = wanted) }
            }
        }
        view.findViewById<neth.iecal.curbox.ui.views.WaitingChangeView>(R.id.waiting_edge_support)
            .bindTo(viewLifecycleOwner, neth.iecal.curbox.data.models.GatedSettingsField.KEYWORD_BLOCKER)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                dataStore.settings.collect { settings ->
                    live = settings.keywordBlockerConfig.supportEdge
                    switch.isChecked = live
                }
            }
        }
    }

    private fun setupEdgePaths(view: View) {
        val section = view.findViewById<View>(R.id.edge_paths)
        val switch = view.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switch_edge_paths)
        val statusText = view.findViewById<TextView>(R.id.text_edge_paths_status)
        val fixButton = view.findViewById<MaterialButton>(R.id.btn_edge_paths_fix)
        val dataStore = DataStoreManager(requireContext())
        var live = false
        var status: String? = null
        switch.setOnClickListener {
            val wanted = switch.isChecked
            switch.isChecked = live
            if (wanted) openSieveConnect()
            else viewLifecycleOwner.lifecycleScope.launch {
                dataStore.updateKeywordBlockerConfig { it.copy(blockEdgePaths = false) }
            }
        }
        fixButton.setOnClickListener {
            if (status == SieveLink.STATUS_NOT_ALLOWED) openSieveConnect()
            else requireContext().packageManager.getLaunchIntentForPackage(SieveLink.PACKAGE)?.let(::startActivity)
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                dataStore.settings.map { it.keywordBlockerConfig.supportEdge to it.keywordBlockerConfig.blockEdgePaths }
                    .distinctUntilChanged()
                    .collectLatest { (supportEdge, blockEdgePaths) ->
                        val context = requireContext()
                        live = blockEdgePaths
                        switch.isChecked = live
                        section.isVisible = supportEdge && (live || SieveLink.isInstalled(context))
                        // Sieve can stop, or be fixed, while this screen is open.
                        while (supportEdge && live) {
                            status = SieveLink.readStatus(context)
                            statusText.text = edgePathsStatusText(status)
                            statusText.isVisible = true
                            fixButton.setText(
                                if (status == SieveLink.STATUS_NOT_ALLOWED) R.string.edge_paths_connect else R.string.edge_paths_open
                            )
                            fixButton.isVisible = status != null && status != SieveLink.STATUS_OK
                            delay(5_000)
                        }
                        statusText.isVisible = false
                        fixButton.isVisible = false
                    }
            }
        }
    }

    private fun openSieveConnect() {
        try {
            connectSieve.launch(Intent(SieveLink.ACTION_CONNECT).setPackage(SieveLink.PACKAGE))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(requireContext(), R.string.edge_paths_connect_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun edgePathsStatusText(status: String?): String {
        val problem = when (status) {
            SieveLink.STATUS_OK -> return getString(R.string.edge_paths_ok)
            null -> R.string.edge_paths_not_installed
            SieveLink.STATUS_NOT_ALLOWED -> R.string.edge_paths_not_allowed
            SieveLink.STATUS_NO_FULL_TUNNEL -> R.string.edge_paths_no_full_tunnel
            SieveLink.STATUS_NO_PAGE_FILTER -> R.string.edge_paths_no_page_filter
            SieveLink.STATUS_NO_CERTIFICATE -> R.string.edge_paths_no_certificate
            SieveLink.STATUS_PROXY -> R.string.edge_paths_proxy
            SieveLink.STATUS_BYPASSED -> R.string.edge_paths_bypassed
            else -> R.string.edge_paths_off
        }
        return getString(R.string.edge_paths_problem, getString(problem))
    }
}
