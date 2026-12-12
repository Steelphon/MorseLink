package com.morselink.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var etText: EditText
    private lateinit var etMorse: EditText
    private lateinit var btnKeyDot: Button
    private lateinit var btnKeyDash: Button
    private lateinit var btnKeySpace: Button
    private lateinit var btnKeySlash: Button
    private lateinit var btnKeyBack: Button
    private lateinit var spinnerSpeed: Spinner
    private lateinit var etFreqHz: EditText
    private lateinit var cbFsk: CheckBox
    private lateinit var btnTxFlash: Button
    private lateinit var btnTxSound: Button
    private lateinit var btnRxCamera: Button
    private lateinit var btnSwitchCam: Button
    private lateinit var btnRxMic: Button
    private lateinit var btnClear: Button
    private lateinit var tvStatus: TextView
    private lateinit var tvSensitivity: TextView
    private lateinit var seekSensitivity: SeekBar
    private lateinit var signalLed: View
    private lateinit var cameraContainer: FrameLayout
    private lateinit var previewView: PreviewView

    private var isUpdatingText = false
    private var txJob: Job? = null
    private var tickJob: Job? = null

    private val ultrasonicEngine = UltrasonicEngine()
    private var isMicRxActive = false
    private var isCameraRxActive = false
    private var useFrontCamera = false

    private var cameraProvider: ProcessCameraProvider? = null
    private val cameraExecutor = Executors.newSingleThreadExecutor()

    private var ambientLumaBaseline = 100.0
    private var lumaInitialized = false

    private lateinit var pulseDecoder: MorsePulseDecoder

    private val requestPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val denied = perms.filterValues { !it }.keys
        if (denied.isNotEmpty()) {
            tvStatus.text = "Permissions requises (Caméra / Micro)."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupSpinners()
        setupTextSync()
        setupButtons()

        pulseDecoder = MorsePulseDecoder(getUnitMs()) { symbol ->
            runOnUiThread {
                val current = etMorse.text.toString()
                etMorse.setText(current + symbol)
                etMorse.setSelection(etMorse.text.length)
            }
        }

        ensurePermissions()
    }

    private fun bindViews() {
        etText = findViewById(R.id.etText)
        etMorse = findViewById(R.id.etMorse)
        btnKeyDot = findViewById(R.id.btnKeyDot)
        btnKeyDash = findViewById(R.id.btnKeyDash)
        btnKeySpace = findViewById(R.id.btnKeySpace)
        btnKeySlash = findViewById(R.id.btnKeySlash)
        btnKeyBack = findViewById(R.id.btnKeyBack)
        spinnerSpeed = findViewById(R.id.spinnerSpeed)
        etFreqHz = findViewById(R.id.etFreqHz)
        cbFsk = findViewById(R.id.cbFsk)
        btnTxFlash = findViewById(R.id.btnTxFlash)
        btnTxSound = findViewById(R.id.btnTxSound)
        btnRxCamera = findViewById(R.id.btnRxCamera)
        btnSwitchCam = findViewById(R.id.btnSwitchCam)
        btnRxMic = findViewById(R.id.btnRxMic)
        btnClear = findViewById(R.id.btnClear)
        tvStatus = findViewById(R.id.tvStatus)
        tvSensitivity = findViewById(R.id.tvSensitivity)
        seekSensitivity = findViewById(R.id.seekSensitivity)
        signalLed = findViewById(R.id.signalLed)
        cameraContainer = findViewById(R.id.cameraContainer)
        previewView = findViewById(R.id.previewView)

        seekSensitivity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                tvSensitivity.text = "Sensibilité réception : $progress%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun setupSpinners() {
        val speeds = arrayOf("Vitesse : Lente (200 ms - Idéal Flash)", "Vitesse : Normale (120 ms)")
        spinnerSpeed.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, speeds)
    }

    private fun getUnitMs(): Long = if (spinnerSpeed.selectedItemPosition == 0) 200L else 120L

    private fun getSelectedFreqHz(): Double {
        val raw = etFreqHz.text.toString().toDoubleOrNull() ?: 18500.0
        return raw.coerceIn(300.0, 20500.0)
    }

    private fun setupTextSync() {
        etText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingText) return
                isUpdatingText = true
                etMorse.setText(MorseCodec.textToMorse(s?.toString() ?: ""))
                isUpdatingText = false
            }
        })

        etMorse.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingText) return
                isUpdatingText = true
                etText.setText(MorseCodec.morseToText(s?.toString() ?: ""))
                isUpdatingText = false
            }
        })
    }

    private fun appendMorseToken(token: String) {
        val updated = etMorse.text.toString() + token
        etMorse.setText(updated)
        etMorse.setSelection(updated.length)
    }

    private fun setupButtons() {
        btnKeyDot.setOnClickListener { appendMorseToken(".") }
        btnKeyDash.setOnClickListener { appendMorseToken("-") }
        btnKeySpace.setOnClickListener { appendMorseToken(" ") }

        btnKeySlash.setOnClickListener {
            val trimmed = etMorse.text.toString().trimEnd()
            if (trimmed.isNotEmpty()) {
                val updated = "$trimmed / "
                etMorse.setText(updated)
                etMorse.setSelection(updated.length)
            }
        }

        btnKeyBack.setOnClickListener {
            val current = etMorse.text.toString()
            if (current.isNotEmpty()) {
                val updated = if (current.endsWith(" / ")) {
                    current.dropLast(3)
                } else {
                    current.dropLast(1)
                }
                etMorse.setText(updated)
                etMorse.setSelection(updated.length)
            }
        }

        btnClear.setOnClickListener {
            isUpdatingText = true
            etText.setText("")
            etMorse.setText("")
            isUpdatingText = false
            pulseDecoder.reset(getUnitMs())
        }

        btnTxFlash.setOnClickListener {
            if (txJob?.isActive == true) {
                stopAllTx()
            } else {
                startFlashTx()
            }
        }

        btnTxSound.setOnClickListener {
            if (txJob?.isActive == true) {
                stopAllTx()
            } else {
                startSoundTx()
            }
        }

        btnRxCamera.setOnClickListener {
            if (isCameraRxActive) {
                stopCameraRx()
            } else {
                startCameraRx()
            }
        }

        btnSwitchCam.setOnClickListener {
            useFrontCamera = !useFrontCamera
            btnSwitchCam.text = if (useFrontCamera) "Avant" else "Arrière"
            if (isCameraRxActive) {
                startCameraRx()
            }
        }

        btnRxMic.setOnClickListener {
            if (isMicRxActive) {
                stopMicRx()
            } else {
                startMicRx()
            }
        }
    }

    private fun ensurePermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (needed.isNotEmpty()) {
            requestPermissions.launch(needed.toTypedArray())
        }
    }

    // --- ÉMISSION FLASH LED ---
    private fun startFlashTx() {
        val morse = etMorse.text.toString().trim()
        if (morse.isEmpty()) {
            tvStatus.text = "Rien à envoyer."
            return
        }
        stopAllRx()

        val camManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val flashCameraId = camManager.cameraIdList.firstOrNull { id ->
            camManager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }

        if (flashCameraId == null) {
            tvStatus.text = "Aucun flash détecté sur cet appareil."
            return
        }

        val unit = getUnitMs()
        btnTxFlash.text = "STOP Flash"
        tvStatus.text = "Émission Flash en cours..."

        txJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                for (ch in morse) {
                    if (!isActive) break
                    when (ch) {
                        '.' -> {
                            setTorch(camManager, flashCameraId, true)
                            delay(unit)
                            setTorch(camManager, flashCameraId, false)
                            delay(unit)
                        }
                        '-' -> {
                            setTorch(camManager, flashCameraId, true)
                            delay(unit * 3)
                            setTorch(camManager, flashCameraId, false)
                            delay(unit)
                        }
                        ' ' -> delay(unit * 2)
                        '/' -> delay(unit * 4)
                    }
                }
            } finally {
                setTorch(camManager, flashCameraId, false)
                withContext(Dispatchers.Main) {
                    btnTxFlash.text = "Flash LED"
                    tvStatus.text = "Émission Flash terminée."
                    setLed(false)
                }
            }
        }
    }

    private fun setTorch(manager: CameraManager, id: String, on: Boolean) {
        try {
            manager.setTorchMode(id, on)
            runOnUiThread { setLed(on) }
        } catch (_: Exception) {}
    }

    // --- ÉMISSION SON / ULTRASON ---
    private fun startSoundTx() {
        val morse = etMorse.text.toString().trim()
        if (morse.isEmpty()) {
            tvStatus.text = "Rien à envoyer."
            return
        }
        stopAllRx()

        val freq = getSelectedFreqHz()
        val unit = getUnitMs()
        val useFsk = cbFsk.isChecked
        val modeLabel = if (useFsk) "FSK" else "OOK"

        btnTxSound.text = "STOP Son"
        tvStatus.text = "Émission $modeLabel à ${freq.toInt()} Hz..."

        txJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                ultrasonicEngine.transmitMorse(
                    morse = morse,
                    freqHz = freq,
                    unitMs = unit,
                    useFsk = useFsk,
                    isCancelled = { !isActive },
                    onStateChange = { on -> runOnUiThread { setLed(on) } }
                )
            } finally {
                withContext(Dispatchers.Main) {
                    btnTxSound.text = "Son / Ultra"
                    tvStatus.text = "Émission audio terminée."
                    setLed(false)
                }
            }
        }
    }

    private fun stopAllTx() {
        txJob?.cancel()
        txJob = null
        btnTxFlash.text = "Flash LED"
        btnTxSound.text = "Son / Ultra"
        setLed(false)
    }

    // --- RÉCEPTION CAMÉRA (ARRIÈRE / AVANT) ---
    private fun startCameraRx() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ensurePermissions()
            return
        }
        stopAllTx()
        stopMicRx()

        isCameraRxActive = true
        lumaInitialized = false
        pulseDecoder.reset(getUnitMs())
        cameraContainer.visibility = View.VISIBLE
        btnRxCamera.text = "STOP Cam"
        tvStatus.text = "Vise la source lumineuse dans le carré vert..."

        startTickLoop()

        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            cameraProvider = future.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            val analyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor) { image ->
                        analyzeLuminance(image)
                    }
                }

            val selector = if (useFrontCamera) {
                CameraSelector.DEFAULT_FRONT_CAMERA
            } else {
                CameraSelector.DEFAULT_BACK_CAMERA
            }

            try {
                cameraProvider?.unbindAll()
                cameraProvider?.bindToLifecycle(this, selector, preview, analyzer)
            } catch (e: Exception) {
                tvStatus.text = "Erreur caméra : ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyzeLuminance(image: ImageProxy) {
        try {
            val yPlane = image.planes[0]
            val buffer = yPlane.buffer
            val rowStride = yPlane.rowStride
            val width = image.width
            val height = image.height

            val startX = (width * 0.42).toInt()
            val endX = (width * 0.58).toInt()
            val startY = (height * 0.42).toInt()
            val endY = (height * 0.58).toInt()

            var sum = 0L
            var count = 0
            for (y in startY until endY step 2) {
                val rowOffset = y * rowStride
                for (x in startX until endX step 2) {
                    val idx = rowOffset + x
                    if (idx < buffer.limit()) {
                        sum += (buffer.get(idx).toInt() and 0xFF)
                        count++
                    }
                }
            }

            if (count > 0) {
                val luma = sum.toDouble() / count
                if (!lumaInitialized) {
                    ambientLumaBaseline = luma
                    lumaInitialized = true
                }

                val sens = seekSensitivity.progress
                val deltaThreshold = 65.0 - (sens / 100.0) * 55.0
                val isLightOn = luma > (ambientLumaBaseline + deltaThreshold)

                if (!isLightOn) {
                    ambientLumaBaseline = ambientLumaBaseline * 0.96 + luma * 0.04
                }

                pulseDecoder.onSignalState(isLightOn, SystemClock.elapsedRealtime())
                runOnUiThread {
                    setLed(isLightOn)
                    tvStatus.text = "Caméra RX | Lum: ${luma.toInt()} (Fond: ${ambientLumaBaseline.toInt()})"
                }
            }
        } finally {
            image.close()
        }
    }

    private fun stopCameraRx() {
        isCameraRxActive = false
        cameraProvider?.unbindAll()
        cameraContainer.visibility = View.GONE
        btnRxCamera.text = "Caméra RX"
        stopTickLoop()
        setLed(false)
        tvStatus.text = "Caméra arrêtée."
    }

    // --- RÉCEPTION MICRO (ULTRASON / SON) ---
    private fun startMicRx() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ensurePermissions()
            return
        }
        stopAllTx()
        stopCameraRx()

        isMicRxActive = true
        pulseDecoder.reset(getUnitMs())
        val freq = getSelectedFreqHz()
        val useFsk = cbFsk.isChecked
        val modeLabel = if (useFsk) "FSK" else "OOK"

        btnRxMic.text = "STOP Micro"
        tvStatus.text = "Écoute $modeLabel ${freq.toInt()} Hz..."

        startTickLoop()

        ultrasonicEngine.startListening(
            freqHz = freq,
            useFsk = useFsk,
            getSensitivity = { seekSensitivity.progress },
            onDetection = { isOn, ratio ->
                pulseDecoder.onSignalState(isOn, SystemClock.elapsedRealtime())
                runOnUiThread {
                    setLed(isOn)
                    tvStatus.text = "Micro $modeLabel ${freq.toInt()} Hz | Ratio: ${"%.1f".format(ratio)}x"
                }
            }
        )
    }

    private fun stopMicRx() {
        isMicRxActive = false
        ultrasonicEngine.stopListening()
        btnRxMic.text = "Micro RX"
        stopTickLoop()
        setLed(false)
        tvStatus.text = "Micro arrêté."
    }

    private fun stopAllRx() {
        if (isCameraRxActive) stopCameraRx()
        if (isMicRxActive) stopMicRx()
    }

    private fun startTickLoop() {
        tickJob?.cancel()
        tickJob = lifecycleScope.launch {
            while (isActive) {
                pulseDecoder.tick(SystemClock.elapsedRealtime())
                delay(50)
            }
        }
    }

    private fun stopTickLoop() {
        tickJob?.cancel()
        tickJob = null
    }

    private fun setLed(on: Boolean) {
        signalLed.setBackgroundColor(if (on) Color.parseColor("#00E676") else Color.parseColor("#424242"))
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAllTx()
        stopAllRx()
        cameraExecutor.shutdown()
    }
}
