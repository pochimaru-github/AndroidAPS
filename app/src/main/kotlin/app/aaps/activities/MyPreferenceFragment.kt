package app.aaps.activities

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.SearchView
import androidx.core.view.MenuProvider
import androidx.core.view.size
import androidx.lifecycle.Lifecycle
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.recyclerview.widget.RecyclerView
import app.aaps.R
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.protection.ProtectionCheck
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventPreferenceChange
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.core.interfaces.utils.SafeParse
import app.aaps.core.keys.BooleanKey
import app.aaps.core.ui.activities.TranslatedDaggerAppCompatActivity
import app.aaps.core.ui.dialogs.OKDialog
import app.aaps.core.ui.elements.AdaptiveClickPreference
import app.aaps.core.ui.toast.ToastUtils
import app.aaps.core.utils.persistent.PersistentStorage
import app.aaps.plugins.configuration.configBuilder.ConfigBuilderPlugin
import dagger.android.support.AndroidSupportInjection
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import javax.inject.Inject

class MyPreferenceFragment : PreferenceFragmentCompat(), SharedPreferences.OnSharedPreferenceChangeListener, MenuProvider {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var sp: SP
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var activePlugin: ActivePlugin
    @Inject lateinit var protectionCheck: ProtectionCheck
    @Inject lateinit var persistentStorage: PersistentStorage
    @Inject lateinit var aapsSchedulers: AapsSchedulers

    private val disposable = CompositeDisposable()
    private var filterText = ""
    private var rootKey: String? = null
    private var pluginIndex = -1
    private var scrollToPref: String? = null

    override fun onAttach(context: Context) {
        AndroidSupportInjection.inject(this)
        super.onAttach(context)
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        this.rootKey = rootKey
        pluginIndex = arguments?.getInt("plugin") ?: -1
        scrollToPref = arguments?.getString("scrollToPref")

        if (pluginIndex != -1) {
            val pluginList = activePlugin.getPluginsList()
            if (pluginIndex < pluginList.size) {
                val p = pluginList[pluginIndex]
                if (p.preferencesId != -1) {
                    setPreferencesFromResource(p.preferencesId, rootKey)
                    p.onPreferenceAdded(preferenceScreen)
                }
            }
        } else {
            setPreferencesFromResource(R.xml.pref_general, rootKey)
            for (p in activePlugin.getPluginsList()) {
                if (p.preferencesId != -1 && (p.isEnabled() || p.showInList(PluginBase.GENERAL))) {
                    addPreferencesFromResource(p.preferencesId)
                    p.onPreferenceAdded(preferenceScreen)
                }
            }
        }

        // Add custom click listener for protected preferences
        for (i in 0 until preferenceScreen.preferenceCount) {
            val p = preferenceScreen.getPreference(i)
            setupProtection(p)
        }

        initSummary(preferenceScreen, pluginIndex != -1)
    }

    private fun setupProtection(p: Preference) {
        if (p is PreferenceGroup) {
            for (i in 0 until p.preferenceCount) {
                setupProtection(p.getPreference(i))
            }
        }
        val key = p.key ?: return
        if (key == rh.gs(app.aaps.core.utils.R.string.key_lock_preferences) ||
            key == rh.gs(app.aaps.core.utils.R.string.key_lock_actions) ||
            key == rh.gs(app.aaps.core.utils.R.string.key_lock_tabs) ||
            key == rh.gs(app.aaps.core.utils.R.string.key_master_password)
        ) {
            val origListener = p.onPreferenceClickListener
            p.setOnPreferenceClickListener { pref ->
                protectionCheck.queryProtection(activity as TranslatedDaggerAppCompatActivity, ProtectionCheck.Protection.PREFERENCES, {
                    origListener?.onPreferenceClick(pref)
                })
                true
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val view = super.onCreateView(inflater, container, savedInstanceState)
        activity?.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)
        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        scrollToPref?.let { key ->
            scrollToPreference(key)
        }
    }

    override fun onResume() {
        super.onResume()
        PreferenceManager.getDefaultSharedPreferences(requireContext()).registerOnSharedPreferenceChangeListener(this)
    }

    override fun onPause() {
        super.onPause()
        PreferenceManager.getDefaultSharedPreferences(requireContext()).unregisterOnSharedPreferenceChangeListener(this)
    }
    override fun onDestroyView() {
        super.onDestroyView()
        disposable.clear()
    }

    override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
        menuInflater.inflate(R.menu.menu_preferences, menu)
        val searchItem = menu.findItem(R.id.action_search)
        val searchView = searchItem?.actionView as? SearchView
        searchView?.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean = false

            override fun onQueryTextChange(newText: String?): Boolean {
                filterText = newText ?: ""
                updateFilterVisibility(filterText, preferenceScreen)
                return true
            }
        })
    }

    override fun onMenuItemSelected(menuItem: MenuItem): Boolean = false

    private fun updateFilterVisibility(filter: String, p: Preference): Boolean {
        var visible = false
        if (p is PreferenceGroup) {
            for (i in 0 until p.preferenceCount)
                visible = updateFilterVisibility(filter, p.getPreference(i)) || visible
            if (visible && p is PreferenceCategory) p.initialExpandedChildrenCount = Int.MAX_VALUE
        } else {
            val titleMatch = p.title?.toString()?.contains(filter, ignoreCase = true) == true
            val summaryMatch = p.summary?.toString()?.contains(filter, ignoreCase = true) == true
            visible = filter.isEmpty() || titleMatch || summaryMatch
            if (p is AdaptiveClickPreference && p.calculatedVisibility != null) {
                visible = visible && p.calculatedVisibility!!.invoke()
            }
            p.isVisible = visible
        }
        if (p is PreferenceCategory) p.isVisible = visible
        return visible
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        key ?: return
        val p: Preference? = findPreference(key)
        updatePrefSummary(p)
        rxBus.send(EventPreferenceChange(key))
    }

    private fun initSummary(p: Preference?, isSinglePreference: Boolean) {
        p?.isIconSpaceReserved = false // remove extra spacing on left after migration to androidx
        // expand single plugin preference by default
        if (p is PreferenceScreen && isSinglePreference && p.size > 0 && p.getPreference(0) is PreferenceCategory)
            (p.getPreference(0) as PreferenceCategory).initialExpandedChildrenCount = Int.MAX_VALUE
        if (p is PreferenceGroup) {
            for (i in 0 until p.preferenceCount) {
                initSummary(p.getPreference(i), isSinglePreference)
            }
        } else {
            updatePrefSummary(p)
        }
    }

    private fun updatePrefSummary(p: Preference?) {
        if (p is ListPreference) {
            p.summary = p.entry
        }
        if (p is EditTextPreference) {
            p.setOnBindEditTextListener { editText: EditText ->
                if (p.key == rh.gs(app.aaps.core.utils.R.string.key_master_password)) {
                    editText.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
            }
            if (p.key != rh.gs(app.aaps.core.utils.R.string.key_master_password)) {
                p.summary = p.text
            }
        }
        if (p is MultiSelectListPreference) {
            val selected = p.values.mapNotNull { v ->
                val idx = p.findIndexOfValue(v)
                if (idx >= 0 && idx < p.entries.size) p.entries[idx] else null
            }
            p.summary = selected.joinToString(", ")
        }
    }

    override fun onCreateAdapter(preferenceScreen: PreferenceScreen): RecyclerView.Adapter<*> {
        val adapter = super.onCreateAdapter(preferenceScreen)
        listView?.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                val holder = listView?.getChildViewHolder(view) ?: return
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return
                val pref = (adapter as? PreferenceGroupAdapter)?.getItem(pos)

                if (pref is PreferenceCategory) {
                    view.isClickable = true
                    view.isFocusable = true
                    view.setOnClickListener {
                        val isCurrentlyExpanded = pref.initialExpandedChildrenCount == Int.MAX_VALUE
                        if (isCurrentlyExpanded) {
                            pref.initialExpandedChildrenCount = 0
                            setPreferenceScreen(preferenceScreen)
                        } else {
                            pref.initialExpandedChildrenCount = Int.MAX_VALUE
                            setPreferenceScreen(preferenceScreen)
                        }
                    }
                }
            }

            override fun onChildViewDetachedFromWindow(view: View) {}
        })
        return adapter
    }
}
