package com.chojeda.qrsplit

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.chojeda.qrsplit.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) requestScreenCapture()
        else binding.statusText.text = "Activa las notificaciones para poder usar el botón Capturar QR mientras WhatsApp está abierto."
    }

    private val screenCapturePermission = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val crop = when (binding.cropGroup.checkedRadioButtonId) {
                R.id.cropBottom -> ScreenCaptureService.CROP_BOTTOM
                R.id.cropLeft -> ScreenCaptureService.CROP_LEFT
                R.id.cropRight -> ScreenCaptureService.CROP_RIGHT
                else -> ScreenCaptureService.CROP_TOP
            }
            val width = binding.widthInput.text.toString().toIntOrNull()?.coerceIn(320, 1920) ?: 1280
            val height = binding.heightInput.text.toString().toIntOrNull()?.coerceIn(320, 1920) ?: 720

            val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_START
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_PROJECTION_DATA, data)
                putExtra(ScreenCaptureService.EXTRA_CROP_MODE, crop)
                putExtra(ScreenCaptureService.EXTRA_WIDTH, width)
                putExtra(ScreenCaptureService.EXTRA_HEIGHT, height)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            binding.statusText.text =
                "Captura preparada. Abre las dos instancias de WhatsApp en pantalla dividida y usa «Capturar QR» en la notificación."
        } else {
            binding.statusText.text = "No se concedió la captura de pantalla."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.startButton.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                requestScreenCapture()
            }
        }

        binding.stopButton.setOnClickListener {
            stopService(Intent(this, ScreenCaptureService::class.java))
            binding.statusText.text = "Servicio de captura detenido."
        }
    }

    private fun requestScreenCapture() {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCapturePermission.launch(manager.createScreenCaptureIntent())
    }
}
