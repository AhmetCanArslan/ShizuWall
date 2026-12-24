package com.arslan.shizuwall.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.arslan.shizuwall.R
import com.arslan.shizuwall.model.AppInfo
import com.arslan.shizuwall.utils.MultiUserApps
import com.arslan.shizuwall.utils.UiUtils

class SelectedAppsAdapter(
    private val appList: List<AppInfo>,
    private val checkedKeys: Set<String>? = null,
    private val onClick: ((AppInfo) -> Unit)? = null
) : RecyclerView.Adapter<SelectedAppsAdapter.ViewHolder>() {

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val checkBox: CheckBox = itemView.findViewById(R.id.appCheckBox)
        val appIcon: ImageView = itemView.findViewById(R.id.appIcon)
        val appName: TextView = itemView.findViewById(R.id.appName)
        val profileBadge: TextView = itemView.findViewById(R.id.profileBadge)

        fun bind(appInfo: AppInfo) {
            UiUtils.loadAppIcon(appIcon, appInfo.packageName, appInfo.userId)
            appName.text = appInfo.appName
            checkedKeys?.let {
                checkBox.visibility = View.VISIBLE
                checkBox.isChecked = appInfo.key in it
            }
            onClick?.let { click ->
                itemView.setOnClickListener {
                    click(appInfo)
                    if (checkedKeys != null) checkBox.isChecked = appInfo.key in checkedKeys
                }
            }

            if (appInfo.userId != 0) {
                profileBadge.visibility = View.VISIBLE
                profileBadge.text = MultiUserApps.userLabel(itemView.context, appInfo.userId)
            } else {
                profileBadge.visibility = View.GONE
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_selected_app, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(appList[position])
    }

    override fun getItemCount(): Int = appList.size
}
