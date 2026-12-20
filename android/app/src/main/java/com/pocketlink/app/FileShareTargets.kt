package com.pocketlink.app

import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.AbsListView

/** Immutable list for one chooser. Resolve by the certificate that was actually shown. */
internal class FileShareTargets(private val act: MainActivity) : BaseAdapter() {
    data class Choice(val title: String, val hint: String, val pc: String? = null, val nearby: Boolean = false)

    private val choices = buildList {
        val selected = Hub.shareDestination()
        val saved = Prefs.pcs().filter { it.key != null && it.fingerprint.length == 64 }
        val labels = displayNames(saved)
        for (device in saved.sortedByDescending { it.fingerprint == selected }) {
            val id = device.fingerprint
            val hint = when {
                id == Hub.connectedId && Hub.can("files") -> "Подключён · отправить сейчас"
                id == Hub.connectedId -> "В очередь · на ПК отключён доступ к файлам"
                id == selected -> "Подключиться и отправить"
                else -> "В очередь до подключения к этому ПК"
            }
            add(Choice(labels.getValue(id), hint, pc = id))
        }
        if (isEmpty()) add(Choice("Подключить ПК", "После сопряжения поделитесь файлом ещё раз"))
        add(Choice("На телефон рядом", "Напрямую, без компьютера", nearby = true))
    }

    override fun getCount() = choices.size
    override fun getItem(position: Int) = choices[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val option = getItem(position)
        val icon = if (option.nearby) R.drawable.ic_nearby_phone else R.drawable.ic_computer
        return hbox(act).apply {
            layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(act.dp(22),act.dp(10),act.dp(18),act.dp(10))
            minimumHeight = act.dp(62)
            addView(ImageView(act).apply {
                setImageResource(icon)
                setColorFilter(T.accent)
                background = roundBg(T.panel2, 12, act)
                val pad = act.dp(8)
                setPadding(pad,pad,pad,pad)
            },lp(act.dp(38),act.dp(38),r=12,ctx=act))
            val text = vbox(act)
            text.addView(tv(act,option.title,15f,T.text,true))
            text.addView(muted(act,option.hint,13f),lp(t=2,ctx=act))
            addView(text,lp(0,weight=1f,ctx=act))
        }
    }

    companion object {
        // Equal computer names do not identify a destination, even on the same address.
        fun displayNames(pcs: List<SavedPc>): Map<String,String> {
            val base = pcs.associate { pc ->
                pc.fingerprint to pc.name.replace('\n',' ').replace('\r',' ').trim().ifBlank { "Компьютер" }
            }
            val counts = base.values.groupingBy { it.lowercase() }.eachCount()
            return base.mapValues { (id,name) ->
                if (counts[name.lowercase()] == 1) name else "$name · ID ${id.take(8)}"
            }
        }
    }
}
