package com.example.photoexif

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.photoexif.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var currentUri: Uri? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            // Даже если часть разрешений отклонена — галерея всё равно откроется
            openPicker()
        }

    private val pickLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                result.data?.data?.let {
                    currentUri = it
                    showImage()
                }
            }
        }

    private val editLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) showImage() // перезагрузка после сохранения
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnPick.setOnClickListener { requestPermissionsAndPick() }
        binding.btnEdit.setOnClickListener {
            currentUri?.let {
                editLauncher.launch(Intent(this, EditActivity::class.java).apply { data = it })
            }
        }

        savedInstanceState?.getString(KEY_URI)?.let {
            currentUri = Uri.parse(it)
            showImage()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        currentUri?.let { outState.putString(KEY_URI, it.toString()) }
    }

    private fun neededPermissions(): List<String> {
        val list = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            list += Manifest.permission.READ_MEDIA_IMAGES
        } else {
            list += Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (Build.VERSION.SDK_INT >= 29) list += Manifest.permission.ACCESS_MEDIA_LOCATION
        if (Build.VERSION.SDK_INT <= 28) list += Manifest.permission.WRITE_EXTERNAL_STORAGE
        return list
    }

    private fun requestPermissionsAndPick() {
        val missing = neededPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) openPicker() else permissionLauncher.launch(missing.toTypedArray())
    }

    private fun openPicker() {
        // setDataAndType, а не setType: setType() обнуляет data (URI коллекции MediaStore)
        val intent = Intent(Intent.ACTION_PICK).apply {
            setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
        }
        try {
            pickLauncher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.err_no_gallery, Toast.LENGTH_LONG).show()
        }
    }

    private fun showImage() {
        val uri = currentUri ?: return
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    ExifHelper.loadBitmap(this@MainActivity, uri) to ExifHelper.read(this@MainActivity, uri)
                }
            }
            loaded.onSuccess { (bitmap, exif) ->
                binding.imageView.setImageBitmap(bitmap)
                binding.tvExif.text = formatExif(exif)
                binding.btnEdit.isEnabled = ExifHelper.isWritable(this@MainActivity, uri)
            }.onFailure {
                Toast.makeText(this@MainActivity, R.string.err_read, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun formatExif(r: ExifResult): String {
        val empty = getString(R.string.empty_value)
        val v = r.values
        val sb = StringBuilder()
        sb.appendLine(getString(R.string.exif_header))
        sb.appendLine()
        sb.appendLine("${getString(R.string.tag_date)}: ${v.date ?: empty}")
        sb.appendLine("${getString(R.string.tag_lat)}: ${v.latitude?.let { String.format(Locale.US, "%.6f", it) } ?: empty}")
        sb.appendLine("${getString(R.string.tag_lon)}: ${v.longitude?.let { String.format(Locale.US, "%.6f", it) } ?: empty}")
        sb.appendLine("${getString(R.string.tag_make)}: ${v.make ?: empty}")
        sb.appendLine("${getString(R.string.tag_model)}: ${v.model ?: empty}")
        if (r.extras.isNotEmpty()) {
            sb.appendLine()
            r.extras.forEach { (k, value) -> sb.appendLine("$k: $value") }
        }
        if (currentUri?.let { ExifHelper.isWritable(this, it) } == false) {
            sb.appendLine()
            sb.appendLine(getString(R.string.err_format_unsupported))
        }
        return sb.toString().trimEnd()
    }

    companion object {
        private const val KEY_URI = "uri"
    }
}
