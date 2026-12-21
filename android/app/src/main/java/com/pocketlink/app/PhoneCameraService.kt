package com.pocketlink.app

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.*
import android.media.Image
import android.media.ImageReader
import android.os.*
import java.io.ByteArrayOutputStream

/** Camera frames are sent only after a foreground user action and Android camera permission. */
class PhoneCameraService : Service() {
    private data class Request(val id:String, val connection:PcConnection, val displayOwner:Any?) {
        val pcId = Hub.connectedId
        @Volatile var preview: java.lang.ref.WeakReference<CameraPreview>? = null
        @Volatile var lastFrameMs = 0L
        @Volatile var rate = ""
        var resolution = ""
        var format = ""
        private var from = 0L
        private var frames = 0
        private var bytes = 0L

        // The connection's serial camera writer calls this only after flush.
        // Count JPEG payload, excluding framing and TLS. No timer when idle.
        fun sent(size: Int): Boolean {
            val now = SystemClock.elapsedRealtime()
            val first = lastFrameMs == 0L
            val resumed = now - lastFrameMs >= 1500
            lastFrameMs = now
            if (first || resumed) {
                from = now
                frames = 0
                bytes = 0L
                rate = ""
            } else {
                frames++
                bytes += size
                val elapsed = now - from
                if (elapsed >= 1300) {
                    rate = "%.1f кадр/с   ·   %.2f Мбит/с".format(frames*1000.0/elapsed, bytes*.008/elapsed)
                    frames = 0
                    bytes = 0
                    from = now
                    if (displayOwner == null && preview?.get() != null) Hub.main.post {
                        if (pending === this && Hub.conn === connection) Hub.emit("camera.rate")
                    }
                }
            }
            return first
        }
    }
    internal data class DisplayError(val owner: Any, val text: String)
    companion object {
        @Volatile private var pending:Request? = null
        val active:Boolean get() = pending != null
        internal val starting get() = pending?.lastFrameMs == 0L
        internal val outputFormat get() = pending?.takeIf { it.lastFrameMs > 0L }?.let {
            it.format + if (it.rate.isEmpty()) "" else "\nОтправка · ${it.rate}"
        }
        internal val sendInfo: String get() {
            val ticket = pending ?: return ""
            return when {
                ticket.lastFrameMs == 0L -> "Ожидаем первый кадр…"
                SystemClock.elapsedRealtime() - ticket.lastFrameMs > 2500 -> "Нет новых кадров"
                else -> ticket.resolution + "\n" + ticket.rate.ifEmpty { "Измеряем скорость…" }
            }
        }
        @Volatile var message = ""
            private set
        // Only a diagnostic for the device that started this session. Never
        // persist a request or restart camera access after process death.
        private var interruptedPc: String? = null
        internal val lastInterruption: String?
            get() = message.takeIf { interruptedPc != null && interruptedPc == Hub.connectedId && pending == null }

        private fun publish(value:String) {
            message=value
            Hub.emit("camera.local")
        }

        internal fun belongsTo(owner:Any) = pending?.displayOwner === owner

        private fun lens(manager: CameraManager, id: String) = when (
            manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
        ) {
            CameraCharacteristics.LENS_FACING_FRONT -> "front"
            CameraCharacteristics.LENS_FACING_BACK -> "back"
            CameraCharacteristics.LENS_FACING_EXTERNAL -> "external"
            else -> null
        }

        // Query only when opening the webcam page. Camera hardware features can
        // advertise lenses that are not actually present (including on emulators).
        internal fun availableFacings(ctx: Context): List<String> {
            val manager = ctx.getSystemService(CameraManager::class.java)
            val found = runCatching { manager.cameraIdList.mapNotNull { id ->
                runCatching { lens(manager, id) }.getOrNull()
            } }.getOrNull()
            // Some OEMs hide characteristics until permission has been granted.
            return if (found.isNullOrEmpty()) listOf("front", "back")
            else listOf("front","back","external").filter { it in found }
        }

        // Registration is confined to the main thread. A detached view or a
        // previous lens must never consume frames from a replacement request.
        internal val previewId get() = pending?.takeIf { it.connection === Hub.conn && it.lastFrameMs > 0L }?.id
        internal fun watch(view: CameraPreview, id: String) {
            pending?.takeIf { it.id == id }?.preview = java.lang.ref.WeakReference(view)
        }
        internal fun unwatch(view: CameraPreview) {
            val current = pending ?: return
            if (current.preview?.get() === view) current.preview = null
        }

        fun start(ctx:Context, facing:String, displayOwner:Any? = null):Boolean {
            val stream=Hub.conn ?: return false
            if (Hub.state!=Hub.State.ONLINE || !Hub.can("camera") || !Modules.available(ctx,"camera")) return false
            if (displayOwner != null && (pending != null || facing != "front")) return false
            val ticket=Request(java.util.UUID.randomUUID().toString(),stream,displayOwner)
            val previous=pending
            interruptedPc=null
            pending=ticket
            try {
                ctx.startForegroundService(Intent(ctx,PhoneCameraService::class.java)
                    .putExtra("facing",facing).putExtra("request",ticket.id))
            } catch (_: RuntimeException) {
                pending=previous
                if(previous==null) Hub.send("camera.stop")
                publish("Android запретил запуск камеры. Откройте PocketLink и повторите.")
                return false
            }
            publish("Запускаю камеру…")
            return true
        }

        fun stop(ctx:Context) {
            if(pending==null) return
            pending=null
            publish("Камера остановлена")
            ctx.stopService(Intent(ctx,PhoneCameraService::class.java))
        }
    }
    private var request:Request?=null
    private var worker:HandlerThread?=null
    private var camera:CameraDevice?=null
    private var session:CameraCaptureSession?=null
    private var reader:ImageReader?=null
    private var cadence=CameraCadence()
    // Keep only the CPU awake while actively sending from a hidden activity.
    // The existing frame watchdog renews this bounded lease. No extra timer,
    // screen lock, background start or automatic capture after disconnect.
    private var cpu: PowerManager.WakeLock?=null
    private var leaseAt=0L
    private fun releaseCpu() {
        val lock=cpu ?: return
        cpu=null
        runCatching { if(lock.isHeld) lock.release() }
    }
    private fun syncPower() {
        val current=request
        if(Hub.uiVisible || current==null || current!==pending || current.lastFrameMs==0L ||
            current.connection!==Hub.conn || !Hub.can("camera")) {
            releaseCpu()
            return
        }
        val now=SystemClock.elapsedRealtime()
        if (cpu?.isHeld==true && now-leaseAt<120000L) return
        runCatching {
            val lock=cpu ?: getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketLink:camera")
                .apply { setReferenceCounted(false) }
            lock.acquire(180000L)
            cpu=lock
            leaseAt=now
        }.onFailure { releaseCpu() }
    }
    @Volatile private var generation=0
    private val stalled = object : Runnable {
        override fun run() {
            val current = request ?: return
            if (current !== pending) return
            val last = current.lastFrameMs
            val elapsed = SystemClock.elapsedRealtime() - last
            if (last == 0L || elapsed >= 8000) {
                fail("Нет кадров с камеры. Проверьте доступ к ней в Android и повторите запуск.")
            } else {
                syncPower()
                Hub.main.postDelayed(this, 8000 - elapsed)
            }
        }
    }
    private val observer=object:Hub.Observer { override fun onHub(ev:String,data:Any?) {
        val current=request ?: return
        if(current!==pending)return
        when {
            Hub.state!=Hub.State.ONLINE || Hub.conn !== current.connection -> finish("Связь с ПК прервалась. Камера остановлена.")
            ev=="camera.visibility" -> syncPower()
            ev=="config" && (!Hub.can("camera") || !Modules.available(this@PhoneCameraService,"camera")) ->
                finish(getString(R.string.camera_denied_pc))
            ev=="json" && data is org.json.JSONObject && data.optString("t")=="webcam.state" &&
                !data.optBoolean("ready") && data.optString("requestId").isEmpty() ->
                finish(data.optString("message","Камера остановлена с ПК"))
        }
    } }
    override fun onBind(intent:Intent?) = null
    override fun onCreate() { super.onCreate(); Hub.observe(observer) }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent?.action=="stop") {
            if(request!=null && request?.connection===Hub.conn) Hub.send("camera.stop")
            finish("Камера остановлена", intentional=true)
            return START_NOT_STICKY
        }
        val ticket=pending
        if(ticket==null || intent==null || intent.getStringExtra("request")!=ticket.id) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        request=ticket
        val stream=ticket.connection
        if(stream !== Hub.conn || Hub.state!=Hub.State.ONLINE || !Hub.can("camera") || !Modules.available(this,"camera") ||
            checkSelfPermission(Manifest.permission.CAMERA)!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            finish("Проверьте подключение и доступ к камере")
            return START_NOT_STICKY
        }
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("camera","Камера PocketLink",NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(this,3,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val stop=PendingIntent.getService(this,4,Intent(this,PhoneCameraService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE)
        val notice=Notification.Builder(this,"camera")
            .setSmallIcon(Notifier.smallIcon(this)).setLargeIcon(Notifier.brandIcon(this))
            .setContentTitle("Камера передаётся на ПК")
            .setContentText("Передача продолжается и при свёрнутом PocketLink")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(0,"Остановить",stop).build())
            .setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_SERVICE)
            .apply { if (Build.VERSION.SDK_INT>=31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
        try { if(Build.VERSION.SDK_INT>=30) startForeground(3,notice,ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) else startForeground(3,notice) }
        catch(error:Exception){ fail("Android запретил запуск камеры. Откройте PocketLink на телефоне и нажмите запуск ещё раз.");return START_NOT_STICKY }
        closeCamera();cadence=CameraCadence();val current=++generation
        worker=HandlerThread("PocketLink-camera").apply { start() }; val handler=Handler(worker!!.looper)
        val cameras=getSystemService(CameraManager::class.java)
        try {
            val wanted=intent.getStringExtra("facing") ?: "back"
            // A selected lens can disappear between approval and opening. Never
            // substitute another lens, even when starting outside the display.
            val id=cameras.cameraIdList.firstOrNull { runCatching { lens(cameras,it) }.getOrNull()==wanted }
            if (id == null) {
                fail(if (ticket.displayOwner != null)
                    "Фронтальная камера недоступна. Второй экран продолжает работать."
                else "Выбранная камера недоступна. Откройте веб-камеру заново и проверьте выбор объектива.")
                return START_NOT_STICKY
            }
            val characteristics=cameras.getCameraCharacteristics(id)
            val preset=when(Prefs.cameraQuality){"economy"->intArrayOf(640,480,10,65);"quality"->intArrayOf(1920,1080,30,85);else->intArrayOf(1280,720,30,80)}
            var nextAllowedNs = 0L
            val net=InternetPolicy.current
            if (stream.viaRelay) {
                val max=when(net.width){960->640;1600->1280;else->1920}
                preset[0]=minOf(max,preset[0]); preset[1]=minOf(if(max==640)480 else max*9/16,preset[1])
                preset[2]=minOf(net.fps,preset[2]); preset[3]=minOf(net.quality,preset[3])
            }
            val sizes=characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888)?.filter { it.width<=preset[0] && it.height<=preset[1] } ?: emptyList()
            val size=sizes.minByOrNull { kotlin.math.abs(it.width*it.height-preset[0]*preset[1]) } ?: android.util.Size(640,480)
            val orientation=characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            val front=characteristics.get(CameraCharacteristics.LENS_FACING)==CameraCharacteristics.LENS_FACING_FRONT
            // The camera callback is serialized on its own HandlerThread.
            // Reuse the large YUV and JPEG workspaces while the monitor decodes.
            // The async sender always receives an independent JPEG copy.
            val bytes = ByteArray(size.width * size.height * 3 / 2)
            val bounds = Rect(0,0,size.width,size.height)
            val yuv = YuvImage(bytes,ImageFormat.NV21,size.width,size.height,null)
            val output = ByteArrayOutputStream(64 * 1024)
            val display = getSystemService(android.view.WindowManager::class.java).defaultDisplay
            ticket.resolution = "${size.width} × ${size.height}"
            ticket.format = "${ticket.resolution} · до ${preset[2]} кадров/с"
            val label = "Камера включена · ${ticket.format}"
            val onSent: (Int) -> Unit = { sizeBytes ->
                if (pending === ticket && ticket.sent(sizeBytes)) Hub.main.post {
                    if (current == generation && pending === ticket && Hub.conn === stream) {
                        syncPower()
                        publish(label)
                        Hub.send("camera.state","running" to true,"message" to label)
                    }
                }
            }
            Hub.main.postDelayed(stalled, 8000)
            reader=ImageReader.newInstance(size.width,size.height,ImageFormat.YUV_420_888,2).apply { setOnImageAvailableListener({ source ->
                val image=runCatching { source.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                image.use {
                    val now=SystemClock.elapsedRealtimeNanos()
                    if(current!=generation || pending!==ticket || !Hub.can("camera") || Hub.state!=Hub.State.ONLINE || Hub.conn !== stream || stream.cameraBusy || now<nextAllowedNs || !cadence.allow(now,preset[2]))return@use
                    runCatching {
                        if (image.width != size.width || image.height != size.height) return@use
                        nv21(image,bytes)
                        var compression=preset[3]
                        do {
                            output.reset()
                            if (!yuv.compressToJpeg(bounds,compression,output)) return@use
                            compression-=15
                        } while(output.size()>850000 && compression>=40)
                        if (output.size() !in 4..900000) return@use
                        val rotation = display.rotation * 90
                        val upright=if(front)(orientation+rotation)%360 else (orientation-rotation+360)%360
                        if (stream.viaRelay) nextAllowedNs = now + InternetPolicy.intervalNs(output.size(),net.cameraKiB)
                        if (Hub.conn === stream && current == generation && pending===ticket && Hub.can("camera")) {
                            val jpeg = output.toByteArray()
                            val preview = ticket.preview?.get()
                            if (preview == null) stream.sendCamera(jpeg,upright,front,onSent)
                            else stream.sendCamera(jpeg,upright,front) { count ->
                                onSent(count)
                                if (pending === ticket && ticket.preview?.get() === preview)
                                    preview.offer(ticket.id, jpeg, upright, front, maxOf(size.width, size.height))
                            }
                        }
                    }
                }
            },handler) }
            cameras.openCamera(id,object:CameraDevice.StateCallback(){
                override fun onOpened(device:CameraDevice){
                    if(current!=generation || pending!==ticket || Hub.conn!==stream){device.close();return};camera=device
                    try {
                    device.createCaptureSession(listOf(reader!!.surface),object:CameraCaptureSession.StateCallback(){
                        override fun onConfigured(value:CameraCaptureSession){ if(current!=generation || pending!==ticket || Hub.conn!==stream){value.close();return};session=value
                            try{val capture=device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply{
                                addTarget(reader!!.surface)
                                val focus = CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                                if (characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.contains(focus) == true)
                                    set(CaptureRequest.CONTROL_AF_MODE,focus)
                                val ranges=characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.filter{it.upper>=preset[2]}
                                ranges?.minByOrNull{it.upper-preset[2]+kotlin.math.abs(it.lower-preset[2])}?.let{set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,it)}
                            };
                                value.setRepeatingRequest(capture.build(),null,handler)
                            }
                            catch(error:Exception){fail("Не удалось запустить передачу камеры: "+error.javaClass.simpleName)}
                        }
                        override fun onConfigureFailed(value:CameraCaptureSession){ if(current==generation && pending===ticket)fail("Камера не поддерживает выбранный режим. Попробуйте другую камеру.") }
                    },Hub.main)
                    } catch(_: Exception) { fail("Не удалось открыть выбранную камеру. Попробуйте другую камеру или меньшее разрешение.") }
                }
                override fun onDisconnected(device:CameraDevice){device.close();if(current==generation && pending===ticket)fail("Android отключил камеру. Проверьте, не занята ли она другим приложением, и разрешите PocketLink работу в фоне.")}
                override fun onError(device:CameraDevice,error:Int){device.close();if(current==generation && pending===ticket)fail(if(error==ERROR_CAMERA_IN_USE || error==ERROR_MAX_CAMERAS_IN_USE)"Камера занята другим приложением. Закройте его и повторите." else "Android сообщил об ошибке камеры: $error")}
            },Hub.main)
        } catch(error:Exception){ fail("Не удалось открыть камеру: "+(error.message ?: error.javaClass.simpleName)) }
        return START_NOT_STICKY
    }
    private fun finish(reason:String, intentional:Boolean=false) {
        releaseCpu()
        if(request!=null && request===pending) {
            if (!Hub.uiVisible && request?.displayOwner==null && !intentional)
                interruptedPc=request?.pcId
            pending=null
            publish(reason)
            if (request?.connection===Hub.conn && Hub.state==Hub.State.ONLINE) Hub.send("camera.state","running" to false,"message" to reason)
        }
        stopSelf()
    }
    private fun fail(message:String) {
        val current = request
        if (current != null && current === pending) {
            val owner = current.displayOwner
            if (owner == null) Hub.toast(message)
            else {
                if (Hub.conn === current.connection && Hub.state == Hub.State.ONLINE && Hub.can("camera"))
                    Hub.send("camera.stop", "requestId" to current.id)
                Hub.emit("camera.display.error", DisplayError(owner, message))
            }
        }
        finish(message)
    }
    private fun closeCamera(){
        releaseCpu()
        Hub.main.removeCallbacks(stalled)
        generation++
        val oldReader = reader
        val oldWorker = worker
        session?.let { runCatching { it.close() } }
        camera?.let { runCatching { it.close() } }
        session=null;camera=null;reader=null;worker=null
        // Reader.close invalidates the planes of acquired images. Finish any
        // copy on the camera thread before releasing its buffers.
        if (oldReader != null) {
            oldReader.setOnImageAvailableListener(null, null)
            val release = Runnable { oldReader.close() }
            if (oldWorker?.looper?.let { Handler(it).post(release) } != true) release.run()
        }
        oldWorker?.quitSafely()
    }
    override fun onDestroy(){
        closeCamera()
        Hub.unobserve(observer)
        if(request!=null && request===pending) {
            pending=null
            publish("Камера остановлена")
            if(request?.connection===Hub.conn && Hub.state==Hub.State.ONLINE) Hub.send("camera.state","running" to false,"message" to message)
        }
        super.onDestroy()
    }
    private fun nv21(image:Image, result:ByteArray) {
        val w=image.width;val h=image.height
        val y=image.planes[0];val yBuffer=y.buffer.duplicate();val origin=yBuffer.position()
        for(row in 0 until h){ if(y.pixelStride==1){yBuffer.position(origin+row*y.rowStride);yBuffer.get(result,row*w,w)}else for(col in 0 until w)result[row*w+col]=yBuffer.get(origin+row*y.rowStride+col*y.pixelStride) }
        val u=image.planes[1];val v=image.planes[2]
        CameraChroma.copy(w,h,u.buffer,u.rowStride,u.pixelStride,v.buffer,v.rowStride,v.pixelStride,result)
    }
}
