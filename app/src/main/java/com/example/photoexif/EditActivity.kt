package com.example.photoexif

import android.app.RecoverableSecurityException
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.photoexif.databinding.ActivityEditBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class EditActivity : AppCompatActivity() {

    private lateinit var binding: ActivityEditBinding
    private lateinit var uri: Uri

    /** Значения, прочитанные из файла. null — пока не загружены (Save заблокирован). */
    private var original: ExifValues? = null

    /** Результат системного диалога «Разрешить приложению изменять это фото?» */
    private val writeAccessLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == RESULT_OK) save()
            else Toast.makeText(this, R.string.write_denied, Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEditBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val data = intent.data
        if (data == null) {
            finish()
            return
        }
        uri = data

        binding.btnSave.isEnabled = false
        if (!ExifHelper.isWritable(this, uri)) {
            Toast.makeText(this, R.string.err_format_unsupported, Toast.LENGTH_LONG).show()
        }
        loadCurrentValues(fillFields = savedInstanceState == null)

        binding.btnCancel.setOnClickListener { finish() }
        binding.btnSave.setOnClickListener { save() }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun loadCurrentValues(fillFields: Boolean) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { ExifHelper.read(this@EditActivity, uri) } }
            result.onSuccess { r ->
                val v = r.values
                original = v
                if (fillFields) {
                    binding.etDate.setText(v.date.orEmpty())
                    binding.etLat.setText(v.latitude?.let { String.format(Locale.US, "%.6f", it) }.orEmpty())
                    binding.etLon.setText(v.longitude?.let { String.format(Locale.US, "%.6f", it) }.orEmpty())
                    binding.etMake.setText(v.make.orEmpty())
                    binding.etModel.setText(v.model.orEmpty())
                }
                binding.btnSave.isEnabled = ExifHelper.isWritable(this@EditActivity, uri)
            }.onFailure {
                Toast.makeText(this@EditActivity, R.string.err_read, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Проверяет поля; при ошибке показывает её и возвращает null. */
    private fun collectValues(): ExifValues? {
        val date = binding.etDate.text.toString().trim()
        if (date.isNotEmpty() && !ExifHelper.isValidDate(date)) {
            binding.etDate.error = getString(R.string.err_date)
            return null
        }

        val latText = binding.etLat.text.toString().trim().replace(',', '.')
        val lonText = binding.etLon.text.toString().trim().replace(',', '.')
        var lat: Double? = null
        var lon: Double? = null

        if (latText.isNotEmpty() || lonText.isNotEmpty()) {
            if (latText.isEmpty() || lonText.isEmpty()) {
                Toast.makeText(this, R.string.err_gps_pair, Toast.LENGTH_LONG).show()
                return null
            }
            lat = latText.toDoubleOrNull()
            if (lat == null || lat !in -90.0..90.0) {
                binding.etLat.error = getString(R.string.err_lat)
                return null
            }
            lon = lonText.toDoubleOrNull()
            if (lon == null || lon !in -180.0..180.0) {
                binding.etLon.error = getString(R.string.err_lon)
                return null
            }
        }

        return ExifValues(
            date = date.ifEmpty { null },
            latitude = lat,
            longitude = lon,
            make = binding.etMake.text.toString().trim().ifEmpty { null },
            model = binding.etModel.text.toString().trim().ifEmpty { null }
        )
    }

    private fun save() {
        val before = original ?: return
        val values = collectValues() ?: return
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { ExifHelper.write(this@EditActivity, uri, before, values) }
            }
            result.onSuccess {
                Toast.makeText(this@EditActivity, R.string.saved, Toast.LENGTH_SHORT).show()
                setResult(RESULT_OK)
                finish() // возврат на экран просмотра, там изображение перезагрузится
            }.onFailure { handleWriteError(it) }
        }
    }

    private fun handleWriteError(e: Throwable) {
        if (e is SecurityException) {
            val sender = requestWriteAccess(e)
            if (sender != null) {
                writeAccessLauncher.launch(IntentSenderRequest.Builder(sender).build())
                return
            }
        }
        Toast.makeText(this, getString(R.string.err_save, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
    }

    /** Получает у системы запрос на запись в чужой файл из MediaStore. */
    private fun requestWriteAccess(e: SecurityException): IntentSender? = try {
        when {
            Build.VERSION.SDK_INT >= 30 ->
                MediaStore.createWriteRequest(contentResolver, listOf(uri)).intentSender
            Build.VERSION.SDK_INT == 29 && e is RecoverableSecurityException ->
                e.userAction.actionIntent.intentSender
            else -> null
        }
    } catch (ex: Exception) {
        null
    }
}
