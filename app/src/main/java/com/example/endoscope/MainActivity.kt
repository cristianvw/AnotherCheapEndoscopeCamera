package com.example.endoscope

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.LayoutInflater
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.example.endoscope.databinding.ActivityMainBinding
import com.jiangdg.ausbc.MultiCameraClient
import com.jiangdg.ausbc.base.BaseActivity
import com.jiangdg.ausbc.callback.ICameraStateCallBack
import com.jiangdg.ausbc.callback.ICaptureCallBack
import com.jiangdg.ausbc.callback.IDeviceConnectCallBack
import com.jiangdg.ausbc.camera.CameraUVC
import com.jiangdg.ausbc.camera.bean.CameraRequest
import com.jiangdg.ausbc.render.env.RotateType
import com.jiangdg.ausbc.utils.Logger
import com.jiangdg.ausbc.utils.SettableFuture
import com.jiangdg.ausbc.widget.IAspectRatio
import com.jiangdg.usb.USBMonitor
import com.herohan.uvcapp.CameraHelper
import com.herohan.uvcapp.ICameraHelper
import com.herohan.uvcapp.IImageCapture
import com.herohan.uvcapp.VideoCapture
import com.serenegiant.usb.Size
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : BaseActivity(), ICameraStateCallBack {

    private lateinit var binding: ActivityMainBinding
    private var mCameraView: IAspectRatio? = null
    private var mCameraClient: MultiCameraClient? = null
    private val mCameraMap = hashMapOf<Int, MultiCameraClient.ICamera>()
    private var mCurrentCamera: SettableFuture<MultiCameraClient.ICamera>? = null
    private val mRequestPermission = AtomicBoolean(false)

    private var mUvcCameraHelper: ICameraHelper? = null
    private var mUvcCameraOpened = false
    private var mUvcSurfaceReady = false
    private var mIsRecording = false
    private var mRotationDegrees = 0
    private var mIsFullscreen = false
    private var mIsFlashOn = false
    private var mForceLandscape = false
    private var mRecordingStartMs = 0L
    private var mCancelRecording = false
    private var mCurrentRecordingFile: java.io.File? = null
    private val mTimerHandler = Handler(Looper.getMainLooper())
    private val mTimerRunnable = object : Runnable {
        override fun run() {
            if (!mIsRecording) return
            val elapsed = (System.currentTimeMillis() - mRecordingStartMs) / 1000
            val mm = elapsed / 60
            val ss = elapsed % 60
            binding.recordingTimer.text = String.format("%02d:%02d", mm, ss)
            mTimerHandler.postDelayed(this, 1000)
        }
    }

    private val actionUsbPermission = "com.example.endoscope.USB_PERMISSION"
    private var pendingUsbDevice: UsbDevice? = null
    private var usbReceiverRegistered = false
    private var cameraPermissionGranted = false

    private enum class Backend { LIBAUSBC, UVCANDROID }

    private data class CameraConfig(
        val backend: Backend,
        val width: Int,
        val height: Int,
        val format: CameraRequest.PreviewFormat = CameraRequest.PreviewFormat.FORMAT_MJPEG,
        val renderMode: CameraRequest.RenderMode = CameraRequest.RenderMode.OPENGL
    ) {
        val label: String
            get() {
                val be = when (backend) {
                    Backend.LIBAUSBC -> "AUSBC"
                    Backend.UVCANDROID -> "UVCAndroid"
                }
                val fmt = when (format) {
                    CameraRequest.PreviewFormat.FORMAT_MJPEG -> "MJPEG"
                    CameraRequest.PreviewFormat.FORMAT_YUYV -> "YUYV"
                }
                val rm = when (renderMode) {
                    CameraRequest.RenderMode.OPENGL -> "OPENGL"
                    CameraRequest.RenderMode.NORMAL -> "NORMAL"
                }
                return if (backend == Backend.UVCANDROID) {
                    "$be | ${width}x${height}"
                } else {
                    "$be | ${width}x${height} | $fmt | $rm"
                }
            }
    }

    private val cameraConfigs: List<CameraConfig> = buildList {
        val sizes = listOf(640 to 480, 352 to 288, 320 to 240, 176 to 144, 160 to 120)
        for ((w, h) in sizes) {
            add(CameraConfig(Backend.UVCANDROID, w, h))
        }
    }

    private var currentConfigIndex = 0 // UVCAndroid | 640x480
    private val currentConfig: CameraConfig get() = cameraConfigs[currentConfigIndex]

    private lateinit var cameraPermissionLauncher: androidx.activity.result.ActivityResultLauncher<String>

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != actionUsbPermission) return
            val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val target = device ?: pendingUsbDevice
            if (granted && target != null) {
                setStatus("Permiso USB concedido, abriendo cÃ¡mara...")
                handleGrantedDevice(target)
            } else {
                mRequestPermission.set(false)
                setStatus("Permiso USB denegado. DesconectÃ¡ y volvÃ© a conectar el endoscopio.")
            }
        }
    }

    override fun getRootView(layoutInflater: LayoutInflater): View {
        binding = ActivityMainBinding.inflate(layoutInflater)
        return binding.root
    }

    private val prefs by lazy { getSharedPreferences("endoscope_prefs", MODE_PRIVATE) }

    private fun loadPrefs() {
        mForceLandscape = prefs.getBoolean("force_landscape", false)
        requestedOrientation = if (mForceLandscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        binding.btnLandscape.setColorFilter(if (mForceLandscape) 0xFFFFFF00.toInt() else 0xFFFFFFFF.toInt())
        val savedIndex = prefs.getInt("config_index", 0)
        if (savedIndex in cameraConfigs.indices) currentConfigIndex = savedIndex
    }

    private fun savePrefs() {
        prefs.edit().putBoolean("force_landscape", mForceLandscape).putInt("config_index", currentConfigIndex).apply()
    }

    override fun initView() {
        val appLocales = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales()
        if (appLocales.isEmpty) {
            androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                androidx.core.os.LocaleListCompat.forLanguageTags("en")
            )
            return
        }
        binding.btnCapture.setOnClickListener { capturePhoto() }
        binding.btnRecord.setOnClickListener { toggleRecord() }
        binding.btnRotate.setOnClickListener { rotateCamera() }
        binding.btnFullscreen.setOnClickListener { toggleFullscreen() }
        binding.btnFlash.setOnClickListener { toggleFlash() }
        binding.btnLandscape.setOnClickListener { toggleLandscape() }
        binding.btnSettings.setOnClickListener { showSettingsDialog() }
        binding.btnCancelRecord.setOnClickListener { cancelRecord() }
        binding.cameraViewContainer.setOnClickListener { if (mIsFullscreen) toggleFullscreen() }
        cameraPermissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            cameraPermissionGranted = granted
            if (granted) {
                setStatus(getString(R.string.status_waiting))
                initUvcHelper()
            } else {
                setStatus("Se necesita permiso de camara para usar el endoscopio USB.")
            }
        }
        setupUvcSurface()
        updateBackendUi()
        setStatus(getString(R.string.status_waiting))
        ensureCameraPermission()
    }

    private fun ensureCameraPermission() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        cameraPermissionGranted = granted
        if (granted) {
            initUvcHelper()
        } else {
            setStatus("Se necesita permiso de camara para usar el endoscopio USB.")
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }
    override fun clear() {
        unregisterUsbReceiver()
        unRegisterMultiCamera()
        clearUvcHelper()
    }

    override fun onStart() {
        super.onStart()
        if (currentConfig.backend == Backend.UVCANDROID) {
            initUvcHelper()
        }
    }

    override fun onStop() {
        super.onStop()
        clearUvcHelper()
    }

    private fun registerMultiCamera() {
        if (!cameraPermissionGranted) {
            Logger.i(TAG, "registerMultiCamera: camera permission not granted yet")
            return
        }
        if (mCameraClient != null) return
        mCameraClient = MultiCameraClient(this, object : IDeviceConnectCallBack {
            override fun onAttachDev(device: UsbDevice?) {
                Logger.i(TAG, "onAttachDev: ${device?.deviceName} vid=${device?.vendorId} pid=${device?.productId}")
                device ?: return
                if (mCameraMap.containsKey(device.deviceId)) {
                    Logger.i(TAG, "onAttachDev: already in map")
                    return
                }
                try {
                    generateCamera(this@MainActivity, device).apply {
                        mCameraMap[device.deviceId] = this
                    }
                    Logger.i(TAG, "onAttachDev: camera generated, requesting permission")
                } catch (e: Exception) {
                    Logger.e(TAG, "onAttachDev: generateCamera failed: ${e.message}")
                    return
                }
                if (mRequestPermission.get()) {
                    Logger.i(TAG, "onAttachDev: request already pending")
                    return
                }
                requestUsbPermission(device)
            }

            override fun onDetachDec(device: UsbDevice?) {
                mCameraMap.remove(device?.deviceId)?.apply { setUsbControlBlock(null) }
                mRequestPermission.set(false)
                try { mCurrentCamera?.cancel(true); mCurrentCamera = null } catch (_: Exception) {}
            }

            override fun onConnectDev(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?) {
                device ?: return
                ctrlBlock ?: return
                mCameraMap[device.deviceId]?.apply { setUsbControlBlock(ctrlBlock) }?.also { camera ->
                    try { mCurrentCamera?.cancel(true); mCurrentCamera = null } catch (_: Exception) {}
                    mCurrentCamera = SettableFuture()
                    mCurrentCamera?.set(camera)
                    openCamera(mCameraView)
                    Logger.i(TAG, "camera connection. pid: ${device.productId}, vid: ${device.vendorId}")
                }
            }

            override fun onDisConnectDec(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?) {
                closeCamera()
                mRequestPermission.set(false)
            }

            override fun onCancelDev(device: UsbDevice?) {
                mRequestPermission.set(false)
                try { mCurrentCamera?.cancel(true); mCurrentCamera = null } catch (_: Exception) {}
            }
        })
        mCameraClient?.register()
    }

    private fun unRegisterMultiCamera() {
        mCameraMap.values.forEach { it.closeCamera() }
        mCameraMap.clear()
        mCameraClient?.unRegister()
        mCameraClient?.destroy()
        mCameraClient = null
    }

    private fun handleTextureView(textureView: TextureView) {
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
                if (cameraPermissionGranted && currentConfig.backend == Backend.LIBAUSBC) registerMultiCamera()
            }
            override fun onSurfaceTextureSizeChanged(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
                surfaceSizeChanged(width, height)
            }
            override fun onSurfaceTextureDestroyed(surface: android.graphics.SurfaceTexture): Boolean {
                unRegisterMultiCamera()
                return false
            }
            override fun onSurfaceTextureUpdated(surface: android.graphics.SurfaceTexture) {}
        }
    }

    private fun handleSurfaceView(surfaceView: SurfaceView) {
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (cameraPermissionGranted && currentConfig.backend == Backend.LIBAUSBC) registerMultiCamera()
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surfaceSizeChanged(width, height)
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) { unRegisterMultiCamera() }
        })
    }

    private fun requestUsbPermission(device: UsbDevice) {
        Logger.i(TAG, "requestUsbPermission: ${device.deviceName}")
        pendingUsbDevice = device
        val usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        val hasPerm = usbManager.hasPermission(device)
        Logger.i(TAG, "requestUsbPermission: hasPermission=$hasPerm")

        if (hasPerm) {
            setStatus("Permiso USB ya concedido, abriendo cÃ¡mara...")
            handleGrantedDevice(device)
            return
        }

        // Some devices report hasPermission=false but permission is already granted at system level.
        // Try opening directly before falling back to the permission dialog.
        setStatus("Verificando permiso USB...")
        if (tryOpenDirect(device)) {
            Logger.i(TAG, "requestUsbPermission: opened directly despite hasPermission=false")
            return
        }

        mRequestPermission.set(true)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        val intent = Intent(actionUsbPermission).setPackage(packageName)
        val pi = PendingIntent.getBroadcast(this, device.deviceId, intent, flags)
        setStatus("Solicitando permiso USB...")
        usbManager.requestPermission(device, pi)
        Logger.i(TAG, "requestUsbPermission: request sent")
    }

    private fun tryOpenDirect(device: UsbDevice): Boolean {
        return try {
            val client = mCameraClient ?: return false
            val camera = mCameraMap[device.deviceId] ?: return false
            val ctrlBlock = openCtrlBlock(client, device) ?: createCtrlBlockByReflection(client, device) ?: return false
            camera.setUsbControlBlock(ctrlBlock)
            try { mCurrentCamera?.cancel(true); mCurrentCamera = null } catch (_: Exception) {}
            mCurrentCamera = SettableFuture()
            mCurrentCamera?.set(camera)
            openCamera(mCameraView)
            mRequestPermission.set(false)
            setStatus("Abriendo cÃ¡mara...")
            true
        } catch (e: Exception) {
            Logger.e(TAG, "tryOpenDirect failed: ${e.message}")
            false
        }
    }

    private fun createCtrlBlockByReflection(client: MultiCameraClient, device: UsbDevice): USBMonitor.UsbControlBlock? {
        return try {
            val monitorField = MultiCameraClient::class.java.getDeclaredField("mUsbMonitor").apply { isAccessible = true }
            val monitor = monitorField.get(client) as? USBMonitor ?: return null
            val ctor = USBMonitor.UsbControlBlock::class.java.getDeclaredConstructor(USBMonitor::class.java, UsbDevice::class.java)
            ctor.isAccessible = true
            ctor.newInstance(monitor, device) as? USBMonitor.UsbControlBlock
        } catch (e: Exception) {
            Logger.e(TAG, "createCtrlBlockByReflection failed: ${e.message}")
            null
        }
    }

    private fun handleGrantedDevice(device: UsbDevice) {
        try {
            val client = mCameraClient ?: return
            val camera = mCameraMap[device.deviceId] ?: return
            val ctrlBlock = openCtrlBlock(client, device)
            if (ctrlBlock == null) {
                // If we can't get control block via monitor, try through normal client flow
                mRequestPermission.set(true)
                client.requestPermission(device)
                return
            }
            camera.setUsbControlBlock(ctrlBlock)
            try { mCurrentCamera?.cancel(true); mCurrentCamera = null } catch (_: Exception) {}
            mCurrentCamera = SettableFuture()
            mCurrentCamera?.set(camera)
            openCamera(mCameraView)
            mRequestPermission.set(false)
        } catch (e: Exception) {
            e.printStackTrace()
            setStatus("Error abriendo cÃ¡mara: ${e.message}")
        }
    }

    private fun openCtrlBlock(client: MultiCameraClient, device: UsbDevice): USBMonitor.UsbControlBlock? {
        return try {
            val field = MultiCameraClient::class.java.getDeclaredField("mUsbMonitor").apply { isAccessible = true }
            val monitor = field.get(client) as? USBMonitor ?: return null
            monitor.openDevice(device)
        } catch (e: Exception) {
            Logger.e(TAG, "openCtrlBlock failed: ${e.message}")
            null
        }
    }

    private fun generateCamera(ctx: Context, device: UsbDevice): MultiCameraClient.ICamera {
        return CameraUVC(ctx, device)
    }

    private fun getCurrentCamera(): MultiCameraClient.ICamera? {
        return try { mCurrentCamera?.get(2, TimeUnit.SECONDS) } catch (_: Exception) { null }
    }

    private fun openCamera(st: IAspectRatio? = null) {
        when (st) {
            is TextureView, is SurfaceView -> st
            else -> null
        }.apply {
            getCurrentCamera()?.openCamera(this, getCameraRequest())
            getCurrentCamera()?.setCameraStateCallBack(this@MainActivity)
        }
    }

    private fun closeCamera() {
        getCurrentCamera()?.closeCamera()
    }

    private fun surfaceSizeChanged(surfaceWidth: Int, surfaceHeight: Int) {
        getCurrentCamera()?.setRenderSize(surfaceWidth, surfaceHeight)
    }

    private fun getViewLayoutParams(viewGroup: ViewGroup): ViewGroup.LayoutParams {
        return when (viewGroup) {
            is FrameLayout -> FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
            is LinearLayout -> LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            ).apply { gravity = Gravity.CENTER }
            is RelativeLayout -> RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.MATCH_PARENT
            ).apply {
                addRule(RelativeLayout.CENTER_HORIZONTAL, RelativeLayout.TRUE)
                addRule(RelativeLayout.CENTER_VERTICAL, RelativeLayout.TRUE)
            }
            else -> throw IllegalArgumentException("Unsupported container view")
        }
    }

    private fun getCameraRequest(): CameraRequest {
        val cfg = currentConfig
        return CameraRequest.Builder()
            .setPreviewWidth(cfg.width)
            .setPreviewHeight(cfg.height)
            .setRenderMode(cfg.renderMode)
            .setDefaultRotateType(RotateType.ANGLE_0)
            .setAudioSource(CameraRequest.AudioSource.NONE)
            .setPreviewFormat(cfg.format)
            .setAspectRatioShow(true)
            .setCaptureRawImage(false)
            .setRawPreviewData(false)
            .create()
    }

    override fun onCameraState(
        self: MultiCameraClient.ICamera,
        code: ICameraStateCallBack.State,
        msg: String?
    ) {
        when (code) {
            ICameraStateCallBack.State.OPENED -> {
                setStatus("${getString(R.string.status_opened)} [${currentConfig.label}]")
                binding.btnCapture.isEnabled = true
            }
            ICameraStateCallBack.State.CLOSED -> {
                setStatus(getString(R.string.status_closed))
                binding.btnCapture.isEnabled = false
            }
            ICameraStateCallBack.State.ERROR -> {
                setStatus(getString(R.string.status_error, msg ?: "desconocido"))
                binding.btnCapture.isEnabled = false
            }
        }
    }

    private fun setupUvcSurface() {
        binding.cameraViewUvc.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                mUvcSurfaceReady = true
                if (mUvcCameraOpened) {
                    mUvcCameraHelper?.addSurface(holder.surface, false)
                }
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                mUvcSurfaceReady = false
                mUvcCameraHelper?.removeSurface(holder.surface)
            }
        })
    }

    private fun initUvcHelper() {
        if (mUvcCameraHelper != null) return
        mUvcCameraHelper = CameraHelper().apply {
            setStateCallback(mUvcStateCallback)
        }
        binding.root.postDelayed({
            val helper = mUvcCameraHelper ?: return@postDelayed
            val list = helper.deviceList
            if (!list.isNullOrEmpty() && currentConfig.backend == Backend.UVCANDROID) {
                helper.selectDevice(list[0])
            }
        }, 500)
    }

    private fun clearUvcHelper() {
        mUvcCameraOpened = false
        mUvcCameraHelper?.release()
        mUvcCameraHelper = null
    }

    private val mUvcStateCallback = object : ICameraHelper.StateCallback {
        override fun onAttach(device: android.hardware.usb.UsbDevice) {
            if (currentConfig.backend != Backend.UVCANDROID) return
            setStatus("UVCAndroid: dispositivo detectado, abriendo...")
            mUvcCameraHelper?.selectDevice(device)
        }

        override fun onDeviceOpen(device: android.hardware.usb.UsbDevice, isFirstOpen: Boolean) {
            if (currentConfig.backend != Backend.UVCANDROID) return
            mUvcCameraHelper?.openCamera()
        }

        override fun onCameraOpen(device: android.hardware.usb.UsbDevice) {
            if (currentConfig.backend != Backend.UVCANDROID) return
            val helper = mUvcCameraHelper ?: return
            helper.startPreview()

            val target = currentConfig
            val sizes = helper.supportedSizeList
            val match = sizes?.firstOrNull { it.width == target.width && it.height == target.height }
                ?: sizes?.firstOrNull()
            if (match != null) {
                if (match.width != helper.previewSize?.width || match.height != helper.previewSize?.height) {
                    helper.stopPreview()
                    helper.previewSize = match
                    helper.startPreview()
                }
            }

            if (mUvcSurfaceReady) {
                helper.addSurface(binding.cameraViewUvc.holder.surface, false)
            }
            mUvcCameraOpened = true
            mUvcCameraOpened = true
            binding.btnCapture.isEnabled = true
            binding.btnRecord.isEnabled = true
            val actual = helper.previewSize
            val label = if (actual != null) "${actual.width}x${actual.height}" else "${target.width}x${target.height}"
            setStatus("${getString(R.string.status_opened)} [UVCAndroid | $label]")
        }

        override fun onCameraClose(device: android.hardware.usb.UsbDevice) {
            if (mIsRecording) { try { mUvcCameraHelper?.stopRecording() } catch (_: Exception) {} ; mIsRecording = false }
            mUvcCameraOpened = false
            binding.btnCapture.isEnabled = false
            binding.btnRecord.isEnabled = false
            binding.btnRecord.setImageResource(R.drawable.ic_record_circle)
            binding.recordingTimer.visibility = View.GONE
            binding.btnCancelRecord.visibility = View.GONE
            mTimerHandler.removeCallbacks(mTimerRunnable)
            if (mUvcSurfaceReady) {
                mUvcCameraHelper?.removeSurface(binding.cameraViewUvc.holder.surface)
            }
        }

        override fun onDeviceClose(device: android.hardware.usb.UsbDevice) {
            setStatus(getString(R.string.status_closed))
        }

        override fun onDetach(device: android.hardware.usb.UsbDevice) {
            if (mIsRecording) { try { mUvcCameraHelper?.stopRecording() } catch (_: Exception) {} ; mIsRecording = false }
            mUvcCameraOpened = false
            binding.btnCapture.isEnabled = false
            binding.btnRecord.isEnabled = false
            binding.btnRecord.setImageResource(R.drawable.ic_record_circle)
            binding.recordingTimer.visibility = View.GONE
            binding.btnCancelRecord.visibility = View.GONE
            mTimerHandler.removeCallbacks(mTimerRunnable)
            setStatus(getString(R.string.status_closed))
        }

        override fun onCancel(device: android.hardware.usb.UsbDevice) {
            setStatus("Permiso USB cancelado (UVCAndroid).")
        }
    }

    private fun updateBackendUi() {
        val isUvc = currentConfig.backend == Backend.UVCANDROID
        binding.cameraView.visibility = if (isUvc) View.GONE else View.VISIBLE
        binding.cameraViewUvc.visibility = if (isUvc) View.VISIBLE else View.GONE
    }

    private fun switchBackendIfNeeded(previous: Backend, next: Backend) {
        if (previous == next) return
        if (next == Backend.UVCANDROID) {
            unRegisterMultiCamera()
            updateBackendUi()
            initUvcHelper()
        } else {
            clearUvcHelper()
            updateBackendUi()
            if (cameraPermissionGranted && mCameraClient == null) {
                registerMultiCamera()
            }
        }
    }

    private fun showSettingsDialog() {
        val labels = cameraConfigs.mapIndexed { index, cfg -> "${index + 1}/${cameraConfigs.size} - ${cfg.label}" }.toTypedArray()
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }

        val langLabel = android.widget.TextView(this).apply { text = getString(R.string.language) }
        val langOptions = arrayOf(getString(R.string.lang_english), getString(R.string.lang_spanish))
        val langSpinner = android.widget.Spinner(this)
        val langAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, langOptions).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        langSpinner.adapter = langAdapter
        val currentLangTag = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales().toLanguageTags()
        langSpinner.setSelection(if (currentLangTag.startsWith("es")) 1 else 0, false)
        container.addView(langLabel)
        container.addView(langSpinner)


        val uvcControl = (mUvcCameraHelper as? com.herohan.uvcapp.CameraHelper)?.uvcControl
        fun addSlider(label: String, enabled: Boolean, limit: IntArray?, current: Int, onSet: (Int) -> Unit) {
            val lbl = android.widget.TextView(this).apply { text = if (enabled && limit != null) label else getString(R.string.not_available, label) }
            val seek = android.widget.SeekBar(this)
            if (enabled && limit != null && limit.size >= 2) {
                val minVal = limit[0]; val maxVal = limit[1]
                seek.max = (maxVal - minVal).coerceAtLeast(1)
                seek.progress = (current - minVal).coerceIn(0, maxVal - minVal)
                seek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: android.widget.SeekBar?, p: Int, fromUser: Boolean) { if (fromUser) try { onSet(p + minVal) } catch (_: Exception) {} }
                    override fun onStartTrackingTouch(s: android.widget.SeekBar?) {}
                    override fun onStopTrackingTouch(s: android.widget.SeekBar?) {}
                })
            } else { seek.isEnabled = false }
            container.addView(lbl); container.addView(seek)
        }
        fun addCheck(label: String, enabled: Boolean, checked: Boolean, onSet: (Boolean) -> Unit) {
            val cb = android.widget.CheckBox(this).apply { text = label; isEnabled = enabled; isChecked = enabled && checked }
            cb.setOnCheckedChangeListener { _, isChecked -> if (cb.isEnabled) try { onSet(isChecked) } catch (_: Exception) {} }
            container.addView(cb)
        }
        if (uvcControl != null) {
            try { addSlider(getString(R.string.brightness), uvcControl.isBrightnessEnable, if (uvcControl.isBrightnessEnable) uvcControl.updateBrightnessLimit() else null, uvcControl.brightness) { uvcControl.brightness = it } } catch (_: Exception) {}
            try { addSlider(getString(R.string.contrast), uvcControl.isContrastEnable, if (uvcControl.isContrastEnable) uvcControl.updateContrastLimit() else null, uvcControl.contrast) { uvcControl.contrast = it } } catch (_: Exception) {}
            try { addSlider(getString(R.string.saturation), uvcControl.isSaturationEnable, if (uvcControl.isSaturationEnable) uvcControl.updateSaturationLimit() else null, uvcControl.saturation) { uvcControl.saturation = it } } catch (_: Exception) {}
            try { addSlider(getString(R.string.sharpness), uvcControl.isSharpnessEnable, if (uvcControl.isSharpnessEnable) uvcControl.updateSharpnessLimit() else null, uvcControl.sharpness) { uvcControl.sharpness = it } } catch (_: Exception) {}
            try { addSlider(getString(R.string.gamma), uvcControl.isGammaEnable, if (uvcControl.isGammaEnable) uvcControl.updateGammaLimit() else null, uvcControl.gamma) { uvcControl.gamma = it } } catch (_: Exception) {}
            try { addSlider(getString(R.string.gain), uvcControl.isGainEnable, if (uvcControl.isGainEnable) uvcControl.updateGainLimit() else null, uvcControl.gain) { uvcControl.gain = it } } catch (_: Exception) {}
            try { addSlider(getString(R.string.exposure), uvcControl.isExposureTimeAbsoluteEnable, if (uvcControl.isExposureTimeAbsoluteEnable) uvcControl.updateExposureTimeAbsoluteLimit() else null, uvcControl.exposureTimeAbsolute) { uvcControl.exposureTimeAbsolute = it } } catch (_: Exception) {}
            try { addCheck(getString(R.string.auto_exposure), uvcControl.isAutoExposureModeEnable, uvcControl.isExposureTimeAuto) { uvcControl.setExposureTimeAuto(it) } } catch (_: Exception) {}
            try { addSlider(getString(R.string.white_balance), uvcControl.isWhiteBalanceEnable, if (uvcControl.isWhiteBalanceEnable) uvcControl.updateWhiteBalanceLimit() else null, uvcControl.whiteBalance) { uvcControl.whiteBalance = it } } catch (_: Exception) {}
            try { addCheck(getString(R.string.auto_wb), uvcControl.isWhiteBalanceAutoEnable, uvcControl.whiteBalanceAuto) { uvcControl.whiteBalanceAuto = it } } catch (_: Exception) {}
        } else {
            val lbl = android.widget.TextView(this).apply { text = getString(R.string.uvc_controls_unavailable) }; container.addView(lbl)
        }

        val forceLandscapeCheck = android.widget.CheckBox(this).apply {
            text = getString(R.string.force_landscape)
            isChecked = mForceLandscape
        }

        val resLabel = android.widget.TextView(this).apply {
            text = getString(R.string.resolution)
            setPadding(0, 24, 0, 8)
        }
        val spinner = android.widget.Spinner(this)
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spinner.adapter = adapter
        spinner.setSelection(currentConfigIndex, false)

        container.addView(forceLandscapeCheck)
        container.addView(resLabel)
        container.addView(spinner)

        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.settings)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                mForceLandscape = forceLandscapeCheck.isChecked
                requestedOrientation = if (mForceLandscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                binding.btnLandscape.setColorFilter(if (mForceLandscape) 0xFFFFFF00.toInt() else 0xFFFFFFFF.toInt())
                val sel = spinner.selectedItemPosition
                if (sel != currentConfigIndex) {
                    currentConfigIndex = sel
                    applySelectedConfig()
                }
                val desiredLang = if (langSpinner.selectedItemPosition == 1) "es" else "en"
                val currentTag = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales().toLanguageTags()
                val normalizedCurrent = if (currentTag.startsWith("es")) "es" else "en"
                if (desiredLang != normalizedCurrent) {
                    androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                        androidx.core.os.LocaleListCompat.forLanguageTags(desiredLang)
                    )
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }



    private var lastBackend: Backend = Backend.UVCANDROID

    private fun applySelectedConfig() {
        val cfg = currentConfig
        setStatus("Aplicando: ${cfg.label} ...")

        val prev = lastBackend
        lastBackend = cfg.backend
        if (prev != cfg.backend) {
            switchBackendIfNeeded(prev, cfg.backend)
            if (cfg.backend == Backend.LIBAUSBC) {
                // AUSBC will open when device attaches/registers; if already attached try pending device
                pendingUsbDevice?.let { requestUsbPermission(it) }
            }
            return
        }

        if (cfg.backend == Backend.UVCANDROID) {
            applyUvcConfig()
        } else {
            if (isCameraOpened()) {
                closeCamera()
                binding.root.postDelayed({
                    openCamera(mCameraView)
                }, 600)
            } else {
                pendingUsbDevice?.let { requestUsbPermission(it) }
            }
        }
    }

    private fun applyUvcConfig() {
        val helper = mUvcCameraHelper ?: return
        if (!mUvcCameraOpened) return
        val cfg = currentConfig
        val sizes = helper.supportedSizeList
        val match = sizes?.firstOrNull { it.width == cfg.width && it.height == cfg.height } ?: return
        try {
            helper.stopPreview()
            helper.previewSize = match
            helper.startPreview()
            if (mUvcSurfaceReady) {
                helper.addSurface(binding.cameraViewUvc.holder.surface, false)
            }
            setStatus("${getString(R.string.status_opened)} [${cfg.label}]")
        } catch (e: Exception) {
            setStatus("Error aplicando config UVCAndroid: ${e.message}")
        }
    }

    private fun capturePhoto() {
        val fileName = "IMG_ENDOSCOPE_${
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        }.jpg"
        val savePath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getExternalFilesDir(Environment.DIRECTORY_PICTURES)?.resolve(fileName)?.absolutePath
        } else {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                .resolve("EndoscopeApp").apply { mkdirs() }.resolve(fileName).absolutePath
        }

        binding.btnCapture.isEnabled = false
        if (currentConfig.backend == Backend.UVCANDROID) {
            capturePhotoUvcAndroid(savePath, fileName)
        } else {
            capturePhotoAusbc(savePath, fileName)
        }
    }

    private fun capturePhotoUvcAndroid(savePath: String?, fileName: String) {
        val helper = mUvcCameraHelper
        if (helper == null || !mUvcCameraOpened) {
            binding.btnCapture.isEnabled = true
            setStatus(getString(R.string.photo_error, "cámara no lista"))
            return
        }
        val file = java.io.File(savePath ?: return)
        file.parentFile?.mkdirs()
        val options = IImageCapture.OutputFileOptions.Builder(file).build()
        setStatus("Capturando foto...")
        helper.takePicture(options, object : IImageCapture.OnImageCaptureCallback {
            override fun onImageSaved(outputFileResults: IImageCapture.OutputFileResults) {
                runOnUiThread {
                    binding.btnCapture.isEnabled = mUvcCameraOpened
                    val finalPath = publishToGallery(file.absolutePath, fileName)
                    val shown = finalPath ?: file.absolutePath
                    setStatus(getString(R.string.photo_saved, shown))
                    Toast.makeText(this@MainActivity, getString(R.string.photo_saved, shown), Toast.LENGTH_SHORT).show()
                }
            }
            override fun onError(imageCaptureError: Int, message: String, cause: Throwable?) {
                runOnUiThread {
                    binding.btnCapture.isEnabled = mUvcCameraOpened
                    setStatus(getString(R.string.photo_error, message))
                    Toast.makeText(this@MainActivity, getString(R.string.photo_error, message), Toast.LENGTH_SHORT).show()
                }
            }
        })
    }

    private fun toggleRecord() {
        if (mIsRecording) stopRecord() else startRecord()
    }

    private fun startRecord() {
        val helper = mUvcCameraHelper
        if (helper == null || !mUvcCameraOpened) {
            setStatus(getString(R.string.video_error, getString(R.string.camera_not_ready)))
            return
        }
        val fileName = "VID_ENDOSCOPE_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.mp4"
        val savePath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getExternalFilesDir(Environment.DIRECTORY_MOVIES)?.resolve(fileName)?.absolutePath
        } else {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
                .resolve("EndoscopeApp").apply { mkdirs() }.resolve(fileName).absolutePath
        }
        val file = java.io.File(savePath ?: return)
        file.parentFile?.mkdirs()
        mCancelRecording = false
        mCurrentRecordingFile = file
        val options = VideoCapture.OutputFileOptions.Builder(file).build()
        try {
            helper.startRecording(options, object : VideoCapture.OnVideoCaptureCallback {
                override fun onStart() {
                    runOnUiThread {
                        mIsRecording = true
                        binding.btnRecord.setImageResource(R.drawable.ic_stop_square)
                        binding.recordingTimer.visibility = View.VISIBLE
                        binding.btnCancelRecord.visibility = View.VISIBLE
                        mRecordingStartMs = System.currentTimeMillis()
                        binding.recordingTimer.text = "00:00"
                        mTimerHandler.removeCallbacks(mTimerRunnable)
                        mTimerHandler.post(mTimerRunnable)
                        setStatus(getString(R.string.recording_video))
                    }
                }

                override fun onVideoSaved(outputFileResults: VideoCapture.OutputFileResults) {
                    runOnUiThread {
                        mIsRecording = false
                        binding.btnRecord.setImageResource(R.drawable.ic_record_circle)
                        binding.recordingTimer.visibility = View.GONE
                        binding.btnCancelRecord.visibility = View.GONE
                        mTimerHandler.removeCallbacks(mTimerRunnable)
                        val recordedFile = mCurrentRecordingFile
                        mCurrentRecordingFile = null
                        if (mCancelRecording) {
                            try { recordedFile?.delete() } catch (_: Exception) {}
                            setStatus(getString(R.string.recording_canceled))
                            Toast.makeText(this@MainActivity, getString(R.string.recording_canceled), Toast.LENGTH_SHORT).show()
                        } else {
                            val finalPath = publishVideoToGallery(file.absolutePath, fileName)
                            val shown = finalPath ?: file.absolutePath
                            setStatus(getString(R.string.video_saved, shown))
                            Toast.makeText(this@MainActivity, getString(R.string.video_saved, shown), Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                override fun onError(videoCaptureError: Int, message: String, cause: Throwable?) {
                    runOnUiThread {
                        mIsRecording = false
                        binding.btnRecord.setImageResource(R.drawable.ic_record_circle)
            binding.recordingTimer.visibility = View.GONE
            binding.btnCancelRecord.visibility = View.GONE
            mTimerHandler.removeCallbacks(mTimerRunnable)
                        setStatus(getString(R.string.video_error, message))
                        Toast.makeText(this@MainActivity, getString(R.string.video_error, message), Toast.LENGTH_SHORT).show()
                    }
                }
            })
        } catch (e: Exception) {
            mIsRecording = false
            binding.btnRecord.setImageResource(R.drawable.ic_record_circle)
            binding.recordingTimer.visibility = View.GONE
            binding.btnCancelRecord.visibility = View.GONE
            mTimerHandler.removeCallbacks(mTimerRunnable)
            setStatus(getString(R.string.video_error, e.message ?: "error"))
        }
    }

    private fun stopRecord() {
        try {
            mUvcCameraHelper?.stopRecording()
        } catch (e: Exception) {
            setStatus(getString(R.string.video_error, e.message ?: "error"))
        }
    }

    private fun cancelRecord() {
        if (!mIsRecording) return
        mCancelRecording = true
        try {
            mUvcCameraHelper?.stopRecording()
        } catch (_: Exception) {
            mIsRecording = false
            binding.btnRecord.setImageResource(R.drawable.ic_record_circle)
            binding.recordingTimer.visibility = View.GONE
            binding.btnCancelRecord.visibility = View.GONE
            mTimerHandler.removeCallbacks(mTimerRunnable)
            try { mCurrentRecordingFile?.delete() } catch (_: Exception) {}
            mCurrentRecordingFile = null
            setStatus(getString(R.string.recording_canceled))
        }
    }


    private fun capturePhotoAusbc(savePath: String?, fileName: String) {
        getCurrentCamera()?.captureImage(object : ICaptureCallBack {
            override fun onBegin() { setStatus("Capturando foto...") }
            override fun onError(error: String?) {
                runOnUiThread {
                    binding.btnCapture.isEnabled = isCameraOpened()
                    setStatus(getString(R.string.photo_error, error ?: "desconocido"))
                    Toast.makeText(this@MainActivity, getString(R.string.photo_error, error ?: ""), Toast.LENGTH_SHORT).show()
                }
            }
            override fun onComplete(path: String?) {
                runOnUiThread {
                    binding.btnCapture.isEnabled = isCameraOpened()
                    if (path.isNullOrBlank()) {
                        setStatus(getString(R.string.photo_error, "ruta vacía"))
                        return@runOnUiThread
                    }
                    val finalPath = publishToGallery(path, fileName)
                    val shown = finalPath ?: path
                    setStatus(getString(R.string.photo_saved, shown))
                    Toast.makeText(this@MainActivity, getString(R.string.photo_saved, shown), Toast.LENGTH_SHORT).show()
                }
            }
        }, savePath)
    }

    private fun isCameraOpened() = if (currentConfig.backend == Backend.UVCANDROID) mUvcCameraOpened else (getCurrentCamera()?.isCameraOpened() ?: false)
    private fun publishToGallery(sourcePath: String, displayName: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return sourcePath
        return try {
            val resolver = contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/EndoscopeApp")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return sourcePath
            resolver.openOutputStream(uri)?.use { out ->
                java.io.File(sourcePath).inputStream().use { input -> input.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Pictures/EndoscopeApp/$displayName"
        } catch (_: Exception) { sourcePath }
    }

    private fun publishVideoToGallery(sourcePath: String, displayName: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return sourcePath
        return try {
            val resolver = contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/EndoscopeApp")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return sourcePath
            resolver.openOutputStream(uri)?.use { out ->
                java.io.File(sourcePath).inputStream().use { input -> input.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Movies/EndoscopeApp/$displayName"
        } catch (_: Exception) { sourcePath }
    }

    private fun registerUsbReceiver() {
        if (usbReceiverRegistered) return
        val filter = IntentFilter(actionUsbPermission)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(usbReceiver, filter)
        }
        usbReceiverRegistered = true
    }

    private fun unregisterUsbReceiver() {
        if (!usbReceiverRegistered) return
        try { unregisterReceiver(usbReceiver) } catch (_: Exception) {}
        usbReceiverRegistered = false
    }

    private fun rotateCamera() {
        mRotationDegrees = (mRotationDegrees + 90) % 360
        applyRotation()
        setStatus(getString(R.string.rotation_label, mRotationDegrees))
    }

    private fun applyRotation() {
        val views = listOf(binding.cameraViewUvc, binding.cameraView)
        for (v in views) {
            v.rotation = mRotationDegrees.toFloat()
            val swap = mRotationDegrees % 180 != 0
            if (swap) {
                val cw = binding.cameraViewContainer.width.toFloat()
                val ch = binding.cameraViewContainer.height.toFloat()
                if (cw > 0f && ch > 0f) {
                    val scale = minOf(cw / ch, ch / cw)
                    v.scaleX = scale
                    v.scaleY = scale
                }
            } else {
                v.scaleX = 1f
                v.scaleY = 1f
            }
        }
    }

    private fun toggleFullscreen() {
        mIsFullscreen = !mIsFullscreen
        binding.controlPanel.visibility = if (mIsFullscreen) View.GONE else View.VISIBLE
        binding.statusText.visibility = if (mIsFullscreen) View.GONE else View.VISIBLE
        val lp = binding.cameraViewContainer.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
        if (mIsFullscreen) {
            lp.bottomToTop = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET
            lp.bottomToBottom = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
            binding.btnFullscreen.alpha = 1.0f
        } else {
            lp.bottomToBottom = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET
            lp.bottomToTop = R.id.controlPanel
            binding.btnFullscreen.alpha = 0.8f
        }
        binding.cameraViewContainer.layoutParams = lp
        binding.cameraViewContainer.post { applyRotation() }
    }

    private fun toggleFlash() {
        try {
            val cm = getSystemService(CameraManager::class.java)
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                facing == CameraCharacteristics.LENS_FACING_BACK && hasFlash
            }
            if (cameraId == null) {
                setStatus(getString(R.string.torch_not_found))
                return
            }
            mIsFlashOn = !mIsFlashOn
            cm.setTorchMode(cameraId, mIsFlashOn)
            binding.btnFlash.setColorFilter(if (mIsFlashOn) 0xFFFFFF00.toInt() else 0xFFFFFFFF.toInt())
            setStatus(getString(if (mIsFlashOn) R.string.torch_on else R.string.torch_off))
        } catch (e: Exception) {
            setStatus(getString(R.string.torch_error, e.message ?: ""))
        }
    }
    private fun toggleLandscape() {
        mForceLandscape = !mForceLandscape
        requestedOrientation = if (mForceLandscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        binding.btnLandscape.setColorFilter(if (mForceLandscape) 0xFFFFFF00.toInt() else 0xFFFFFFFF.toInt())
        setStatus(getString(if (mForceLandscape) R.string.landscape_forced else R.string.auto_rotation))
    }


    private fun setStatus(text: String) {
        runOnUiThread {
            if (::binding.isInitialized) binding.statusText.text = text
        }
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}
