package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.pocketlink.app.Prefs
import com.pocketlink.app.SavedPc

internal object PcIdentityQa {
    fun upgrade(runner: Instrumentation, stage: String) {
        val ctx = runner.targetContext
        check(android.os.Build.MODEL.contains("sdk",true)) { "Emulator only" }
        Prefs.init(ctx)
        val store = ctx.getSharedPreferences("pocketlink",0)
        val pc = SavedPc("192.0.2.13","Upgrade QA","fixture",emptyList(),"c".repeat(64))
        if (stage == "before") {
            check(Prefs.pcs().isEmpty())
            Prefs.savePc(pc)
            Prefs.autoConnect = false
            Prefs.pointerSensitivity = 1.7f
            check(!store.contains("last_pc_id"))
            // The test runner exits the process immediately. Wait for SharedPreferences.apply writes.
            check(store.edit().commit())
            check(Prefs.lastPc()?.key == pc.key)
        } else {
            check(stage == "after")
            check(Prefs.pcs().size == 1) { "Legacy record missing" }
            check(Prefs.lastPc()?.fingerprint == pc.fingerprint) { "Legacy selection missing" }
            check(Prefs.lastPc()?.key == pc.key) { "Legacy key did not decrypt" }
            check(Prefs.pointerSensitivity == 1.7f) { "Sensitivity missing" }
            check(!Prefs.autoConnect) { "Autoconnect flag missing" }
            Prefs.removePc(pc)
            check(store.edit().commit())
        }
        runner.finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "PASS upgrade fixture " + stage + "\n") })
    }

    fun run(runner: Instrumentation) {
        val ctx = runner.targetContext
        Prefs.init(ctx)
        val store = ctx.getSharedPreferences("pocketlink", 0)
        val before = listOf("pcs", "last_pc_id", "last_host").associateWith { store.getString(it,null) }
        val report = mutableListOf<String>()
        val a = SavedPc("192.0.2.1","Test","alpha", emptyList(),"a".repeat(64))
        val b = SavedPc(a.host,a.name,"beta", emptyList(),"b".repeat(64))
        try {
            check(android.os.Build.MODEL.contains("sdk",true)) { "Emulator only" }
            store.edit().remove("pcs").remove("last_pc_id").remove("last_host").apply()
            Prefs.savePc(a)
            store.edit().remove("last_pc_id").apply()
            check(Prefs.lastPc()?.key == a.key)
            report += "PASS legacy pairing selected by unique address"
            Prefs.savePc(b)
            check(Prefs.pcByHost(a.host) == null && Prefs.lastPc()?.key == b.key)
            store.edit().remove("last_pc_id").apply()
            check(Prefs.lastPc() == null)
            report += "PASS identical names and addresses never auto-select an ambiguous legacy PC"
            a.host = "192.0.2.2"
            Prefs.savePc(a)
            check(Prefs.pcs().size == 2 && Prefs.lastPc()?.host == a.host)
            report += "PASS changed address updates exactly one identity"
            Prefs.removePc(b)
            check(Prefs.pcs().single().key == a.key && Prefs.lastPc()?.key == a.key)
            report += "PASS forgetting a namesake preserves selected PC and encrypted key"
            Prefs.savePc(b)
            Prefs.removePc(b)
            check(Prefs.lastPc() == null && Prefs.pcs().single().key == a.key)
            report += "PASS forgetting selected PC does not redirect shares to another device"
        } catch (e: Throwable) {
            report += "FAIL " + e.javaClass.simpleName
        } finally {
            store.edit().apply { before.forEach { (k,v) -> putString(k,v) } }.commit()
        }
        runner.finish(if(report.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Bundle().apply { putString("stream",report.joinToString("\n")+"\n") })
    }
}
