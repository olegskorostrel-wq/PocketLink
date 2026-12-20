package com.pocketlink.app

import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Context
import android.os.ParcelUuid
import java.util.UUID

/** BLE is only for finding opted-in receivers. Authentication remains the receiver's QR + TLS pin. */
internal class NearbyDiscovery(context: Context, private val found: (String,String)->Unit, private val error: (String)->Unit) {
    private val adapter=(context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private val uuid=ParcelUuid(UUID.fromString("be4e7760-b836-4c69-a98b-e874c6cb701e"))
    private var activeScanner: BluetoothLeScanner? = null
    private var activeAdvertiser: BluetoothLeAdvertiser? = null
    private val advertise=object:AdvertiseCallback(){override fun onStartFailure(code:Int){error("Поиск рядом недоступен ($code). Используйте QR")}}
    private val scan=object:ScanCallback(){
        override fun onScanResult(type:Int,result:ScanResult){
            val name=result.scanRecord?.getServiceData(uuid)?.let{String(it,Charsets.UTF_8)}?.filter{it>=' '}?.take(32) ?: "Телефон рядом"
            val address = try { result.device.address } catch (_: SecurityException) {
                error("Нет доступа к Bluetooth. Для подключения отсканируйте QR")
                return
            }
            found(address,name)
        }
        override fun onScanFailed(code:Int){error("Поиск недоступен ($code). Можно подключиться по QR")}
    }
    fun advertise() {try {
        val advertiser=adapter?.bluetoothLeAdvertiser ?: run{error("Bluetooth выключен или реклама BLE не поддерживается. QR работает без неё");return}
        var shortName=android.os.Build.MODEL.take(8).trimEnd { it.isHighSurrogate() }
        while(shortName.toByteArray().size>8) shortName=shortName.dropLast(1).trimEnd { it.isHighSurrogate() }
        advertiser.startAdvertising(AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED).setConnectable(false).setTimeout(0).build(),
            AdvertiseData.Builder().addServiceUuid(uuid).build(),
            AdvertiseData.Builder().addServiceData(uuid,shortName.toByteArray(Charsets.UTF_8)).build(),advertise)
        activeAdvertiser = advertiser
    }catch(_:SecurityException){error("Разрешите Bluetooth для поиска рядом или используйте QR")}
    catch(_:IllegalStateException){error("Bluetooth недоступен. Можно подключиться по QR")}}
    fun scan(){try {
        val scanner=adapter?.bluetoothLeScanner ?: run{error("Включите Bluetooth для поиска рядом или используйте QR");return}
        scanner.startScan(listOf(ScanFilter.Builder().setServiceUuid(uuid).build()),ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),scan)
        activeScanner = scanner
    }catch(_:SecurityException){error("Разрешите поиск устройств Bluetooth или используйте QR")}
    catch(_:IllegalStateException){error("Bluetooth недоступен. Можно подключиться по QR")}}
    fun stop(){
        // A sender only scans and a receiver only advertises. Stop just what
        // this instance started, even if the other permission was never granted.
        val scanner = activeScanner
        val advertiser = activeAdvertiser
        activeScanner = null
        activeAdvertiser = null
        try { scanner?.stopScan(scan) }
        catch (_: SecurityException) { /* revoked after starting */ }
        catch (_: IllegalStateException) { /* Bluetooth switched off */ }
        try { advertiser?.stopAdvertising(advertise) }
        catch (_: SecurityException) { /* revoked after starting */ }
        catch (_: IllegalStateException) { /* Bluetooth switched off */ }
    }
}
