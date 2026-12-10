/*
 * Copyright (C) 2026 The LineageOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.icons

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.UserHandle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.android.launcher3.R
import com.android.launcher3.dagger.LauncherComponentProvider
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR

/**
 * "Edit" of an app: a dialog with its icon and name. Tapping the icon picks another: the app's
 * own, one of an installed icon pack (searchable) or an image from the gallery or the files.
 * Reset gives the app back what it shipped with; Save keeps the choice in [IconOverrides], which
 * [IconCache] applies wherever the app is shown.
 */
class IconEditActivity : Activity() {

    private val overrides by lazy { LauncherComponentProvider.get(this).iconOverrides }

    private lateinit var component: ComponentName
    private lateinit var user: UserHandle

    private val existing by lazy { overrides.get(component, user) }
    private var source = IconSource.DEFAULT
    private var pack: String? = null
    private var drawable: String? = null
    private var file: String? = null

    /** Images stored during this dialog: the ones not saved are removed when it closes. */
    private val createdFiles = mutableListOf<String>()
    private var savedFile: String? = null

    private lateinit var nameField: EditText
    private lateinit var iconView: ImageView
    private var picking = false
    private var typedName: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cn =
            intent.getStringExtra(EXTRA_COMPONENT)?.let(ComponentName::unflattenFromString)
        val handle = intent.getParcelableExtra(EXTRA_USER, UserHandle::class.java)
        if (cn == null || handle == null) return finish()
        component = cn
        user = handle
        existing?.let {
            source = it.source
            pack = it.pack
            drawable = it.drawable
            file = it.file
        }
        showMain()
    }

    override fun onDestroy() {
        createdFiles.filter { it != savedFile }.forEach(overrides::deleteFile)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (picking) showMain() else super.onBackPressed()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data?.takeIf { requestCode == REQUEST_IMAGE && resultCode == RESULT_OK }
        uri ?: return
        // The scaling reads and writes files: off the main thread.
        MODEL_EXECUTOR.execute {
            val name = overrides.saveImage(uri)
            MAIN_EXECUTOR.execute { onImageSaved(name) }
        }
    }

    private fun onImageSaved(name: String?) {
        if (isDestroyed) return
        if (name == null) {
            Toast.makeText(this, R.string.icon_edit_image_failed, Toast.LENGTH_SHORT).show()
            return
        }
        createdFiles += name
        select(IconSource.IMAGE, file = name)
    }

    private fun select(
        newSource: String,
        newPack: String? = null,
        newDrawable: String? = null,
        file: String? = null,
    ) {
        source = newSource
        pack = newPack
        drawable = newDrawable
        this.file = file
        showMain()
    }

    private fun currentSelection() = IconOverride(null, source, pack, drawable, file)

    private fun showMain() {
        picking = false
        val name = typedName ?: existing?.label ?: overrides.loadOriginalLabel(component, user)
        setContentView(buildMain(name?.toString().orEmpty()))
        sizeWindow(heightFraction = null)
    }

    private fun buildMain(name: String): View {
        val root = column()
        root.addView(title(R.string.icon_edit_title))

        iconView =
            ImageView(this).apply {
                contentDescription = getString(R.string.icon_edit_change_icon)
                setImageDrawable(overrides.loadDrawable(component, user, currentSelection()))
                setOnClickListener { showSourceChoice() }
                layoutParams = LinearLayout.LayoutParams(dp(72), dp(72)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(16)
                }
            }
        root.addView(iconView)

        nameField =
            EditText(this).apply {
                setText(name)
                setSelectAllOnFocus(true)
                setSingleLine()
                hint = getString(R.string.icon_edit_name_hint)
                addTextChangedListener(afterChange { typedName = it })
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = dp(16)
                }
            }
        root.addView(nameField)

        root.addView(buildButtons())
        return root
    }

    private fun buildButtons(): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(16)
            }
            addView(button(R.string.icon_edit_reset) { onReset() })
            addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
            addView(button(android.R.string.cancel) { finish() })
            addView(button(R.string.icon_edit_save) { onSave() })
        }

    private fun onReset() {
        overrides.reset(component, user)
        finish()
    }

    private fun onSave() {
        val original = overrides.loadOriginalLabel(component, user)?.toString()
        val typed = nameField.text.toString().trim()
        val label = typed.takeIf { it.isNotEmpty() && it != original }
        val chosen = IconOverride(label, source, pack, drawable, file)
        savedFile = file
        overrides.save(component, user, chosen)
        finish()
    }

    private fun showSourceChoice() {
        val packs = IconPack.findInstalled(this)
        val labels =
            listOf(getString(R.string.icon_edit_source_app)) +
                packs.map { it.second.toString() } +
                getString(R.string.icon_edit_source_gallery)
        AlertDialog.Builder(this)
            .setTitle(R.string.icon_edit_pick_title)
            .setItems(labels.toTypedArray()) { _, which ->
                when (which) {
                    0 -> select(IconSource.APP)
                    labels.lastIndex -> pickImage()
                    else -> showPackIcons(packs[which - 1].first)
                }
            }
            .show()
    }

    private fun pickImage() {
        val request =
            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
        try {
            startActivityForResult(request, REQUEST_IMAGE)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.icon_edit_image_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** The searchable grid of [packageName]'s icons, its own match for the app first. */
    private fun showPackIcons(packageName: String) {
        val iconPack = overrides.getPack(packageName) ?: return
        picking = true
        val match = iconPack.findMatch(component)
        val all = iconPack.listIcons()
        val ordered = listOfNotNull(match?.takeIf { it in all }) + all.filter { it != match }
        val adapter = PackIconsAdapter(iconPack, ordered)

        val root = column()
        root.addView(title(R.string.icon_edit_pick_title))
        val empty =
            TextView(this).apply {
                setText(R.string.icon_edit_pack_empty)
                visibility = View.GONE
                gravity = Gravity.CENTER
            }
        val search =
            EditText(this).apply {
                setSingleLine()
                hint = getString(R.string.icon_edit_pack_search)
                addTextChangedListener(
                    afterChange {
                        adapter.filter(it)
                        empty.visibility = if (adapter.count == 0) View.VISIBLE else View.GONE
                    }
                )
            }
        root.addView(search)
        root.addView(
            GridView(this).apply {
                this.adapter = adapter
                numColumns = GridView.AUTO_FIT
                columnWidth = dp(72)
                stretchMode = GridView.STRETCH_COLUMN_WIDTH
                setOnItemClickListener { _, _, position, _ ->
                    select(IconSource.PACK, packageName, adapter.getItem(position))
                }
            },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f),
        )
        root.addView(empty)
        setContentView(root)
        sizeWindow(heightFraction = 0.8f)
    }

    private fun sizeWindow(heightFraction: Float?) {
        val metrics = resources.displayMetrics
        val width = minOf((metrics.widthPixels * 0.9f).toInt(), dp(480))
        val height = heightFraction?.let { (metrics.heightPixels * it).toInt() } ?: WRAP_CONTENT
        window.setLayout(width, height)
    }

    /** The icons of one pack, narrowed by what is typed; each loads when it scrolls into view. */
    private inner class PackIconsAdapter(
        private val iconPack: IconPack,
        private val all: List<String>,
    ) : BaseAdapter() {

        private var shown = all
        private val dpi = resources.displayMetrics.densityDpi

        fun filter(query: String) {
            val text = query.trim()
            shown = all.filter { it.contains(text, ignoreCase = true) }
            notifyDataSetChanged()
        }

        override fun getCount() = shown.size

        override fun getItem(position: Int) = shown[position]

        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view =
                convertView as? ImageView
                    ?: ImageView(this@IconEditActivity).apply {
                        layoutParams = ViewGroup.LayoutParams(dp(72), dp(72))
                        setPadding(dp(8), dp(8), dp(8), dp(8))
                    }
            view.setImageDrawable(iconPack.loadIcon(shown[position], dpi))
            return view
        }
    }

    private fun column() =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(16))
        }

    private fun title(text: Int) =
        TextView(this).apply {
            setText(text)
            textSize = 20f
        }

    private fun button(text: Int, onClick: () -> Unit) =
        Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            setText(text)
            setOnClickListener { onClick() }
        }

    private fun afterChange(onChanged: (String) -> Unit) =
        object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) =
                Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) =
                Unit

            override fun afterTextChanged(s: Editable?) = onChanged(s?.toString().orEmpty())
        }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val EXTRA_COMPONENT = "component"
        private const val EXTRA_USER = "user"
        private const val REQUEST_IMAGE = 1

        /** Opens the dialog for [component] of [user], from any context (the taskbar's too). */
        @JvmStatic
        fun start(context: Context, component: ComponentName?, user: UserHandle) {
            component ?: return
            context.startActivity(
                Intent(context, IconEditActivity::class.java)
                    .putExtra(EXTRA_COMPONENT, component.flattenToString())
                    .putExtra(EXTRA_USER, user)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
