package com.example.appar.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.widget.ImageView
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import com.example.appar.R
import com.example.appar.data.PreferencesRepository
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch

class AppDialogs(private val context: Context) {

    interface MenuCallback {
        fun onReload()
        fun onChangeScale()
        fun onToggleF9(enabled: Boolean)
        fun onReturnToStart()
        fun onCheckUpdates()
        fun onShowAbout()
        fun onLogoffRequested()
    }

    fun showMainMenu(
        callback: MenuCallback,
        currentScale: Int? = null,
        isF9Enabled: Boolean = false
    ) {
        val dialog = BottomSheetDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.bottom_sheet_menu, null)
        dialog.setContentView(view)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.navigationBarColor = Color.parseColor("#19232D")
        (view.parent as? android.view.View)?.setBackgroundResource(R.drawable.bg_bottom_sheet_dark)
        dialog.findViewById<android.view.View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundResource(R.drawable.bg_bottom_sheet_dark)

        view.findViewById<MaterialButton>(R.id.menuBtnReload).setOnClickListener {
            dialog.dismiss()
            callback.onReload()
        }
        val scaleButton = view.findViewById<MaterialButton>(R.id.menuBtnScale)
        if (currentScale != null) {
            scaleButton.text = "Tamanho dos textos • $currentScale%"
        }
        scaleButton.setOnClickListener {
            dialog.dismiss()
            callback.onChangeScale()
        }

        val f9Card = view.findViewById<MaterialCardView>(R.id.menuCardF9Toggle)
        val f9Switch = view.findViewById<MaterialSwitch>(R.id.menuSwitchF9)
        val f9Icon = view.findViewById<ImageView>(R.id.menuIconF9)
        val syncF9Visual: (Boolean) -> Unit = { enabled ->
            f9Switch.isChecked = enabled
            val tintColor = if (enabled) {
                ContextCompat.getColor(context, R.color.sap_green_border)
            } else {
                Color.parseColor("#8FA3B5")
            }
            ImageViewCompat.setImageTintList(f9Icon, ColorStateList.valueOf(tintColor))
        }
        syncF9Visual(isF9Enabled)
        f9Card.setOnClickListener {
            val newState = !f9Switch.isChecked
            syncF9Visual(newState)
            callback.onToggleF9(newState)
        }

        view.findViewById<MaterialButton>(R.id.menuBtnStart).setOnClickListener {
            dialog.dismiss()
            callback.onReturnToStart()
        }
        view.findViewById<MaterialButton>(R.id.menuBtnUpdates).setOnClickListener {
            dialog.dismiss()
            callback.onCheckUpdates()
        }
        view.findViewById<MaterialButton>(R.id.menuBtnAbout).setOnClickListener {
            dialog.dismiss()
            callback.onShowAbout()
        }
        view.findViewById<MaterialButton>(R.id.menuBtnLogoff).setOnClickListener {
            dialog.dismiss()
            callback.onLogoffRequested()
        }

        dialog.show()
    }

    fun showScaleChooser(
        currentScale: Int,
        onScaleSelected: (newScale: Int) -> Unit
    ) {
        val scales = PreferencesRepository.AVAILABLE_SCALES
        val options = PreferencesRepository.SCALE_LABELS
        val selectedIndex = scales.indexOf(currentScale).coerceAtLeast(0)

        MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_AppAR_DarkDialog)
            .setTitle("Tamanho dos textos")
            .setSingleChoiceItems(options, selectedIndex) { dialog, selected ->
                onScaleSelected(scales[selected])
                dialog.dismiss()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    fun showReturnToStartConfirmation(onConfirm: () -> Unit) {
        MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_AppAR_DarkDialog)
            .setTitle("Voltar ao início?")
            .setMessage("A operação atual pode ser interrompida.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Continuar") { _, _ -> onConfirm() }
            .show()
    }

    fun showAboutDialog(versionName: String, versionCode: Long) {
        MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_AppAR_DarkDialog)
            .setTitle("SAP ALCAST")
            .setMessage("Versão instalada: $versionName (Build $versionCode)\n\n" +
                    "Interface simplificada para coletores Android com SAP ITS Mobile. A leitura física permanece sob controle do coletor.\n\n" +
                    "Desenvolvido por Erick Jaboinski e Marcos Gustavo de Lima. Copyright © 2026 Erick Jaboinski. Todos os direitos reservados.")
            .setPositiveButton("OK", null)
            .show()
    }

    fun showLogoffConfirmation(onConfirm: () -> Unit) {
        MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_AppAR_DarkDialog)
            .setTitle("Sair do SAP?")
            .setMessage("A sessão deste coletor será limpa e a tela de entrada do SAP será aberta. Operações não salvas podem ser perdidas.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Logoff") { _, _ -> onConfirm() }
            .show()
    }
}
