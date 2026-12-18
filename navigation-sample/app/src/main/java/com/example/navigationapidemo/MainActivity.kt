/*
 * Copyright 2024 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.example.navigationapidemo

import android.content.Intent
import android.os.Bundle
import android.widget.AdapterView.OnItemClickListener
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.navigationapidemo.EdgeToEdgeUtil.EdgeToEdgeMarginConfig
import com.example.navigationapidemo.agentic.AgenticNavActivity
import com.example.navigationapidemo.layoutdelegate.LayoutDelegateType

/** Main activity that lets the user choose a demo to launch. */
class MainActivity : AppCompatActivity() {
  private var selectedLayoutDelegateType: LayoutDelegateType = LayoutDelegateType.NONE
  private var layoutDelegateDialog: AlertDialog? = null

  public override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.main)

    selectedLayoutDelegateType =
      if (savedInstanceState != null) {
        LayoutDelegateType.IntentHelper.parseType(
          savedInstanceState.getString(KEY_SELECTED_LAYOUT_DELEGATE)
        )
      } else {
        LayoutDelegateType.IntentHelper.fromIntent(intent)
      }

    // Margins are only set if the edge-to-edge mode is enabled, it's enabled by default for Android
    // V+ devices.
    // No margins are set for pre-Android V devices.
    EdgeToEdgeUtil.setMarginForEdgeToEdgeSupport(
      listOf(EdgeToEdgeMarginConfig(view = findViewById(R.id.main_layout_container)))
    )

    val configureLayoutDelegateButton = findViewById<Button>(R.id.configure_layout_delegate_button)
    updateLayoutDelegateButtonText(configureLayoutDelegateButton)
    configureLayoutDelegateButton.setOnClickListener {
      showLayoutDelegateSelectionDialog(configureLayoutDelegateButton)
    }

    val listAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, DEMOS.keys.toList())
    val listView = findViewById<ListView>(R.id.list_view)
    listView.adapter = listAdapter
    listView.onItemClickListener = OnItemClickListener { parent, view, position, _ ->
      val demoName = parent.getItemAtPosition(position) as String
      val intent =
        Intent(view.context, DEMOS[demoName]).apply {
          putExtra(
            LayoutDelegateType.IntentHelper.EXTRA_LAYOUT_DELEGATE_TYPE,
            selectedLayoutDelegateType.name,
          )
        }
      startActivity(intent)
    }
  }

  public override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString(KEY_SELECTED_LAYOUT_DELEGATE, selectedLayoutDelegateType.name)
  }

  public override fun onDestroy() {
    layoutDelegateDialog?.dismiss()
    layoutDelegateDialog = null
    super.onDestroy()
  }

  private fun updateLayoutDelegateButtonText(configureButton: Button) {
    configureButton.text =
      if (selectedLayoutDelegateType == LayoutDelegateType.NONE) {
        getString(R.string.select_layout_delegate_prompt)
      } else {
        selectedLayoutDelegateType.displayName
      }
  }

  private fun showLayoutDelegateSelectionDialog(configureButton: Button) {
    val types = LayoutDelegateType.entries
    val displayNames = types.map { it.displayName }.toTypedArray()
    val currentIndex = types.indexOf(selectedLayoutDelegateType).coerceAtLeast(0)

    layoutDelegateDialog?.dismiss()
    layoutDelegateDialog =
      AlertDialog.Builder(this)
        .setTitle(R.string.select_layout_delegate_title)
        .setSingleChoiceItems(displayNames, currentIndex) { dialog, which ->
          selectedLayoutDelegateType = types[which]
          updateLayoutDelegateButtonText(configureButton)
          dialog.dismiss()
        }
        .create()
        .also { it.show() }
  }

  companion object {
    private const val KEY_SELECTED_LAYOUT_DELEGATE = "selected_layout_delegate"
    private val DEMOS =
      mapOf<String, Class<*>>(
        "NavViewActivity" to NavViewActivity::class.java,
        "NavFragmentActivity" to NavFragmentActivity::class.java,
        "SwappingMapAndNavActivity" to SwappingMapAndNavActivity::class.java,
        "AgenticNavActivity" to AgenticNavActivity::class.java,
      )
  }
}
