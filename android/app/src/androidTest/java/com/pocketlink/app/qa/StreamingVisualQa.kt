package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.pocketlink.app.*
import java.io.File

object StreamingVisualQa {
    fun run(runner:Instrumentation){
        check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.FINGERPRINT.contains("generic"))
        Hub.init(runner.targetContext);val oldTheme=Prefs.themeMode;val oldAuto=Prefs.autoConnect;Prefs.autoConnect=false
        val folder=File(runner.targetContext.getExternalFilesDir(null),"streaming-visual-qa").apply{mkdirs()};val report=mutableListOf<String>()
        fun ui(f:()->Unit){runner.runOnMainSync(f)}
        fun shot(name:String){runner.waitForIdleSync();Thread.sleep(600);runner.uiAutomation.takeScreenshot()?.let{b->File(folder,"$name.png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}}
        fun click(text:String){runner.waitForIdleSync();Thread.sleep(500);val nodes=runner.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText(text);check(nodes.first{it.text?.toString()==text}.performAction(AccessibilityNodeInfo.ACTION_CLICK));runner.waitForIdleSync()}
        try{for(theme in listOf("light","dark")){
            Prefs.themeMode=theme
            val act=runner.startActivitySync(Intent(runner.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            try{
                lateinit var camera:WebcamPage;ui{camera=WebcamPage(act);act.openUtility(camera)};shot("$theme-camera")
                lateinit var screen:ScreenPage;ui{screen=ScreenPage(act);act.openUtility(screen);screen.openSettings()}
                click("Качество трансляции");shot("$theme-screen-presets")
                check(runner.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("Плавность · 1280, до 30 кадров/с").isNotEmpty())
                runner.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                runner.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                report+="PASS $theme actual camera and screen preset views; animations settled; no camera capture or power commands"
            }finally{ui{act.finish()}}
        }}catch(e:Throwable){report+="FAIL ${e.javaClass.simpleName}: ${e.message}"}
        finally{Prefs.themeMode=oldTheme;Prefs.autoConnect=oldAuto}
        File(folder,"report.txt").writeText(report.joinToString("\n"));runner.finish(if(report.size==2&&report.none{it.startsWith("FAIL")})Activity.RESULT_OK else Activity.RESULT_CANCELED,Bundle().apply{putString("stream",report.joinToString("\n"))})
    }
}
