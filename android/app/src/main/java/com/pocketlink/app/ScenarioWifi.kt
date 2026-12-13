package com.pocketlink.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager

/** Reads only the current connection for an opted-in rule, without scans or background location requests. */
internal object ScenarioWifi {
    fun allowed(c:Context)=c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED

    fun decode(raw:String?):String? {
        if(raw==null || raw.length<2 || !raw.startsWith('"') || !raw.endsWith('"'))return null
        return raw.substring(1,raw.lastIndex).takeIf(ScenarioRules::validSsid)
    }

    @Suppress("DEPRECATION")
    fun currentName(c:Context):String? {
        if(!allowed(c))return null
        return runCatching { decode(c.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid) }.getOrNull()
    }
}
