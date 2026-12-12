package com.pocketlink.app

import android.view.View
import android.widget.ScrollView

class HomePage(act:MainActivity,private val showClipboard:Boolean=false):Page(act){
    private val body=vbox(act,16)
    private var clipboardPending=showClipboard
    override val root:View=ScrollView(act).apply{isFillViewport=true;addView(body)}
    override val hasSettings=true
    override fun openSettings(){act.openUtility(DashboardEditorPage(act))}
    override fun onShow(){render();if(clipboardPending){clipboardPending=false;root.post{act.openUtility(FilesPage(act).apply{openClipboard()})}}}
    override fun onHub(ev:String,data:Any?){if(ev=="state"||ev=="config")render()}
    private fun render(){
        body.removeAllViews();body.addView(pageHeading(act,"Главная"))
        val online=Hub.state==Hub.State.ONLINE
        val device=card(act,16)
        device.addView(tv(act,if(online)Hub.pcName.ifEmpty{"Мой компьютер"}else if(Hub.state==Hub.State.CONNECTING)"Подключение к компьютеру"else"Подключите устройство",18f,T.text,true))
        device.addView(muted(act,if(online)"Подключено · защищённое соединение"else Hub.lastError.ifEmpty{"Пульт, файлы и буфер — после подключения ПК"},13f),lp(t=5,ctx=act))
        device.isClickable=true;device.isFocusable=true;device.contentDescription="Устройства и подключение";device.setOnClickListener{act.showDevices()}
        body.addView(device,lp(b=12,ctx=act))
        body.addView(actionRow(act,"Найти функцию","Поиск по всему PocketLink"){act.openUtility(FunctionDirectoryPage(act))},lp(b=16,ctx=act))
        val heading=hbox(act);heading.addView(tv(act,"Избранное",19f,T.text,true),lp(0,weight=1f,ctx=act))
        heading.addView(iconBtn(act,R.drawable.ic_tune,44,T.accent,T.accentSoft){openSettings()}.apply{contentDescription="Настроить главную"})
        body.addView(heading,lp(b=10,ctx=act))
        val favorites=DashboardPrefs.favorites(act).mapNotNull{id->Destinations.available(act).find{it.id==id}}
        destinationGrid(act,body,favorites)
        if(favorites.isEmpty())body.addView(infoBanner(act,"Добавьте нужные действия в избранное","Добавить"){openSettings()})
        val recent=DashboardPrefs.recent(act).filter{it !in DashboardPrefs.favorites(act)}.mapNotNull{id->Destinations.available(act).find{it.id==id}}.take(3)
        if(recent.isNotEmpty()){
            body.addView(sectionTitle(act,"Недавно открывали"))
            recent.forEach{item->body.addView(actionRow(act,item.title,item.detail){Destinations.open(act,item.id)},lp(b=6,ctx=act))}
        }
        body.addView(muted(act,"Удерживайте карточку, чтобы добавить или убрать её из избранного.",12f),lp(t=12,ctx=act))
    }
}
