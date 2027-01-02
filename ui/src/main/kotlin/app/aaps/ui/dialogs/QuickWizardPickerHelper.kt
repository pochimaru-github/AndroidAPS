package app.aaps.ui.dialogs

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.FragmentManager
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.objects.wizard.QuickWizard
import app.aaps.core.ui.toast.ToastUtils

object QuickWizardPickerHelper {

    data class SelectionResult(
        val totalCarbs: Int,
        val combinedNotes: String
    )

    fun show(
        ctx: Context,
        childFragmentManager: FragmentManager,
        quickWizard: QuickWizard,
        rh: ResourceHelper,
        fabricPrivacy: FabricPrivacy,
        managementOnly: Boolean,
        onSelected: ((SelectionResult) -> Unit)? = null
    ) {
        var qwList = quickWizard.list().toList()
        var checkedItems = BooleanArray(qwList.size)
        val selectionOrder = ArrayList<Int>()

                var itemMultipliers = DoubleArray(qwList.size) { 1.0 }
                val visibleIndices = ArrayList<Int>(qwList.indices.toList())

                fun formatMult(m: Double): String {
                    val rounded = kotlin.math.round(m * 100.0) / 100.0
                    return when {
                        kotlin.math.abs(rounded - rounded.toInt()) < 0.001 -> "×${rounded.toInt()}.0"
                        kotlin.math.abs(rounded * 10.0 - kotlin.math.round(rounded * 10.0)) < 0.01 ->
                            String.format(java.util.Locale.US, "×%.1f", rounded)
                        else -> String.format(java.util.Locale.US, "×%.2f", rounded)
                    }
                }

                fun scaledCarbs(idx: Int): Int {
                    val mult = itemMultipliers.getOrElse(idx) { 1.0 }
                    return kotlin.math.floor(qwList[idx].carbs() * mult + 0.5).toInt()
                }

                fun scaledECarbs(idx: Int): Int {
                    if (qwList[idx].useEcarbs() != 0) return 0
                    val mult = itemMultipliers.getOrElse(idx) { 1.0 }
                    return kotlin.math.floor(qwList[idx].carbs2() * mult + 0.5).toInt()
                }

                val container = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(rh.dpToPx(18), rh.dpToPx(12), rh.dpToPx(18), rh.dpToPx(4))
                }
                val topRow = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = rh.dpToPx(10) }
                }
                val searchBar = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(android.graphics.Color.parseColor("#1E242B"))
                        cornerRadius = rh.dpToPx(8).toFloat()
                        setStroke(rh.dpToPx(1), android.graphics.Color.parseColor("#38444D"))
                    }
                    setPadding(rh.dpToPx(12), 0, rh.dpToPx(6), 0)
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, rh.dpToPx(40), 1f)
                }
                val searchIcon = android.widget.ImageView(ctx).apply {
                    setImageResource(android.R.drawable.ic_menu_search)
                    setColorFilter(android.graphics.Color.parseColor("#8899A6"))
                    layoutParams = android.widget.LinearLayout.LayoutParams(rh.dpToPx(18), rh.dpToPx(18)).apply {
                        marginEnd = rh.dpToPx(8)
                    }
                }
                val searchBox = android.widget.EditText(ctx).apply {
                    hint = "Search templates..."
                    setHintTextColor(android.graphics.Color.parseColor("#8899A6"))
                    setTextColor(android.graphics.Color.WHITE)
                    textSize = 15f
                    isSingleLine = true
                    background = null
                    setPadding(0, rh.dpToPx(6), 0, rh.dpToPx(6))
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val clearBtn = android.widget.TextView(ctx).apply {
                    text = "✕"
                    setTextColor(android.graphics.Color.parseColor("#B0BEC5"))
                    textSize = 15f
                    gravity = android.view.Gravity.CENTER
                    layoutParams = android.widget.LinearLayout.LayoutParams(rh.dpToPx(34), rh.dpToPx(34))
                    visibility = View.GONE
                    setOnClickListener { searchBox.setText("") }
                }
                searchBar.addView(searchIcon)
                searchBar.addView(searchBox)
                searchBar.addView(clearBtn)

                fun qwStableKey(idx: Int): String {
                    val e = qwList[idx]
                    return "${e.buttonText().trim()}|${e.carbs()}|${e.useEcarbs()}|${e.carbs2()}"
                }

                val historyPrefs = ctx.getSharedPreferences("mdi_qw_history_prefs", android.content.Context.MODE_PRIVATE)
                fun loadQwHistory(): org.json.JSONArray {
                    return try {
                        org.json.JSONArray(historyPrefs.getString("qw_selection_history_v2", "[]") ?: "[]")
                    } catch (_: Exception) {
                        org.json.JSONArray()
                    }
                }
                fun saveQwHistoryEntry(indices: List<Int>) {
                    if (indices.isEmpty()) return
                    val itemsArr = org.json.JSONArray()
                    val sigParts = ArrayList<String>()
                    for (idx in indices.sorted()) {
                        val key = qwStableKey(idx)
                        val mult = kotlin.math.round(itemMultipliers.getOrElse(idx) { 1.0 } * 100.0) / 100.0
                        val obj = org.json.JSONObject().apply {
                            put("key", key)
                            put("mult", mult)
                        }
                        itemsArr.put(obj)
                        sigParts.add("$key@${String.format(java.util.Locale.US, "%.2f", mult)}")
                    }
                    val newSignature = sigParts.joinToString(";;")
                    val oldArr = loadQwHistory()
                    val merged = org.json.JSONArray()
                    merged.put(org.json.JSONObject().apply {
                        put("ts", System.currentTimeMillis())
                        put("sig", newSignature)
                        put("items", itemsArr)
                    })
                    for (i in 0 until oldArr.length()) {
                        if (merged.length() >= 10) break
                        val entry = oldArr.optJSONObject(i) ?: continue
                        val prevSig = entry.optString("sig", "")
                        if (prevSig != newSignature) {
                            merged.put(entry)
                        }
                    }
                    historyPrefs.edit().putString("qw_selection_history_v2", merged.toString()).apply()
                }

                var isSortDesc = historyPrefs.getBoolean("qw_sort_desc", false)
                fun isFavoriteItem(idx: Int): Boolean {
                    val favSet = historyPrefs.getStringSet("qw_favorite_keys_v1", emptySet()) ?: emptySet()
                    return qwStableKey(idx) in favSet
                }
                var sortBtnRef: TextView? = null
                var refreshListRef: ((String) -> Unit)? = null
                val actionBtnWidthPx = rh.dpToPx(54)

                val historyBtn = TextView(ctx).apply {
                    text = "HIST"
                    textSize = 11.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    gravity = android.view.Gravity.CENTER
                    setPadding(rh.dpToPx(4), 0, rh.dpToPx(4), 0)
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        actionBtnWidthPx,
                        rh.dpToPx(34)
                    ).apply { marginStart = rh.dpToPx(5) }
                    visibility = if (managementOnly) View.GONE else View.VISIBLE
                }

                fun updateHistoryBtnStyle() {
                    val hasHist = loadQwHistory().length() > 0
                    historyBtn.isEnabled = hasHist
                    historyBtn.setTextColor(if (historyBtn.isEnabled) Color.WHITE else Color.parseColor("#607D8B"))
                    historyBtn.background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(if (historyBtn.isEnabled) Color.argb(65, 41, 182, 246) else Color.parseColor("#1E242B"))
                        setStroke(rh.dpToPx(1), if (historyBtn.isEnabled) Color.parseColor("#29B6F6") else Color.parseColor("#38444D"))
                        cornerRadius = rh.dpToPx(6).toFloat()
                    }
                }
                updateHistoryBtnStyle()

                val sortBtn = TextView(ctx).apply {
                    text = if (isSortDesc) "Z→A" else "A→Z"
                    setTextColor(Color.WHITE)
                    textSize = 11.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    gravity = android.view.Gravity.CENTER
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.argb(65, 41, 182, 246))
                        setStroke(rh.dpToPx(1), Color.parseColor("#29B6F6"))
                        cornerRadius = rh.dpToPx(6).toFloat()
                    }
                    setPadding(rh.dpToPx(4), 0, rh.dpToPx(4), 0)
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        actionBtnWidthPx,
                        rh.dpToPx(34)
                    ).apply { marginStart = rh.dpToPx(5) }
                }
                sortBtnRef = sortBtn

                val newBtn = TextView(ctx).apply {
                    text = "+NEW"
                    setTextColor(Color.WHITE)
                    textSize = 11.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    gravity = android.view.Gravity.CENTER
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.argb(65, 41, 182, 246))
                        setStroke(rh.dpToPx(1), Color.parseColor("#29B6F6"))
                        cornerRadius = rh.dpToPx(6).toFloat()
                    }
                    setPadding(rh.dpToPx(4), 0, rh.dpToPx(4), 0)
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        actionBtnWidthPx,
                        rh.dpToPx(34)
                    ).apply { marginStart = rh.dpToPx(5) }
                    setOnClickListener {
                        try {
                            val dlg = Class.forName("app.aaps.ui.dialogs.EditQuickWizardDialog")
                                .getDeclaredConstructor()
                                .newInstance() as androidx.fragment.app.DialogFragment
                            dlg.show(childFragmentManager, "EditQuickWizardDialog")
                        } catch (e: Exception) {
                            fabricPrivacy.logException(e)
                        }
                    }
                }
                topRow.addView(searchBar)
                topRow.addView(historyBtn)
                topRow.addView(sortBtn)
                topRow.addView(newBtn)

                val listView = android.widget.ListView(ctx).apply {
                    choiceMode = if (managementOnly) android.widget.ListView.CHOICE_MODE_NONE else android.widget.ListView.CHOICE_MODE_MULTIPLE
                    divider = android.graphics.drawable.ColorDrawable(Color.parseColor("#2A323D"))
                    dividerHeight = rh.dpToPx(1)
                    isFastScrollEnabled = true
                    isFastScrollAlwaysVisible = true
                    isScrollbarFadingEnabled = false
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        rh.dpToPx(220)
                    )
                }

                val totalCard = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    visibility = if (managementOnly) View.GONE else View.VISIBLE
                    background = android.graphics.drawable.GradientDrawable().apply {

                        setColor(Color.parseColor("#18222D"))
                        cornerRadius = rh.dpToPx(8).toFloat()
                        setStroke(rh.dpToPx(1), Color.argb(120, 41, 182, 246))
                    }
                    setPadding(rh.dpToPx(14), 0, rh.dpToPx(14), 0)
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        rh.dpToPx(48)
                    ).apply { topMargin = rh.dpToPx(12) }
                }
                val totalLabelTv = TextView(ctx).apply {
                    text = "Total"
                    textSize = 16f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(Color.parseColor("#B0BEC5"))
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = rh.dpToPx(8) }
                }
                val totalSummaryTv = TextView(ctx).apply {
                    text = "0g"
                    textSize = 22f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(Color.parseColor("#29B6F6"))
                    gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
                    maxLines = 1
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    ).apply {
                        marginStart = rh.dpToPx(8)
                    }
                }
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    totalSummaryTv,
                    12,
                    22,
                    1,
                    android.util.TypedValue.COMPLEX_UNIT_SP
                )

                totalCard.addView(totalLabelTv)
                totalCard.addView(totalSummaryTv)

                container.addView(topRow)
                container.addView(listView)
                container.addView(totalCard)

                fun updateDialogTitle() {
                    val totalCarbs = qwList.indices
                        .filter { checkedItems.getOrElse(it) { false } }
                        .sumOf { scaledCarbs(it) }
                    val totalECarbs = qwList.indices
                        .filter { checkedItems.getOrElse(it) { false } }
                        .sumOf { scaledECarbs(it) }
                    val grandTotal = totalCarbs + totalECarbs
                    if (totalECarbs > 0) {
                        val mainPart = "${grandTotal}g"
                        val detailPart = "（Carbs${totalCarbs}g+eCarbs${totalECarbs}g）"
                        val span = android.text.SpannableStringBuilder(mainPart + detailPart).apply {
                            setSpan(
                                android.text.style.RelativeSizeSpan(0.75f),
                                mainPart.length,
                                length,
                                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                            setSpan(
                                android.text.style.StyleSpan(android.graphics.Typeface.NORMAL),
                                mainPart.length,
                                length,
                                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                            setSpan(
                                android.text.style.ForegroundColorSpan(Color.parseColor("#B0BEC5")),
                                mainPart.length,
                                length,
                                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                        }
                        totalSummaryTv.text = span
                    } else {
                        totalSummaryTv.text = "${totalCarbs}g"
                    }
                }

                fun showMultiplierInputDialog(origIdx: Int, onApplied: () -> Unit) {
                    val titleName = qwList.getOrNull(origIdx)?.buttonText()?.ifBlank { "Template" } ?: "Template"
                    val curMult = itemMultipliers.getOrElse(origIdx) { 1.0 }
                    val inputEt = android.widget.EditText(ctx).apply {
                        inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                        gravity = android.view.Gravity.CENTER
                        textSize = 18f
                        setText(
                            if (kotlin.math.abs(curMult - curMult.toInt()) < 0.001) "${curMult.toInt()}.0"
                            else String.format(java.util.Locale.US, "%.2f", curMult).trimEnd('0').trimEnd('.')
                        )
                        setSelectAllOnFocus(true)
                        setOnClickListener { selectAll() }

                        fun normalizeInputText(warnAndSelectOnInvalid: Boolean = false) {
                            val raw = text.toString().trim()
                            if (raw.isEmpty()) {
                                if (warnAndSelectOnInvalid) {
                                    ToastUtils.warnToast(ctx, "Enter a multiplier between 0.1 and 10.0")
                                    requestFocus()
                                    selectAll()
                                }
                                return
                            }
                            val normalizedRaw = if (raw.startsWith(".")) "0$raw" else raw
                            val parsed = normalizedRaw.toDoubleOrNull()
                            if (parsed == null || parsed !in 0.1..10.0) {
                                if (warnAndSelectOnInvalid) {
                                    ToastUtils.warnToast(ctx, "Enter a multiplier between 0.1 and 10.0")
                                    requestFocus()
                                    selectAll()
                                }
                                return
                            }
                            val rounded = kotlin.math.round(parsed * 100.0) / 100.0
                            val formatted = when {
                                kotlin.math.abs(rounded - rounded.toInt()) < 0.001 -> "${rounded.toInt()}.0"
                                kotlin.math.abs(rounded * 10.0 - kotlin.math.round(rounded * 10.0)) < 0.01 ->
                                    String.format(java.util.Locale.US, "%.1f", rounded)
                                else -> String.format(java.util.Locale.US, "%.2f", rounded)
                            }
                            if (text.toString() != formatted) {
                                setText(formatted)
                                setSelection(formatted.length)
                            }
                        }

                        setOnEditorActionListener { _, actionId, _ ->
                            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                                normalizeInputText(warnAndSelectOnInvalid = true)
                                true
                            } else {
                                false
                            }
                        }
                        setOnFocusChangeListener { _, hasFocus ->
                            if (!hasFocus) {
                                normalizeInputText(warnAndSelectOnInvalid = false)
                            }
                        }
                    }
                    val box = android.widget.LinearLayout(ctx).apply {
                        orientation = android.widget.LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER
                        setPadding(rh.dpToPx(24), rh.dpToPx(16), rh.dpToPx(24), rh.dpToPx(8))
                        addView(TextView(ctx).apply {
                            text = "× "
                            textSize = 18f
                            setTypeface(null, android.graphics.Typeface.BOLD)
                        })
                        addView(inputEt, android.widget.LinearLayout.LayoutParams(rh.dpToPx(110), ViewGroup.LayoutParams.WRAP_CONTENT))
                    }
                    val multDlg = androidx.appcompat.app.AlertDialog.Builder(ctx)
                        .setTitle("Multiplier: $titleName")
                        .setView(box)
                        .setPositiveButton("OK", null)
                        .setNegativeButton("Cancel", null)
                        .create()
                    multDlg.setCanceledOnTouchOutside(false)
                    multDlg.show()
                    multDlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                        val raw = inputEt.text.toString().trim()
                        val normalizedRaw = if (raw.startsWith(".")) "0$raw" else raw
                        val parsed = normalizedRaw.toDoubleOrNull()
                        if (parsed != null && parsed in 0.1..10.0) {
                            val rounded = kotlin.math.round(parsed * 100.0) / 100.0
                            if (origIdx in itemMultipliers.indices) {
                                itemMultipliers[origIdx] = rounded
                            }
                            multDlg.dismiss()
                            onApplied()
                        } else {
                            ToastUtils.warnToast(ctx, "Enter a multiplier between 0.1 and 10.0")
                            inputEt.requestFocus()
                            inputEt.selectAll()
                        }
                    }
                }

                fun refreshFilteredList(query: String) {
                    val q = query.trim().lowercase()
                    visibleIndices.clear()
                    val matchedIndices = qwList.indices.filter { i ->
                        val title = qwList[i].buttonText().ifBlank { "(Unnamed)" }
                        q.isEmpty() || title.lowercase().contains(q)
                    }
                    val collator = java.text.Collator.getInstance(java.util.Locale.getDefault()).apply {
                        strength = java.text.Collator.PRIMARY
                    }
                    val sortedIndices = matchedIndices.sortedWith { a, b ->
                        if (q.isEmpty() && !managementOnly) {
                            val selA = checkedItems.getOrElse(a) { false }
                            val selB = checkedItems.getOrElse(b) { false }
                            if (selA != selB) {
                                return@sortedWith if (selA) -1 else 1
                            }
                            if (selA && selB) {
                                val ordA = selectionOrder.indexOf(a).let { if (it >= 0) it else Int.MAX_VALUE }
                                val ordB = selectionOrder.indexOf(b).let { if (it >= 0) it else Int.MAX_VALUE }
                                if (ordA != ordB) return@sortedWith ordA.compareTo(ordB)
                            }
                        }
                        val favA = isFavoriteItem(a)
                        val favB = isFavoriteItem(b)
                        if (favA != favB) {
                            if (favA) -1 else 1
                        } else {
                            val nameA = qwList[a].buttonText().ifBlank { "(Unnamed)" }
                            val nameB = qwList[b].buttonText().ifBlank { "(Unnamed)" }
                            val cmp = collator.compare(nameA, nameB)
                            if (isSortDesc) -cmp else cmp
                        }
                    }

                    val displayLabels = ArrayList<String>()
                    for (i in sortedIndices) {
                        val title = qwList[i].buttonText().ifBlank { "(Unnamed)" }
                        val isChecked = !managementOnly && checkedItems.getOrElse(i) { false }
                        val mult = itemMultipliers.getOrElse(i) { 1.0 }
                        val carbs = if (isChecked && kotlin.math.abs(mult - 1.0) > 0.001) scaledCarbs(i) else qwList[i].carbs()
                        val eCarbs = if (qwList[i].useEcarbs() == 0) {
                            if (isChecked && kotlin.math.abs(mult - 1.0) > 0.001) scaledECarbs(i) else qwList[i].carbs2()
                        } else 0
                        val carbPart = when {
                            carbs > 0 && eCarbs > 0 -> "${carbs}g + e:${eCarbs}g"
                            carbs > 0 -> "${carbs}g"
                            eCarbs > 0 -> "e:${eCarbs}g"
                            else -> ""
                        }
                        val label = if (carbPart.isNotEmpty()) "$title  ($carbPart)" else title
                        visibleIndices.add(i)
                        displayLabels.add(label)
                    }

                    listView.adapter = object : android.widget.ArrayAdapter<String>(
                        ctx,
                        android.R.layout.simple_list_item_multiple_choice,
                        displayLabels
                    ) {
                        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                            val origIdx = visibleIndices.getOrNull(position) ?: return super.getView(position, null, parent)
                            val isChecked = !managementOnly && checkedItems.getOrElse(origIdx) { false }
                            val isFav = isFavoriteItem(origIdx)
                            val row = android.widget.LinearLayout(ctx).apply {
                                orientation = android.widget.LinearLayout.HORIZONTAL
                                gravity = android.view.Gravity.CENTER_VERTICAL
                                minimumHeight = rh.dpToPx(40)
                                setPadding(rh.dpToPx(8), 0, rh.dpToPx(14), 0)
                            }
                            if (!managementOnly) {
                                val cb = android.widget.CheckBox(ctx).apply {
                                    this.isChecked = isChecked
                                    isFocusable = false
                                    isClickable = false
                                }
                                row.addView(cb)
                            }
                            val rawText = displayLabels.getOrElse(position) { "" }
                            val labelTv = TextView(ctx).apply {
                                if (isFav) {
                                    val starPrefix = "★ "
                                    text = android.text.SpannableString(starPrefix + rawText).apply {
                                        setSpan(
                                            android.text.style.ForegroundColorSpan(Color.parseColor("#FFD54F")),
                                            0,
                                            starPrefix.length,
                                            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                                        )
                                    }
                                } else {
                                    text = rawText
                                }
                                textSize = 14f
                                setTextColor(Color.WHITE)
                                setPadding(rh.dpToPx(6), 0, rh.dpToPx(4), 0)
                                layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            }
                            row.addView(labelTv)

                                if (isChecked) {
                                    val mult = itemMultipliers.getOrElse(origIdx) { 1.0 }
                                    val isModified = kotlin.math.abs(mult - 1.0) > 0.001

                                    fun makeStepBtn(symbol: String): TextView = TextView(ctx).apply {
                                        text = symbol
                                        textSize = 17f
                                        setTypeface(null, android.graphics.Typeface.BOLD)
                                        gravity = android.view.Gravity.CENTER
                                        setTextColor(Color.parseColor("#29B6F6"))
                                        background = android.graphics.drawable.GradientDrawable().apply {
                                            setColor(Color.parseColor("#1E242B"))
                                            setStroke(rh.dpToPx(1), Color.parseColor("#38444D"))
                                            cornerRadius = rh.dpToPx(6).toFloat()
                                        }
                                        layoutParams = android.widget.LinearLayout.LayoutParams(rh.dpToPx(36), rh.dpToPx(36))
                                        isFocusable = false
                                    }

                                    val minusBtn = makeStepBtn("-").apply {
                                        setOnClickListener {
                                            val next = (kotlin.math.round((mult - 0.25) * 100.0) / 100.0).coerceAtLeast(0.25)
                                            itemMultipliers[origIdx] = next
                                            refreshFilteredList(searchBox.text?.toString() ?: "")
                                            updateDialogTitle()
                                        }
                                    }
                                    val multBadge = TextView(ctx).apply {
                                        text = formatMult(mult)
                                        textSize = 13.5f
                                        setTypeface(null, android.graphics.Typeface.BOLD)
                                        gravity = android.view.Gravity.CENTER
                                        minWidth = rh.dpToPx(52)
                                        setTextColor(if (isModified) Color.BLACK else Color.WHITE)
                                        background = android.graphics.drawable.GradientDrawable().apply {
                                            setColor(if (isModified) Color.parseColor("#29B6F6") else Color.parseColor("#263238"))
                                            setStroke(rh.dpToPx(1), Color.parseColor("#29B6F6"))
                                            cornerRadius = rh.dpToPx(6).toFloat()
                                        }
                                        setPadding(rh.dpToPx(8), 0, rh.dpToPx(8), 0)
                                        layoutParams = android.widget.LinearLayout.LayoutParams(
                                            ViewGroup.LayoutParams.WRAP_CONTENT,
                                            rh.dpToPx(36)
                                        ).apply {
                                            marginStart = rh.dpToPx(4)
                                            marginEnd = rh.dpToPx(4)
                                        }
                                        isFocusable = false
                                        setOnClickListener {
                                            showMultiplierInputDialog(origIdx) {
                                                refreshFilteredList(searchBox.text?.toString() ?: "")
                                                updateDialogTitle()
                                            }
                                        }
                                    }
                                    val plusBtn = makeStepBtn("+").apply {
                                        setOnClickListener {
                                            val next = (kotlin.math.round((mult + 0.25) * 100.0) / 100.0).coerceAtMost(10.0)
                                            itemMultipliers[origIdx] = next
                                            refreshFilteredList(searchBox.text?.toString() ?: "")
                                            updateDialogTitle()
                                        }
                                    }
                                row.addView(minusBtn)
                                row.addView(multBadge)
                                row.addView(plusBtn)
                            }
                            return row
                        }
                    }
                    for (pos in visibleIndices.indices) {
                        listView.setItemChecked(pos, checkedItems.getOrElse(visibleIndices[pos]) { false })
                    }
                }
                refreshListRef = { q -> refreshFilteredList(q) }

                sortBtnRef?.setOnClickListener {
                    isSortDesc = !isSortDesc
                    historyPrefs.edit().putBoolean("qw_sort_desc", isSortDesc).apply()
                    sortBtnRef?.text = if (isSortDesc) "Z→A" else "A→Z"
                    refreshListRef?.invoke(searchBox.text?.toString() ?: "")
                }

                historyBtn.setOnClickListener {
                    val histArr = loadQwHistory()
                    if (histArr.length() == 0) {
                        ToastUtils.infoToast(ctx, "No selection history")
                        return@setOnClickListener
                    }
                    val keyIndexMap = qwList.indices.associateBy { qwStableKey(it) }
                    val displayRows = ArrayList<String>()
                    val validEntries = ArrayList<org.json.JSONArray>()
                    for (i in 0 until histArr.length()) {
                        val entry = histArr.optJSONObject(i) ?: continue
                        val items = entry.optJSONArray("items") ?: continue
                        val parts = ArrayList<String>()
                        var sumG = 0
                        for (j in 0 until items.length()) {
                            val obj = items.optJSONObject(j) ?: continue
                            val stKey = obj.optString("key", "")
                            val mult = obj.optDouble("mult", 1.0)
                            val idx = keyIndexMap[stKey]
                            if (idx != null) {
                                val name = qwList[idx].buttonText().ifBlank { "(Unnamed)" }
                                val c = kotlin.math.floor(qwList[idx].carbs() * mult + 0.5).toInt()
                                val ec = if (qwList[idx].useEcarbs() == 0) kotlin.math.floor(qwList[idx].carbs2() * mult + 0.5).toInt() else 0
                                sumG += (c + ec)
                                parts.add(if (kotlin.math.abs(mult - 1.0) > 0.001) "$name(${formatMult(mult)})" else name)
                            } else {
                                val fallbackName = stKey.substringBefore("|").ifBlank { "(Deleted)" }
                                parts.add("$fallbackName(Deleted)")
                            }
                        }
                        if (parts.isNotEmpty()) {
                            displayRows.add("${parts.joinToString(" + ")}  [${sumG}g]")
                            validEntries.add(items)
                        }
                    }
                    if (displayRows.isEmpty()) {
                        ToastUtils.warnToast(ctx, "No valid history items found")
                        return@setOnClickListener
                    }
                    val validSigs = ArrayList<String>()
                    for (i in 0 until histArr.length()) {
                        val entry = histArr.optJSONObject(i) ?: continue
                        if (entry.optJSONArray("items") != null) {
                            validSigs.add(entry.optString("sig", ""))
                        }
                    }
                    val selectedHistFlags = BooleanArray(displayRows.size)
                    val histListView = android.widget.ListView(ctx).apply {
                        choiceMode = android.widget.ListView.CHOICE_MODE_MULTIPLE
                        divider = android.graphics.drawable.ColorDrawable(Color.parseColor("#2A323D"))
                        dividerHeight = rh.dpToPx(1)
                        setPadding(rh.dpToPx(12), rh.dpToPx(6), rh.dpToPx(12), rh.dpToPx(6))
                    }
                    fun rebuildHistAdapter() {
                        histListView.adapter = object : android.widget.ArrayAdapter<String>(
                            ctx,
                            android.R.layout.simple_list_item_multiple_choice,
                            displayRows
                        ) {
                            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                                val v = super.getView(position, convertView, parent)
                                (v as? android.widget.CheckedTextView)?.apply {
                                    textSize = 14f
                                    setTextColor(Color.WHITE)
                                    minHeight = rh.dpToPx(40)
                                    setPadding(rh.dpToPx(8), rh.dpToPx(4), rh.dpToPx(8), rh.dpToPx(4))
                                }
                                return v
                            }
                        }
                        for (idx in selectedHistFlags.indices) {
                            histListView.setItemChecked(idx, selectedHistFlags[idx])
                        }
                    }
                    rebuildHistAdapter()
                    histListView.setOnItemClickListener { _, _, pos, _ ->
                        if (pos in selectedHistFlags.indices) {
                            selectedHistFlags[pos] = histListView.isItemChecked(pos)
                        }
                    }

                    val histDlg = androidx.appcompat.app.AlertDialog.Builder(ctx)
                        .setTitle("Selection History")
                        .setView(histListView)
                        .setPositiveButton("OK") { _, _ ->
                            val chosenIndices = selectedHistFlags.indices.filter { selectedHistFlags[it] }
                            if (chosenIndices.isEmpty()) return@setPositiveButton
                            checkedItems = BooleanArray(qwList.size)
                            itemMultipliers = DoubleArray(qwList.size) { 1.0 }
                            selectionOrder.clear()
                            var restoredCount = 0
                            var missingCount = 0
                            for (hIdx in chosenIndices.asReversed()) {
                                val chosenItems = validEntries.getOrNull(hIdx) ?: continue
                                for (j in 0 until chosenItems.length()) {
                                    val obj = chosenItems.optJSONObject(j) ?: continue
                                    val stKey = obj.optString("key", "")
                                    val mult = obj.optDouble("mult", 1.0).coerceIn(0.1, 10.0)
                                    val idx = keyIndexMap[stKey]
                                    if (idx != null) {
                                        if (!checkedItems[idx]) {
                                            restoredCount++
                                            selectionOrder.add(idx)
                                        }
                                        checkedItems[idx] = true
                                        itemMultipliers[idx] = mult
                                    } else {
                                        missingCount++
                                    }
                                }
                            }
                            refreshFilteredList(searchBox.text?.toString() ?: "")
                            updateDialogTitle()
                            if (missingCount > 0) {
                                ToastUtils.warnToast(ctx, "Restored $restoredCount item(s) ($missingCount deleted)")
                            } else {
                                ToastUtils.okToast(ctx, "Restored $restoredCount item(s)")
                            }
                        }
                        .setNegativeButton("Delete", null)
                        .setNeutralButton("Cancel", null)
                        .create()
                    histDlg.setCanceledOnTouchOutside(false)
                    histDlg.show()
                    val btnAccent = rh.gac(ctx, android.R.attr.colorAccent)
                    histDlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(btnAccent)
                    histDlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL)?.setTextColor(btnAccent)
                    histDlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.apply {
                        setTextColor(btnAccent)
                        setOnClickListener {
                            val delIndices = selectedHistFlags.indices.filter { selectedHistFlags[it] }
                            if (delIndices.isEmpty()) {
                                ToastUtils.warnToast(ctx, "Select history items to delete")
                                return@setOnClickListener
                            }
                            val delSigs = delIndices.mapNotNull { validSigs.getOrNull(it) }.toSet()
                            val curArr = loadQwHistory()
                            val keptArr = org.json.JSONArray()
                            for (i in 0 until curArr.length()) {
                                val entry = curArr.optJSONObject(i) ?: continue
                                if (entry.optString("sig", "") !in delSigs) {
                                    keptArr.put(entry)
                                }
                            }
                            historyPrefs.edit().putString("qw_selection_history_v2", keptArr.toString()).apply()
                            updateHistoryBtnStyle()
                            ToastUtils.okToast(ctx, "Deleted ${delIndices.size} history item(s)")
                            histDlg.dismiss()
                        }
                    }
                }

                var editingOrigIdx = -1

                listView.setOnItemClickListener { _, _, pos, _ ->
                    val origIdx = visibleIndices.getOrNull(pos) ?: return@setOnItemClickListener
                    if (managementOnly) {
                        if (origIdx !in qwList.indices) return@setOnItemClickListener
                        editingOrigIdx = origIdx
                        try {
                            val dlgClass = Class.forName("app.aaps.ui.dialogs.EditQuickWizardDialog")
                            val dlg = dlgClass.getDeclaredConstructor().newInstance() as androidx.fragment.app.DialogFragment
                            dlg.arguments = (dlg.arguments ?: Bundle()).apply {
                                putInt("position", origIdx)
                                putInt("index", origIdx)
                            }
                            dlg.show(childFragmentManager, "EditQuickWizardDialog")
                        } catch (e: Exception) {
                            fabricPrivacy.logException(e)
                        }
                        return@setOnItemClickListener
                    }
                    if (origIdx in checkedItems.indices) {
                        val nextChecked = !checkedItems[origIdx]
                        checkedItems[origIdx] = nextChecked
                        if (nextChecked) {
                            if (!selectionOrder.contains(origIdx)) selectionOrder.add(origIdx)
                        } else {
                            selectionOrder.remove(origIdx)
                            if (origIdx in itemMultipliers.indices) itemMultipliers[origIdx] = 1.0
                        }
                    }
                    refreshFilteredList(searchBox.text?.toString() ?: "")
                    updateDialogTitle()
                }

                listView.setOnItemLongClickListener { _, _, pos, _ ->
                    val origIdx = visibleIndices.getOrNull(pos) ?: return@setOnItemLongClickListener true
                    if (origIdx !in qwList.indices) return@setOnItemLongClickListener true
                    editingOrigIdx = origIdx
                    try {
                        val dlgClass = Class.forName("app.aaps.ui.dialogs.EditQuickWizardDialog")
                        val dlg = dlgClass.getDeclaredConstructor().newInstance() as androidx.fragment.app.DialogFragment
                        dlg.arguments = (dlg.arguments ?: Bundle()).apply {
                            putInt("position", origIdx)
                            putInt("index", origIdx)
                        }
                        dlg.show(childFragmentManager, "EditQuickWizardDialog")
                    } catch (e: Exception) {
                        fabricPrivacy.logException(e)
                    }
                    true
                }

                searchBox.addTextChangedListener(object : android.text.TextWatcher {
                    override fun afterTextChanged(s: android.text.Editable?) {
                        val q = s?.toString() ?: ""
                        clearBtn.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
                        refreshFilteredList(q)
                    }
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                })

                var lastFavSnapshot = historyPrefs.getStringSet("qw_favorite_keys_v1", emptySet())?.toSet() ?: emptySet()
                fun reloadTemplatesIfChanged(force: Boolean = false) {
                    val latestList = quickWizard.list().toList()
                    val curFavSnapshot = historyPrefs.getStringSet("qw_favorite_keys_v1", emptySet())?.toSet() ?: emptySet()
                    val favChanged = curFavSnapshot != lastFavSnapshot
                    val isChanged = force || favChanged || latestList.size != qwList.size || latestList.indices.any { idx ->
                        val oldE = qwList[idx]
                        val newE = latestList[idx]
                        oldE.storage.toString() != newE.storage.toString()
                    }
                    if (isChanged) {
                        lastFavSnapshot = curFavSnapshot
                        val checkedMap = qwList.indices
                            .filter { checkedItems.getOrElse(it) { false } }
                            .associate { qwList[it].storage.toString() to itemMultipliers.getOrElse(it) { 1.0 } }
                            .toMutableMap()
                        if (latestList.size == qwList.size && editingOrigIdx in qwList.indices) {
                            val wasEditingChecked = checkedItems.getOrElse(editingOrigIdx) { false }
                            if (wasEditingChecked) {
                                checkedMap[latestList[editingOrigIdx].storage.toString()] =
                                    itemMultipliers.getOrElse(editingOrigIdx) { 1.0 }
                            }
                        }
                        editingOrigIdx = -1
                        qwList = latestList
                        checkedItems = BooleanArray(qwList.size) { idx ->
                            qwList[idx].storage.toString() in checkedMap
                        }
                        itemMultipliers = DoubleArray(qwList.size) { idx ->
                            checkedMap[qwList[idx].storage.toString()] ?: 1.0
                        }
                        refreshFilteredList(searchBox.text?.toString() ?: "")
                        updateDialogTitle()
                    }
                }

                refreshFilteredList("")

                val fmLifecycleCb = object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                    override fun onFragmentDestroyed(fm: androidx.fragment.app.FragmentManager, f: androidx.fragment.app.Fragment) {
                        if (f.javaClass.simpleName == "EditQuickWizardDialog") {
                            reloadTemplatesIfChanged(force = true)
                        }
                    }
                }
                childFragmentManager.registerFragmentLifecycleCallbacks(fmLifecycleCb, false)

                val qwTitleRow = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(rh.dpToPx(24), rh.dpToPx(18), rh.dpToPx(18), rh.dpToPx(4))
                    val titleTv = TextView(ctx).apply {
                        text = if (managementOnly) "QuickWizard (Manage)" else "QuickWizard"
                        textSize = 20f
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val infoBtn = android.widget.LinearLayout(ctx).apply {
                        gravity = android.view.Gravity.CENTER
                        setPadding(rh.dpToPx(8), rh.dpToPx(6), rh.dpToPx(8), rh.dpToPx(6))
                        contentDescription = "QuickWizard Help"
                        isClickable = true
                        isFocusable = true
                        addView(
                            android.widget.ImageView(ctx).apply {
                                setImageResource(android.R.drawable.ic_menu_info_details)
                                setColorFilter(titleTv.currentTextColor)
                                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                            },
                            android.widget.LinearLayout.LayoutParams(rh.dpToPx(20), rh.dpToPx(20))
                        )

                        setOnClickListener {
                            val helpHtml = """
                                <b>【QuickWizard 一覧の使い方】</b><br/><br/>
                                ・<b>検索バー＆選択済み上部表示</b>：テンプレート名で絞り込めます。検索中に選択した項目は誤タップ防止のため検索中は動かず、検索をクリア（<b>✕</b>）した瞬間に選択済み項目が最上部へ集まります。<br/>
                                ・<b>HIST（直近履歴復元）</b>：直近10件までの選択セット（複数メニュー＋個別倍率）から選択して <b>OK</b> で一括復元できます（復元後の追加・解除・倍率微調整も可能）。<br/>
                                ・<b>A→Z / Z→A（名前順ソート＆★お気に入り優先）</b>：編集画面で星（<b>★</b>）を付けた項目を優先表示したうえで、名前の昇順・降順で自動整列します。右端のスクロールバーつまみをつかんで高速移動も可能です。<br/>
                                ・<b>+NEW（追加）</b>：新しい食事テンプレートを新規登録します。<br/><br/>
                                ・<b>タップ（選択）＆ 個別倍率（- / ×1.0 / +）</b>：項目をタップしてチェックを入れると右側に倍率ボタンが表示されます。<b>- / +</b> で0.25刻みの調整、中央の <b>×1.0</b> タップで任意の倍率（0.1〜10.0）を直接入力でき、各項目ごとに比例計算された糖質量が下部の <b>Total</b> に自動合算されます。<br/>
                                ・<b>長押し（編集・複製・削除）</b>：登録済みテンプレートを長押しすると編集画面が開き、数値の変更・<b>DUPLICATE</b>（複製）・<b>DELETE</b>（削除）が行えます。
                            """.trimIndent()
                            androidx.appcompat.app.AlertDialog.Builder(ctx)
                                .setTitle("QuickWizard ガイド")
                                .setMessage(app.aaps.core.utils.HtmlHelper.fromHtml(helpHtml))
                                .setPositiveButton("Close", null)
                                .show()
                        }
                    }
                    addView(titleTv)
                    addView(infoBtn)
                }

                val builder = androidx.appcompat.app.AlertDialog.Builder(ctx)
                    .setCustomTitle(qwTitleRow)
                    .setView(container)

                if (managementOnly) {
                    builder.setPositiveButton("CLOSE", null)
                } else {
                    builder.setPositiveButton("OK") { _, _ ->
                        val ordered = selectionOrder.filter { it in qwList.indices && checkedItems.getOrElse(it) { false } }
                        val remaining = qwList.indices.filter { checkedItems.getOrElse(it) { false } && it !in ordered }
                        val selectedIndices = ordered + remaining
                        if (selectedIndices.isEmpty()) return@setPositiveButton
                        saveQwHistoryEntry(selectedIndices)

                        val selCarbs = selectedIndices.sumOf { scaledCarbs(it) }
                        val selECarbs = selectedIndices.sumOf { scaledECarbs(it) }
                        val totalCarbs = selCarbs + selECarbs
                        val namesPart = selectedIndices
                            .mapNotNull { idx ->
                                val baseName = qwList[idx].buttonText().trim()
                                if (baseName.isEmpty()) return@mapNotNull null
                                val mult = itemMultipliers.getOrElse(idx) { 1.0 }
                                if (kotlin.math.abs(mult - 1.0) > 0.001) "$baseName(${formatMult(mult)})" else baseName
                            }
                            .joinToString(" + ")
                        val combinedNotes = if (selECarbs > 0) {
                            val breakdown = "（Carbs${selCarbs}g+eCarbs${selECarbs}g）"
                            if (namesPart.isNotEmpty()) "$namesPart$breakdown" else breakdown
                        } else {
                            namesPart
                        }
                        onSelected?.invoke(SelectionResult(totalCarbs, combinedNotes))
                    }
                    builder.setNegativeButton("Cancel", null)
                }

                val dialog = builder.create()
                dialog.setCanceledOnTouchOutside(false)
                dialog.setOnDismissListener {
                    childFragmentManager.unregisterFragmentLifecycleCallbacks(fmLifecycleCb)
                }
                dialog.show()
                dialog.window?.decorView?.viewTreeObserver?.addOnWindowFocusChangeListener { hasFocus ->
                    if (hasFocus) {
                        reloadTemplatesIfChanged()
                    }
                }
    }
}
