package org.cssnr.zipline.ui.upload

import UploadOptions
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.setFragmentResultListener
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavOptions
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import com.google.android.material.bottomnavigation.BottomNavigationView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cssnr.zipline.R
import org.cssnr.zipline.api.ServerApi
import org.cssnr.zipline.databinding.FragmentTextBinding
import org.cssnr.zipline.ui.dialogs.FolderFragment
import org.cssnr.zipline.ui.dialogs.UploadOptionsDialog
import org.cssnr.zipline.ui.files.FilesViewModel
import org.cssnr.zipline.ui.showSnackbar

class TextFragment : Fragment() {

    private var _binding: FragmentTextBinding? = null
    private val binding get() = _binding!!

    private val viewModel: UploadViewModel by activityViewModels()
    private val filesViewModel: FilesViewModel by activityViewModels()

    private val navController by lazy { findNavController() }
    private val preferences by lazy { PreferenceManager.getDefaultSharedPreferences(requireContext()) }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        Log.d("TextFragment", "onCreateView: $savedInstanceState")
        _binding = FragmentTextBinding.inflate(inflater, container, false)
        val root: View = binding.root
        return root
    }

    override fun onDestroyView() {
        Log.d("TextFragment", "onDestroyView")
        super.onDestroyView()
        _binding = null
    }

    override fun onStart() {
        super.onStart()
        Log.d("Text[onStart]", "onStart - Hide UI")
        requireActivity().findViewById<BottomNavigationView>(R.id.bottom_nav).visibility = View.GONE
    }

    override fun onStop() {
        Log.d("Text[onStop]", "onStop - Show UI")
        requireActivity().findViewById<BottomNavigationView>(R.id.bottom_nav).visibility =
            View.VISIBLE
        super.onStop()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        Log.d("Text[onViewCreated]", "savedInstanceState: $savedInstanceState")
        Log.d("Text[onViewCreated]", "arguments: $arguments")

        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            // NOTE: ime() is required since targetSdk 35+ / edge-to-edge, otherwise the
            //  keyboard covers content. maxOf avoids double-padding when both are visible.
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.updatePadding(top = bars.top, bottom = maxOf(bars.bottom, ime.bottom))
            insets
        }

        if (arguments?.getBoolean("optionsCleared") != true) {
            Log.i("Upload[onViewCreated]", "New Upload - null viewModel.uploadOptions")
            viewModel.uploadOptions.value = null
            arguments?.putBoolean("optionsCleared", true)
        }

        val ctx = requireContext()

        val savedUrl = preferences.getString("ziplineUrl", null)
        Log.d("Text[onViewCreated]", "savedUrl: $savedUrl")
        val authToken = preferences.getString("ziplineToken", null)
        Log.d("Text[onViewCreated]", "authToken: ${authToken?.take(24)}...")
        if (savedUrl.isNullOrEmpty() || authToken.isNullOrEmpty()) {
            Log.e("Text[onViewCreated]", "savedUrl is null")
            ctx.showSnackbar("Missing URL!", true)
            navController.navigate(
                R.id.nav_item_login, null, NavOptions.Builder()
                    .setPopUpTo(navController.graph.id, true)
                    .build()
            )
            return
        }

        val extraText = arguments?.getString("text")?.trim()
        Log.d("Text[onViewCreated]", "extraText: ${extraText?.take(100)}")

        if (extraText != null) {
            binding.textContent.setText(extraText)
        } else {
            binding.textContent.requestFocus()
            WindowCompat.getInsetsController(requireActivity().window, binding.textContent)
                .show(WindowInsetsCompat.Type.ime())
        }

        // Set Initial UploadOptions
        if (viewModel.uploadOptions.value == null) {
            viewModel.uploadOptions.value = UploadOptions(
                folderId = preferences.getString("file_folder_id", null),
                deletesAt = preferences.getString("file_deletes_at", null),
                compression = preferences.getInt("file_compression", 0),
            )
        }
        Log.i("Upload[onViewCreated]", "uploadOptions: ${viewModel.uploadOptions.value}")

        // Upload Options Button
        binding.uploadOptions.setOnClickListener {
            setFragmentResultListener("upload_options_result") { _, bundle ->
                Log.i("uploadOptions", "bundle: $bundle")
                val filePassword = bundle.getString("filePassword")
                val deletesAt = bundle.getString("deletesAt")
                val maxViews = bundle.getInt("maxViews")
                val compression = bundle.getInt("compression")
                Log.d("uploadOptions", "filePassword: $filePassword")
                Log.d("uploadOptions", "deletesAt: $deletesAt")
                Log.d("uploadOptions", "maxViews: $maxViews")
                Log.d("uploadOptions", "compression: $compression")
                viewModel.uploadOptions.value?.password = filePassword
                viewModel.uploadOptions.value?.deletesAt = deletesAt
                viewModel.uploadOptions.value?.maxViews = if (maxViews == 0) null else maxViews
                viewModel.uploadOptions.value?.compression = compression
            }
            val uploadOptionsDialog =
                UploadOptionsDialog.newInstance(viewModel.uploadOptions.value!!)
            uploadOptionsDialog.show(parentFragmentManager, "UploadOptions")
        }

        // Options Button
        binding.optionsButton.setOnClickListener {
            Log.d("optionsButton", "setOnClickListener")
            navController.navigate(
                R.id.nav_item_settings,
                Bundle().apply { putBoolean("hide_bottom_nav", true) })
        }

        // Share Button
        binding.shareButton.setOnClickListener {
            Log.d("shareButton", "setOnClickListener")
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, binding.textContent.text)
            }
            startActivity(Intent.createChooser(shareIntent, null))
        }

        // Folder Button
        binding.folderButton.setOnClickListener {
            Log.d("folderButton", "setOnClickListener")
            setFragmentResultListener("folder_fragment_result") { _, bundle ->
                val folderId = bundle.getString("folderId")
                val folderName = bundle.getString("folderName")
                Log.d("folderButton", "folderId: $folderId")
                Log.d("folderButton", "folderName: $folderName")
                viewModel.uploadOptions.value?.folderId = folderId ?: ""
            }

            Log.i("folderButton", "folderId: ${viewModel.uploadOptions.value?.folderId}")

            lifecycleScope.launch {
                val folderFragment = FolderFragment()
                // NOTE: Not setting uploadOptions here. DUPLICATION: upload, uploadMulti, text
                folderFragment.setFolderData(ctx, viewModel.uploadOptions.value?.folderId)
                folderFragment.show(parentFragmentManager, "FolderFragment")
            }
        }

        // Upload Button
        binding.uploadButton.setOnClickListener {
            val finalText = binding.textContent.text.toString().trim()
            Log.d("uploadButton", "finalText: $finalText")
            if (finalText.isEmpty()) {
                binding.textContent.error = "Text is Required"
                binding.textContent.requestFocus()
                return@setOnClickListener
            }
            val fileNameInput = binding.vanityName.text.toString().trim()
            Log.d("uploadButton", "fileNameInput: $fileNameInput")
            val fileName = when {
                fileNameInput.isEmpty() -> "paste.txt" // TODO: Add Default Name Option...
                !fileNameInput.contains('.') -> "${fileNameInput}.txt"
                else -> fileNameInput
            }
            Log.d("uploadButton", "fileName: $fileName")
            ctx.processUpload(finalText, fileName)
        }
    }

    // TODO: DUPLICATION: UploadFragment.processUpload
    private fun Context.processUpload(textContent: String, fileName: String) {
        Log.d("processUpload", "textContent: $textContent")
        Log.d("processUpload", "fileName: $fileName")

        val preferences = PreferenceManager.getDefaultSharedPreferences(this)
        val savedUrl = preferences.getString("ziplineUrl", null)
        Log.d("processUpload", "savedUrl: $savedUrl")
        val authToken = preferences.getString("ziplineToken", null)
        Log.d("processUpload", "authToken: ${authToken?.take(24)}...")
        val shareUrl = preferences.getBoolean("share_after_upload", true)
        Log.d("processShort", "shareUrl: $shareUrl")

        if (savedUrl == null || authToken == null) {
            // TODO: Show settings dialog here...
            Log.w("processUpload", "Missing OR savedUrl/authToken/fileName")
            showSnackbar(getString(R.string.tst_no_url), true)
            return
        }
        val inputStream = textContent.byteInputStream()
        val api = ServerApi(this)
        Log.d("processUpload", "api: $api")
        showSnackbar(getString(R.string.tst_uploading_file))
        lifecycleScope.launch {
            setUploadingState(
                binding.uploadButton,
                binding.uploadProgress,
                uploading = true,
                label = getString(R.string.tst_uploading_file),
            )
            try {
                if (!api.validateAuth()) {
                    showSnackbar("Authentication failed!", true)
                    return@launch
                }
                // TODO: Implement editRequest
                val response = api.upload(fileName, inputStream, viewModel.uploadOptions.value!!)
                Log.d("processUpload", "response: $response")
                if (response.isSuccessful) {
                    val uploadResponse = response.body()
                    Log.d("processUpload", "uploadResponse: $uploadResponse")
                    withContext(Dispatchers.Main) {
                        if (uploadResponse != null) {
                            logFileUpload(true, "Text Upload")
                            filesViewModel.needsRefresh = true
                            this@processUpload.copyToClipboard(uploadResponse.files.first().url)
                            this@processUpload.showSnackbar("Copied URL to Clipboard.")
                            val bundle = Bundle().apply {
                                putString(
                                    "url",
                                    uploadResponse.files.first().url
                                )
                            }
                            navController.navigate(
                                R.id.nav_item_home, bundle, NavOptions.Builder()
                                    .setPopUpTo(navController.graph.id, true)
                                    .build()
                            )
                        } else {
                            Log.w("processUpload", "uploadResponse is null")
                            val msg = "Unknown Response!"
                            this@processUpload.showSnackbar(msg, true)
                        }
                    }
                } else {
                    val msg = "Error: ${response.code()}: ${response.message()}"
                    Log.w("processUpload", "Error: $msg")
                    withContext(Dispatchers.Main) {
                        this@processUpload.showSnackbar(msg, true)
                    }
                }
            } catch (e: Throwable) {
                e.printStackTrace()
                val msg = e.message ?: "Unknown Error!"
                Log.i("processUpload", "msg: $msg")
                withContext(Dispatchers.Main) {
                    this@processUpload.showSnackbar(msg, true)
                }
            }
        }.invokeOnCompletion {
            _binding?.uploadButton?.post {
                setUploadingState(
                    _binding?.uploadButton,
                    _binding?.uploadProgress,
                    uploading = false,
                    label = "Upload Text",
                )
            }
        }
    }
}
