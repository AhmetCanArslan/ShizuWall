package com.arslan.shizuwall.adapters

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.drawable.Animatable
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import com.arslan.shizuwall.model.AppInfo
import androidx.recyclerview.widget.RecyclerView
import com.arslan.shizuwall.FirewallMode
import com.arslan.shizuwall.R
import com.google.android.material.card.MaterialCardView
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.color.MaterialColors
import androidx.core.graphics.ColorUtils
import androidx.core.view.children
import androidx.core.animation.doOnEnd
import com.arslan.shizuwall.utils.MorphIconDrawable
import com.arslan.shizuwall.utils.MultiUserApps
import com.arslan.shizuwall.utils.UiUtils

class AppInfoDiffCallback : DiffUtil.ItemCallback<AppInfo>() {
    override fun areItemsTheSame(oldItem: AppInfo, newItem: AppInfo): Boolean {
        return oldItem.key == newItem.key
    }

    override fun areContentsTheSame(oldItem: AppInfo, newItem: AppInfo): Boolean {
        return oldItem == newItem
    }
}

class AppListAdapter(
    private val onAppClick: (AppInfo) -> Unit,
    private val onAppLongClick: (AppInfo) -> Unit,
    private val onAppIconClick: (AppInfo) -> Unit = {},
    private val onAppSwitchLongClick: (AppInfo) -> Unit = {},
    private val onInstallHelper: (AppInfo) -> Unit = {}
) : ListAdapter<AppInfo, AppListAdapter.AppViewHolder>(AppInfoDiffCallback()) {

    private val iconCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.byteCount / 1024
        }
    }

    private var selectionEnabled: Boolean = true

    fun setSelectionEnabled(enabled: Boolean) {
        if (selectionEnabled != enabled) {
            selectionEnabled = enabled
            notifyItemRangeChanged(0, itemCount)
        }
    }

    private var favoriteEnabled: Boolean = true

    fun setFavoriteEnabled(enabled: Boolean) {
        if (favoriteEnabled != enabled) {
            favoriteEnabled = enabled
            notifyItemRangeChanged(0, itemCount)
        }
    }

    private var infoButtonEnabled: Boolean = true

    fun setInfoButtonEnabled(enabled: Boolean) {
        if (infoButtonEnabled != enabled) {
            infoButtonEnabled = enabled
            notifyItemRangeChanged(0, itemCount)
        }
    }

    private var isHybridMode: Boolean = false
    private var isWhitelistMode: Boolean = false

    fun setMode(mode: FirewallMode) {
        val hybrid = mode == FirewallMode.HYBRID
        val whitelist = mode == FirewallMode.WHITELIST
        if (isHybridMode == hybrid && isWhitelistMode == whitelist) return
        isHybridMode = hybrid
        isWhitelistMode = whitelist
        notifyItemRangeChanged(0, itemCount)
    }

    private var mobileOnlyPackages: Set<String> = emptySet()
    private var wifiOnlyPackages: Set<String> = emptySet()

    private fun Set<String>.symmetricDifference(other: Set<String>): Set<String> = (this - other) + (other - this)

    fun setMobileOnlyPackages(packages: Set<String>, wifi: Set<String>) {
        if (mobileOnlyPackages == packages && wifiOnlyPackages == wifi) return
        val changed = mobileOnlyPackages.symmetricDifference(packages) + wifiOnlyPackages.symmetricDifference(wifi)
        mobileOnlyPackages = packages
        wifiOnlyPackages = wifi
        currentList.forEachIndexed { index, app -> if (app.key in changed) notifyItemChanged(index) }
    }

    inner class AppViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val card: MaterialCardView = itemView as MaterialCardView
        val appIcon: ImageView = itemView.findViewById(R.id.appIcon)
        val appName: TextView = itemView.findViewById(R.id.appName)
        val packageName: TextView = itemView.findViewById(R.id.packageName)
        val appSwitch: ImageView = itemView.findViewById(R.id.appSwitch)
        val profileBadge: TextView = itemView.findViewById(R.id.profileBadge)
        val modeDropdownText: MaterialButton = itemView.findViewById(R.id.modeDropdownText)
        val appInfoButton: ImageView = itemView.findViewById(R.id.appInfoButton)
        val favoriteBadge: ImageView = itemView.findViewById(R.id.favoriteBadge)
        private var boundKey: String? = null
        private var boundFavorite: Boolean? = null
        private var boundSelected: Boolean? = null
        private var boundScope: Int? = null
        private var boundMode: Int? = null
        private var boundIconRes: Int = 0
        private var modeMorphAnimator: ValueAnimator? = null
        private var boundModeShown: Boolean? = null
        private var cardColorAnimator: ValueAnimator? = null

        fun bind(appInfo: AppInfo) {
            val pkg = appInfo.packageName

            UiUtils.loadAppIcon(appIcon, pkg, appInfo.userId, iconCache)

            appName.text = appInfo.appName
            packageName.text = pkg

            if (appInfo.userId != 0) {
                profileBadge.visibility = View.VISIBLE
                profileBadge.text = MultiUserApps.userLabel(itemView.context, appInfo.userId)
            } else {
                profileBadge.visibility = View.GONE
            }

            appInfoButton.visibility = if (infoButtonEnabled) View.VISIBLE else View.GONE
            appInfoButton.setOnClickListener { onAppIconClick(appInfo) }
            appInfoButton.contentDescription = itemView.context.getString(
                R.string.app_info_icon_content_description, appInfo.appName
            )
            appInfoButton.imageTintList = android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(
                    itemView, com.google.android.material.R.attr.colorOnSurfaceVariant
                )
            )

            val showMode = appInfo.isSelected && isHybridMode
            val sameItem = boundKey == appInfo.key
            val appeared = showMode && sameItem && boundModeShown == false
            val modeChanged = showMode && sameItem && boundMode != null && boundMode != appInfo.appFirewallMode
            boundModeShown = showMode
            boundMode = appInfo.appFirewallMode
            modeDropdownText.animate().cancel()
            modeDropdownText.visibility = if (showMode) View.VISIBLE else View.GONE
            val iconRes = HYBRID_ICONS.getOrElse(appInfo.appFirewallMode) { R.drawable.wifi_off_24px }
            when {
                appeared -> {
                    modeDropdownText.icon = itemView.context.getDrawable(iconRes)
                    modeDropdownText.alpha = 0f
                    modeDropdownText.animate().alpha(1f).setDuration(MODE_MORPH_MS).start()
                }
                modeChanged -> morphModeIcon(boundIconRes, iconRes)
                boundIconRes != iconRes || modeMorphAnimator?.isRunning != true -> {
                    modeDropdownText.icon = itemView.context.getDrawable(iconRes)
                    modeDropdownText.alpha = 1f
                }
            }
            boundIconRes = iconRes

            val scope = scopeOf(appInfo.key)
            val fromScope = boundScope.takeIf { boundKey == appInfo.key && it != scope }
            boundScope = scope
            if (fromScope != null) animateScope(fromScope, scope, appInfo.isSelected) else appSwitch.setImageResource(switchIcon(appInfo.key, appInfo.isSelected, false))
            val tintColor = if (appInfo.isSelected) {
                MaterialColors.getColor(itemView, android.R.attr.colorPrimary)
            } else {
                MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorOnSurfaceVariant)
            }
            appSwitch.imageTintList = android.content.res.ColorStateList.valueOf(tintColor)
            itemView.contentDescription = itemView.context.getString(
                if (appInfo.isSelected) R.string.app_switch_selected else R.string.app_switch_unselected,
                appInfo.appName, appInfo.packageName
            )

            val surfaceColor = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorSurface)
            val surfaceVariantColor = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorSurfaceVariant)
            val cardBgColor = if (appInfo.isSelected) {
                val primaryContainer = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorPrimaryContainer)
                ColorUtils.blendARGB(surfaceColor, primaryContainer, 0.55f)
            } else {
                ColorUtils.blendARGB(surfaceColor, surfaceVariantColor, 0.25f)
            }
            val animateSelection = boundKey == appInfo.key && boundSelected != null &&
                boundSelected != appInfo.isSelected
            boundSelected = appInfo.isSelected
            cardColorAnimator?.cancel()
            if (animateSelection) {
                animateSelection(card.cardBackgroundColor.defaultColor, cardBgColor)
            } else {
                card.setCardBackgroundColor(cardBgColor)
            }

            val accent = if (appInfo.isSelected) {
                MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorOnPrimaryContainer)
            } else {
                MaterialColors.getColor(itemView, android.R.attr.colorPrimary)
            }
            favoriteBadge.imageTintList = android.content.res.ColorStateList.valueOf(accent)
            favoriteBadge.backgroundTintList = android.content.res.ColorStateList.valueOf(cardBgColor)
            val animateFavorite = boundKey == appInfo.key && boundFavorite != null &&
                boundFavorite != appInfo.isFavorite
            boundKey = appInfo.key
            boundFavorite = appInfo.isFavorite
            if (animateFavorite) {
                animateFavoriteBadge(appInfo.isFavorite)
            } else {
                showFavoriteBadge(appInfo.isFavorite)
            }

            if (favoriteEnabled) {
                itemView.setOnLongClickListener {
                    onAppLongClick(appInfo)
                    true
                }
            } else {
                itemView.setOnLongClickListener(null)
            }

            val dim = if (appInfo.isSelectable) 1f else 0.5f
            (appInfoButton.parent as ViewGroup).children.forEach { it.alpha = if (it === appInfoButton) 1f else dim }
            bindInteractions(appInfo, selectionEnabled)
        }

        fun flash() {
            cardColorAnimator?.cancel()
            val base = card.cardBackgroundColor.defaultColor
            val highlight = ColorUtils.blendARGB(base, MaterialColors.getColor(itemView, android.R.attr.colorPrimary), 0.4f)
            cardColorAnimator = ValueAnimator.ofArgb(base, highlight).apply {
                duration = FLASH_MS
                repeatMode = ValueAnimator.REVERSE
                repeatCount = 5
                addUpdateListener { card.setCardBackgroundColor(it.animatedValue as Int) }
                start()
            }
        }

        private fun animateSelection(fromColor: Int, toColor: Int) {
            cardColorAnimator = ValueAnimator.ofArgb(fromColor, toColor).apply {
                duration = SELECTION_ANIM_MS
                addUpdateListener { card.setCardBackgroundColor(it.animatedValue as Int) }
                start()
            }
            appSwitch.setImageResource(switchIcon(boundKey.orEmpty(), boundSelected == true, true))
            (appSwitch.drawable as? Animatable)?.start()
        }

        private fun scopeOf(key: String) = when (key) {
            in wifiOnlyPackages -> 2
            in mobileOnlyPackages -> 1
            else -> 0
        }

        private fun slashIndex(selected: Boolean) = if (selected != isWhitelistMode) 0 else 1

        private fun switchIcon(key: String, selected: Boolean, animated: Boolean): Int =
            SWITCH_ICONS[scopeOf(key)][(if (animated) 2 else 0) + slashIndex(selected)]

        private fun animateScope(from: Int, to: Int, selected: Boolean) {
            val res = if (to != 0) SCOPE_IN[to] else SCOPE_OUT[from]
            appSwitch.setImageResource(res[slashIndex(selected)])
            (appSwitch.drawable as? Animatable)?.start()
        }

        private fun morphModeIcon(fromRes: Int, toRes: Int) {
            val ctx = itemView.context
            val morph = MorphIconDrawable(ctx, fromRes, toRes)
            modeDropdownText.icon = morph
            modeMorphAnimator?.cancel()
            modeMorphAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = MODE_MORPH_MS
                interpolator = androidx.interpolator.view.animation.FastOutSlowInInterpolator()
                addUpdateListener { morph.progress = it.animatedValue as Float }
                doOnEnd { modeDropdownText.icon = ctx.getDrawable(toRes) }
                start()
            }
        }

        private fun showFavoriteBadge(favorite: Boolean) {
            favoriteBadge.animate().cancel()
            favoriteBadge.visibility = if (favorite) View.VISIBLE else View.GONE
            favoriteBadge.alpha = if (favorite) 1f else 0f
            favoriteBadge.scaleX = 1f
            favoriteBadge.scaleY = 1f
        }

        private fun animateFavoriteBadge(favorite: Boolean) {
            favoriteBadge.animate().cancel()
            if (favorite) {
                favoriteBadge.visibility = View.VISIBLE
                favoriteBadge.alpha = 0f
                favoriteBadge.scaleX = FAVORITE_SCALE_FROM
                favoriteBadge.scaleY = FAVORITE_SCALE_FROM
                favoriteBadge.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(FAVORITE_FADE_IN_MS)
                    .setInterpolator(OvershootInterpolator())
                    .start()
            } else {
                favoriteBadge.animate()
                    .alpha(0f)
                    .scaleX(FAVORITE_SCALE_FROM)
                    .scaleY(FAVORITE_SCALE_FROM)
                    .setDuration(FAVORITE_FADE_OUT_MS)
                    .setInterpolator(AccelerateInterpolator())
                    .withEndAction { favoriteBadge.visibility = View.GONE }
                    .start()
            }
        }

        private fun bindInteractions(appInfo: AppInfo, selectionEnabled: Boolean) {
            val blockable = appInfo.isSelectable
            if (selectionEnabled && blockable) {
                val toggled = appInfo.copy(isSelected = !appInfo.isSelected)
                appSwitch.isEnabled = true
                appSwitch.alpha = 1.0f
                itemView.isClickable = true
                itemView.setOnClickListener { onAppClick(toggled) }
                appSwitch.setOnClickListener { onAppClick(toggled) }
                appSwitch.setOnLongClickListener { onAppSwitchLongClick(appInfo); true }
                modeDropdownText.setOnClickListener { view -> showModePopupMenu(view, appInfo) }
                return
            }

            appSwitch.setOnLongClickListener(null)
            appSwitch.alpha = 0.4f
            modeDropdownText.setOnClickListener(null)

            val explainUnsupported = selectionEnabled && !blockable
            itemView.isClickable = explainUnsupported
            appSwitch.isEnabled = explainUnsupported
            appSwitch.setOnClickListener { itemView.performClick() }
            if (explainUnsupported) {
                itemView.setOnClickListener {
                    val message = when {
                        appInfo.vpnLocked -> R.string.vpn_other_profiles_unsupported
                        appInfo.hasInternet -> R.string.app_unsupported_system_uid
                        else -> R.string.app_info_internet_no
                    }
                    val snackbar = Snackbar.make(itemView, message, Snackbar.LENGTH_LONG).setTextMaxLines(4)
                    if (appInfo.vpnLocked) snackbar.setAction(R.string.install_helper) { onInstallHelper(appInfo) }
                    else snackbar.setAction(R.string.ok) { }
                    snackbar.show()
                }
            } else {
                itemView.setOnClickListener(null)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_app, parent, false)
        return AppViewHolder(view)
    }

    private fun showModePopupMenu(anchor: android.view.View, appInfo: AppInfo) {
        val popupMenu = androidx.appcompat.widget.PopupMenu(anchor.context, anchor)
        val tint = android.content.res.ColorStateList.valueOf(
            MaterialColors.getColor(anchor, com.google.android.material.R.attr.colorOnSurface)
        )
        intArrayOf(R.string.hybrid_mode_default_block, R.string.hybrid_mode_smart_foreground, R.string.hybrid_mode_screen_lock)
            .forEachIndexed { index, label ->
                popupMenu.menu.add(0, index, index, anchor.context.getString(label))
                    .setIcon(HYBRID_ICONS[index]).iconTintList = tint
            }
        popupMenu.setForceShowIcon(true)
        popupMenu.setOnMenuItemClickListener { menuItem ->
            if (appInfo.appFirewallMode != menuItem.itemId) {
                onAppClick(appInfo.copy(appFirewallMode = menuItem.itemId))
            }
            true
        }
        popupMenu.show()
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    private companion object {
        const val FAVORITE_FADE_IN_MS = 260L
        const val FAVORITE_FADE_OUT_MS = 160L
        const val FAVORITE_SCALE_FROM = 0.4f
        const val FLASH_MS = 350L
        const val SELECTION_ANIM_MS = 220L
        const val MODE_MORPH_MS = 380L
        val HYBRID_ICONS = listOf(R.drawable.wifi_off_24px, R.drawable.intelligence_24px, R.drawable.mobile_lock_portrait_24px)
        val SWITCH_ICONS = listOf(
            intArrayOf(R.drawable.circle_block_24dp, R.drawable.circle_24dp, R.drawable.avd_slash_draw, R.drawable.avd_slash_erase),
            intArrayOf(R.drawable.mobile_circle_block_24dp, R.drawable.mobile_circle_24dp, R.drawable.avd_mobile_draw, R.drawable.avd_mobile_erase),
            intArrayOf(R.drawable.wifi_circle_block_24dp, R.drawable.wifi_circle_24dp, R.drawable.avd_wifi_draw, R.drawable.avd_wifi_erase)
        )
        val SCOPE_IN = listOf(
            intArrayOf(),
            intArrayOf(R.drawable.avd_mobile_bars_in_block, R.drawable.avd_mobile_bars_in),
            intArrayOf(R.drawable.avd_wifi_arcs_in_block, R.drawable.avd_wifi_arcs_in)
        )
        val SCOPE_OUT = listOf(
            intArrayOf(),
            intArrayOf(R.drawable.avd_mobile_bars_out_block, R.drawable.avd_mobile_bars_out),
            intArrayOf(R.drawable.avd_wifi_arcs_out_block, R.drawable.avd_wifi_arcs_out)
        )
    }
}
