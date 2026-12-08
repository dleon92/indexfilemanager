package app.index.files.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.TorchState
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.camera.view.video.AudioConfig
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.SecretCamera

/**
 * Câmera secreta própria (CameraX): foto e vídeo na mesma tela, sem tela de confirmação. Cada
 * foto ou vídeo é gravado num arquivo privado do Index e vai na hora para a pasta interna
 * bloqueada "Câmera secreta" ([SecretCamera.flush]); nada passa pela galeria. Não mostra nada do
 * que já foi gravado e não pede o bloqueio do app: só grava. Pinça = zoom, toque = foco,
 * botões de volume = disparar.
 */
class SecretCameraActivity : AppCompatActivity() {

    private lateinit var preview: PreviewView
    private lateinit var shutter: FrameLayout
    private lateinit var shutterInner: View
    private lateinit var flashBtn: ImageView
    private lateinit var flipBtn: ImageView
    private lateinit var modePhoto: TextView
    private lateinit var modeVideo: TextView
    private lateinit var status: TextView
    private lateinit var timer: TextView
    private lateinit var noPerm: View

    private var controller: LifecycleCameraController? = null
    private var video = false
    private var back = true
    private var flash = ImageCapture.FLASH_MODE_OFF
    private var recording: Recording? = null
    private var recStart = 0L
    private var saved = 0
    /** Fotos disparadas e ainda não gravadas (a próxima não espera a anterior; até [MAX_FLIGHT]). */
    private var inFlight = 0
    /** Segurando o disparador (ou o volume): rajada. */
    private var bursting = false
    private var asked = false

    private val accent by lazy { ModuleSettings.attr(this, R.attr.idxAccent, 0xFFFFC107.toInt()) }

    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasCamera()) startCamera() else render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Nada desta tela aparece em apps recentes nem em capturas.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        video = savedInstanceState?.getBoolean(S_VIDEO) ?: false
        back = savedInstanceState?.getBoolean(S_BACK) ?: true
        flash = savedInstanceState?.getInt(S_FLASH) ?: ImageCapture.FLASH_MODE_OFF
        saved = savedInstanceState?.getInt(S_SAVED) ?: 0
        buildUi()
        if (hasCamera()) {
            startCamera()
        } else {
            asked = true
            askPerms.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
        flush() // o que tiver ficado de uma vez anterior
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(S_VIDEO, video)
        outState.putBoolean(S_BACK, back)
        outState.putInt(S_FLASH, flash)
        outState.putInt(S_SAVED, saved)
    }

    override fun onResume() {
        super.onResume()
        // Voltou das configurações do sistema com a permissão dada.
        if (controller == null && hasCamera()) startCamera()
    }

    override fun onStop() {
        // Saiu da tela: o vídeo em andamento termina e é guardado.
        stopBurst()
        recording?.stop()
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) && controller != null) {
            // Segurar o volume em foto = rajada (o sistema repete a tecla).
            if (event.repeatCount == 0) shoot() else if (!video) takePhoto()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun hasCamera() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    private fun hasMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun startCamera() {
        if (controller != null) return
        try {
            val c = LifecycleCameraController(this)
            c.isPinchToZoomEnabled = true
            c.isTapToFocusEnabled = true
            // Disparo imediato (usa o quadro que já está na tela quando o aparelho permite; senão,
            // o modo de menor espera). O "máxima qualidade" processava cada foto e travava a sequência.
            c.imageCaptureMode = ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG
            controller = c
            applyMode()
            applyLens()
            c.imageCaptureFlashMode = flash
            c.torchState.observe(this) { render() }
            c.bindToLifecycle(this)
            preview.controller = c
        } catch (e: Exception) {
            controller = null
            Toast.makeText(this, R.string.secret_cam_failed, Toast.LENGTH_LONG).show()
        }
        render()
    }

    private fun applyMode() {
        val c = controller ?: return
        c.setEnabledUseCases(if (video) CameraController.VIDEO_CAPTURE else CameraController.IMAGE_CAPTURE)
        c.enableTorch(false)
    }

    private fun applyLens() {
        val c = controller ?: return
        val want = if (back) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        runCatching { c.cameraSelector = want }.onFailure { back = !back }
    }

    // ---- Ações ----

    private fun shoot() {
        if (video) toggleRecording() else takePhoto()
    }

    private fun takePhoto() {
        val c = controller ?: return
        if (inFlight >= MAX_FLIGHT) return
        inFlight++
        val f = SecretCamera.newFile(this, video = false)
        shutter.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        // Aviso discreto (sem clarão na tela, que chamaria atenção): o disparador encolhe e volta.
        shutter.animate().cancel()
        shutter.animate().scaleX(0.85f).scaleY(0.85f).setDuration(60).withEndAction {
            shutter.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
        }.start()
        c.takePicture(
            ImageCapture.OutputFileOptions.Builder(f).build(),
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    inFlight--
                    if (SecretCamera.finish(f)) saved++ else f.delete()
                    flush()
                }

                override fun onError(exception: ImageCaptureException) {
                    inFlight--
                    f.delete()
                    if (!bursting) Toast.makeText(this@SecretCameraActivity, R.string.secret_cam_failed, Toast.LENGTH_SHORT).show()
                    render()
                }
            },
        )
    }

    /** Rajada: enquanto o disparador estiver seguro, uma foto atrás da outra. */
    private val burstTick = object : Runnable {
        override fun run() {
            if (!bursting || video) return
            takePhoto()
            shutter.postDelayed(this, BURST_MS)
        }
    }

    private val burstStart = Runnable {
        if (video || controller == null) return@Runnable
        bursting = true
        burstTick.run()
    }

    private fun stopBurst() {
        shutter.removeCallbacks(burstStart)
        shutter.removeCallbacks(burstTick)
        bursting = false
    }

    @SuppressLint("MissingPermission")
    private fun toggleRecording() {
        recording?.let {
            it.stop()
            return
        }
        val c = controller ?: return
        val f = SecretCamera.newFile(this, video = true)
        val audio = if (hasMic()) AudioConfig.create(true) else AudioConfig.AUDIO_DISABLED
        shutter.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        try {
            recording = c.startRecording(FileOutputOptions.Builder(f).build(), audio, ContextCompat.getMainExecutor(this)) { ev ->
                when (ev) {
                    is VideoRecordEvent.Start -> {
                        recStart = SystemClock.elapsedRealtime()
                        tick()
                        render()
                    }
                    is VideoRecordEvent.Finalize -> {
                        recording = null
                        // Erro com arquivo utilizável (ex.: pouco espaço) ainda conta como gravado.
                        if (f.exists() && f.length() > 0 && ev.error != VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA && SecretCamera.finish(f)) saved++
                        else f.delete()
                        flush()
                    }
                }
            }
        } catch (e: Exception) {
            recording = null
            f.delete()
            Toast.makeText(this, R.string.secret_cam_failed, Toast.LENGTH_SHORT).show()
        }
        render()
    }

    private fun tick() {
        if (recording == null || isDestroyed) return
        val s = (SystemClock.elapsedRealtime() - recStart) / 1000
        timer.text = "● %d:%02d".format(s / 60, s % 60)
        timer.postDelayed({ tick() }, 500)
    }

    private fun setVideo(v: Boolean) {
        if (v == video || recording != null) return
        video = v
        applyMode()
        if (v && !hasMic()) askPerms.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        render()
    }

    private fun flip() {
        if (recording != null) return
        back = !back
        applyLens()
        render()
    }

    private fun cycleFlash() {
        if (video) {
            // Em vídeo, o "flash" é a lanterna.
            controller?.enableTorch(controller?.torchState?.value != TorchState.ON)
            return
        }
        flash = when (flash) {
            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
            ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
            else -> ImageCapture.FLASH_MODE_OFF
        }
        controller?.imageCaptureFlashMode = flash
        render()
    }

    /** Leva o que foi gravado para a pasta bloqueada (em segundo plano). */
    private fun flush() {
        render()
        val app = applicationContext
        Bg.run({ SecretCamera.flush(app) }) { r ->
            if (r.isFailure || r.getOrNull() == -1) Toast.makeText(app, R.string.secret_cam_save_failed, Toast.LENGTH_LONG).show()
            if (!isDestroyed) render()
        }
    }

    // ---- Tela ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        preview = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        root.addView(preview, FrameLayout.LayoutParams(-1, -1))

        // Sem permissão: aviso com "Permitir" (na segunda recusa, abre as configurações do app).
        noPerm = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), 0, dp(32), 0)
            setBackgroundColor(0xFF101014.toInt())
            isClickable = true
            visibility = View.GONE
            addView(TextView(context).apply {
                setText(R.string.secret_cam_no_perm)
                setTextColor(0xFFCFCFD6.toInt())
                textSize = 15f
                gravity = Gravity.CENTER
            })
            addView(pill(R.string.secret_cam_allow) {
                if (!asked || shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                    asked = true
                    askPerms.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
                } else {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                }
            }, LinearLayout.LayoutParams(dp(200), dp(48)).apply { topMargin = dp(20) })
        }

        // Barra de cima: fechar, cronômetro, flash.
        val top = FrameLayout(this)
        top.addView(icon(R.drawable.ic_close, R.string.secret_cam_exit) { finishAndRemoveTask() },
            FrameLayout.LayoutParams(dp(48), dp(48), Gravity.START or Gravity.CENTER_VERTICAL))
        timer = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(4), dp(12), dp(4))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0xCCD32F2F.toInt()) }
            visibility = View.GONE
        }
        top.addView(timer, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        flashBtn = icon(R.drawable.ic_cam_flash_off, R.string.secret_cam_flash) { cycleFlash() }
        top.addView(flashBtn, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.CENTER_VERTICAL))
        root.addView(top, FrameLayout.LayoutParams(-1, dp(56), Gravity.TOP).apply { setMargins(dp(8), 0, dp(8), 0) })

        // Embaixo: status, Foto | Vídeo, e a linha com o disparador e trocar câmera.
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(0x66000000)
        }
        status = TextView(this).apply {
            setTextColor(0xFFCFCFD6.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
        }
        bottom.addView(status, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(6) })
        val modes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        modePhoto = modeLabel(R.string.secret_cam_photo) { setVideo(false) }
        modeVideo = modeLabel(R.string.secret_cam_video) { setVideo(true) }
        modes.addView(modePhoto)
        modes.addView(modeVideo)
        bottom.addView(modes, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(12) })

        val row = FrameLayout(this)
        shutter = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(4), 0xFFFFFFFF.toInt()) }
            contentDescription = getString(R.string.secret_cam_shutter)
            isClickable = true
            // Toque = uma foto (ou começa/para o vídeo); segurar em foto = rajada.
            setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        if (!video) v.postDelayed(burstStart, HOLD_MS)
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        v.isPressed = false
                        val wasBurst = bursting
                        stopBurst()
                        if (!wasBurst) shoot()
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        v.isPressed = false
                        stopBurst()
                    }
                }
                true
            }
        }
        shutterInner = View(this)
        shutter.addView(shutterInner, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER))
        row.addView(shutter, FrameLayout.LayoutParams(dp(76), dp(76), Gravity.CENTER))
        flipBtn = icon(R.drawable.ic_cam_flip, R.string.secret_cam_flip) { flip() }.apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x55FFFFFF) }
        }
        row.addView(flipBtn, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(36) })
        bottom.addView(row, LinearLayout.LayoutParams(-1, dp(84)))
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addView(noPerm, FrameLayout.LayoutParams(-1, -1))

        // Tela inteira: os controles ficam fora das barras do sistema.
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            (top.layoutParams as FrameLayout.LayoutParams).topMargin = b.top
            top.requestLayout()
            bottom.setPadding(b.left, dp(8), b.right, dp(20) + b.bottom)
            insets
        }
        setContentView(root, ViewGroup.LayoutParams(-1, -1))
        title = getString(R.string.secret_cam_label)
        supportActionBar?.hide()
    }

    private fun icon(res: Int, desc: Int, onClick: () -> Unit) = ImageView(this).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = getString(desc)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun modeLabel(text: Int, onClick: () -> Unit) = TextView(this).apply {
        setText(text)
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        isAllCaps = true
        setPadding(dp(16), dp(6), dp(16), dp(6))
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun pill(text: Int, onClick: () -> Unit) = TextView(this).apply {
        setText(text)
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(0xFF1B1830.toInt())
        background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(accent) }
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun render() {
        if (!::status.isInitialized) return
        noPerm.visibility = if (hasCamera()) View.GONE else View.VISIBLE
        val rec = recording != null
        // Modo: o escolhido em âmbar; durante a gravação some (não dá para trocar).
        modePhoto.setTextColor(if (!video) accent else 0xFFCFCFD6.toInt())
        modeVideo.setTextColor(if (video) accent else 0xFFCFCFD6.toInt())
        modePhoto.visibility = if (rec) View.INVISIBLE else View.VISIBLE
        modeVideo.visibility = if (rec) View.INVISIBLE else View.VISIBLE
        flipBtn.visibility = if (rec) View.INVISIBLE else View.VISIBLE
        timer.visibility = if (rec) View.VISIBLE else View.GONE
        // Disparador: branco (foto), vermelho redondo (vídeo), quadrado vermelho (gravando).
        shutterInner.background = GradientDrawable().apply {
            if (rec) {
                cornerRadius = dp(8).toFloat()
                setColor(0xFFD32F2F.toInt())
            } else {
                shape = GradientDrawable.OVAL
                setColor(if (video) 0xFFD32F2F.toInt() else 0xFFFFFFFF.toInt())
            }
        }
        val size = dp(if (rec) 30 else 60)
        shutterInner.layoutParams = (shutterInner.layoutParams as FrameLayout.LayoutParams).apply { width = size; height = size }
        val torchOn = controller?.torchState?.value == TorchState.ON
        flashBtn.setImageResource(
            if (video) (if (torchOn) R.drawable.ic_cam_flash_on else R.drawable.ic_cam_flash_off)
            else when (flash) {
                ImageCapture.FLASH_MODE_AUTO -> R.drawable.ic_cam_flash_auto
                ImageCapture.FLASH_MODE_ON -> R.drawable.ic_cam_flash_on
                else -> R.drawable.ic_cam_flash_off
            },
        )
        flashBtn.visibility = if (back) View.VISIBLE else View.INVISIBLE
        val pending = SecretCamera.pendingCount(this)
        status.text = when {
            pending > 0 && !rec -> getString(R.string.secret_cam_pending, pending)
            saved > 0 -> resources.getQuantityString(R.plurals.secret_cam_saved, saved, saved)
            else -> ""
        }
    }

    companion object {
        private const val S_VIDEO = "video"
        private const val S_BACK = "back"
        private const val S_FLASH = "flash"
        private const val S_SAVED = "saved"
        private const val MAX_FLIGHT = 3
        private const val HOLD_MS = 350L
        private const val BURST_MS = 250L
    }
}
