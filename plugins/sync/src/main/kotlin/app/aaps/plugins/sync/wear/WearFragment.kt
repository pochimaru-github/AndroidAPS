package app.aaps.plugins.sync.wear

import android.content.res.Resources
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventMobileToWear
import app.aaps.core.interfaces.rx.events.EventWearUpdateGui
import app.aaps.core.interfaces.rx.weardata.CwfMetadataKey
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.sync.databinding.WearFragmentBinding
import app.aaps.plugins.sync.wear.wearintegration.DataHandlerMobile
import dagger.android.support.DaggerFragment
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import javax.inject.Inject

class WearFragment : DaggerFragment() {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var aapsSchedulers: AapsSchedulers
    @Inject lateinit var fabricPrivacy: FabricPrivacy
    @Inject lateinit var wearPlugin: WearPlugin
    @Inject lateinit var dataHandlerMobile: DataHandlerMobile

    private var _binding: WearFragmentBinding? = null
    private val binding get() = _binding!!
    private val disposable = CompositeDisposable()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = WearFragmentBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = context ?: return
        val pkg = ctx.packageName

        fun findBtn(name: String): View? {
            val id = resources.getIdentifier(name, "id", pkg)
            return if (id != 0) view.findViewById(id) else null
        }

        // 1. RESEND ALL DATA
        findBtn("resend_data")?.setOnClickListener {
            dataHandlerMobile.resendData()
            Toast.makeText(ctx, "Sending data to Wear...", Toast.LENGTH_SHORT).show()
        }

        // 2. OPEN SETTINGS ON WEAR
        findBtn("open_settings")?.setOnClickListener {
            rxBus.send(EventMobileToWear(EventData.OpenSettings(timeStamp = System.currentTimeMillis())))
            Toast.makeText(ctx, "Sent Open Settings to Wear", Toast.LENGTH_SHORT).show()
        }

        // 3. LOAD WATCHFACE
        findBtn("load_watchface")?.setOnClickListener {
            try {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivity(intent)
            } catch (e: Exception) {
                Toast.makeText(ctx, "File picker unavailable: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        // 4. INFOS WATCHFACE
        findBtn("infos_watchface")?.setOnClickListener {
            val cwf = wearPlugin.savedCustomWatchface
            val msg = if (cwf != null) {
                cwf.metadata.entries.joinToString("\n") { "${it.key.name}: ${it.value}" }
            } else {
                "No custom watchface loaded.\nUsing built-in AAPS Wear UI."
            }
            AlertDialog.Builder(ctx)
                .setTitle("Custom Watchface Info")
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .show()
        }

        // 5. MORE WATCHFACES
        findBtn("more_watchfaces")?.setOnClickListener {
            try {
                val uri = Uri.parse("https://readthedocs.io")
                startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (e: Exception) {
                Toast.makeText(ctx, "Browser unavailable: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        // 6. EXPORT TEMPLATE
        findBtn("export_template")?.setOnClickListener {
            rxBus.send(EventWearUpdateGui(exportFile = true))
            Toast.makeText(ctx, "Export template requested", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    override fun onResume() {
        super.onResume()
        disposable += rxBus
            .toObservable(EventWearUpdateGui::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({
                it.customWatchfaceData?.let { cwf ->
                    if (!it.exportFile) {
                        wearPlugin.savedCustomWatchface = cwf
                    }
                }
                updateGui()
            }, fabricPrivacy::logException)

        updateGui()
    }

    override fun onPause() {
        super.onPause()
        disposable.clear()
    }

    private fun updateGui() {
        val ctx = context ?: return
        val pkg = ctx.packageName

        val connectedId = resources.getIdentifier("connected_device", "id", pkg)
        if (connectedId != 0) {
            val devName = wearPlugin.connectedDevice
            binding.root.findViewById<TextView>(connectedId)?.text =
                if (devName.isBlank() || devName == "---") "(No Watch Connected)" else "Connected: $devName"
        }

        val cwf = wearPlugin.savedCustomWatchface
        val cwfTitleId = resources.getIdentifier("cwf_title", "id", pkg)
        if (cwf != null) {
            val metadata = cwf.metadata
            val drawable = (cwf.resData["custom_watchface.png"] as? ByteArray)?.toDrawable(resources)

            val customWatchfaceId = resources.getIdentifier("custom_watchface", "id", pkg)
            if (customWatchfaceId != 0) {
                binding.root.findViewById<ImageView>(customWatchfaceId)?.setImageDrawable(drawable)
            }

            var titleText = rh.gs(CwfMetadataKey.CWF_NAME.label, metadata[CwfMetadataKey.CWF_NAME])
            metadata[CwfMetadataKey.CWF_AUTHOR_VERSION]?.let { authorVersion ->
                titleText = "${metadata[CwfMetadataKey.CWF_NAME]} ($authorVersion)"
            }
            if (cwfTitleId != 0) {
                binding.root.findViewById<TextView>(cwfTitleId)?.text = titleText
            }

            val authorId = resources.getIdentifier("author", "id", pkg)
            if (authorId != 0) {
                binding.root.findViewById<TextView>(authorId)?.text = rh.gs(CwfMetadataKey.CWF_AUTHOR.label, metadata[CwfMetadataKey.CWF_AUTHOR] ?: "")
            }
        } else if (cwfTitleId != 0) {
            binding.root.findViewById<TextView>(cwfTitleId)?.text = "Custom Watchface: Default"
        }
    }
}

private fun ByteArray?.toDrawable(resources: Resources): Drawable? {
    if (this == null || isEmpty()) return null
    return try {
        val bitmap = BitmapFactory.decodeByteArray(this, 0, size)
        BitmapDrawable(resources, bitmap)
    } catch (_: Exception) {
        null
    }
}
