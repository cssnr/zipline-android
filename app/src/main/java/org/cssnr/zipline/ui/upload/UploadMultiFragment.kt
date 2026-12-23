package org.cssnr.zipline.ui.upload

import UploadOptions
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.setFragmentResultListener
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavOptions
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import kotlinx.coroutines.launch
import org.cssnr.zipline.R
import org.cssnr.zipline.api.ServerApi
import org.cssnr.zipline.api.ServerApi.UploadedFiles
import org.cssnr.zipline.databinding.FragmentUploadMultiBinding
import org.cssnr.zipline.ui.dialogs.FolderFragment
import org.cssnr.zipline.ui.dialogs.UploadOptionsDialog
import org.cssnr.zipline.ui.files.FilesViewModel
import org.cssnr.zipline.ui.showSnackbar

class UploadMultiFragment : Fragment() {

    private var _binding: FragmentUploadMultiBinding? = null
    private val binding get() = _binding!!

    private val viewModel: UploadViewModel by activityViewModels()
    private val filesViewModel: FilesViewModel by activityViewModels()

    private val navController by lazy { findNavController() }
    private val preferences by lazy { PreferenceManager.getDefaultSharedPreferences(requireContext()) }

    private lateinit var adapter: UploadMultiAdapter

    private var uploadButtonLabel: CharSequence? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        Log.d("Multi[onCreateView]", "savedInstanceState: ${savedInstanceState?.size()}")
        _binding = FragmentUploadMultiBinding.inflate(inflater, container, false)
        val root: View = binding.root
        return root
    }

    override fun onDestroyView() {
        Log.d("UploadMultiFragment", "onDestroyView")
        super.onDestroyView()
        _binding = null
    }

    override fun onStart() {
        super.onStart()
        Log.d("Multi[onStart]", "onStart - Hide UI")
        requireActivity().findViewById<BottomNavigationView>(R.id.bottom_nav).visibility = View.GONE
    }

    override fun onStop() {
        Log.d("Multi[onStop]", "onStop - Show UI")
        requireActivity().findViewById<BottomNavigationView>(R.id.bottom_nav).visibility =
            View.VISIBLE
        super.onStop()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        Log.d("Multi[onViewCreated]", "savedInstanceState: ${savedInstanceState?.size()}")
        Log.d("Multi[onViewCreated]", "arguments: $arguments")

        ViewCompat.setOnApplyWindowInsetsListener(binding.previewRecycler) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(top = bars.top, bottom = bars.bottom)
            //WindowInsetsCompat.CONSUMED
            insets
        }

        if (arguments?.getBoolean("optionsCleared") != true) {
            Log.i("Upload[onViewCreated]", "New Upload - null viewModel.uploadOptions")
            viewModel.uploadOptions.value = null
            arguments?.putBoolean("optionsCleared", true)
        }

        val ctx = requireContext()

        val savedUrl = preferences.getString("ziplineUrl", null)
        Log.d("Multi[onViewCreated]", "savedUrl: $savedUrl")
        val authToken = preferences.getString("ziplineToken", null)
        Log.d("Multi[onViewCreated]", "authToken: ${authToken?.take(24)}...")
        if (savedUrl.isNullOrEmpty() || authToken.isNullOrEmpty()) {
            Log.e("Multi[onViewCreated]", "savedUrl is null")
            ctx.showSnackbar("Missing URL!", true)
            navController.navigate(
                R.id.nav_item_login, null, NavOptions.Builder()
                    .setPopUpTo(navController.graph.id, true)
                    .build()
            )
            return
        }

        val fileUris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requireArguments().getParcelableArrayList("fileUris", Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            requireArguments().getParcelableArrayList("fileUris")
        }
        if (fileUris == null) {
            Log.w("Multi[onCreate]", "fileUris is null")
            return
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

        if (viewModel.selectedUris.value == null) {
            Log.i("Multi[onCreate]", "RESET SELECTED URIS TO ALL")
            viewModel.selectedUris.value = fileUris.toSet()
        } else {
            Log.i("Multi[onCreate]", "USE VIEW MODEL SELECTED URIS")
        }

        Log.d("Multi[onViewCreated]", "fileUris.size: ${fileUris.size}")
        val selectedUris = viewModel.selectedUris.value!!.toMutableSet()
        Log.d("Multi[onViewCreated]", "selectedUris.size: ${selectedUris.size}")

        if (!::adapter.isInitialized) {
            Log.i("Multi[onViewCreated]", "INITIALIZE NEW ADAPTER")
            adapter = UploadMultiAdapter(fileUris, selectedUris) { updated ->
                viewModel.selectedUris.value = updated
                binding.uploadButton.text =
                    resources.getQuantityString(R.plurals.upload_multi, updated.size, updated.size)
            }
        }

        val spanCount =
            if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) 2 else 4
        Log.i("Multi[onViewCreated]", "spanCount: $spanCount")

        val bottomPadding =
            if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT)
                resources.getDimensionPixelSize(R.dimen.recycler_bottom_port) else
                resources.getDimensionPixelSize(R.dimen.recycler_bottom_land)
        Log.d("Multi[onViewCreated]", "bottomPadding: $bottomPadding")

        binding.previewRecycler.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(
                outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State
            ) {
                val position = parent.getChildAdapterPosition(view)
                val itemCount = state.itemCount
                if (itemCount == 0 || position == RecyclerView.NO_POSITION) return

                val rowCount = (itemCount + spanCount - 1) / spanCount
                val itemRow = position / spanCount

                if (itemRow == rowCount - 1) {
                    outRect.bottom = bottomPadding
                }
            }
        })

        binding.previewRecycler.layoutManager = GridLayoutManager(ctx, spanCount)
        if (binding.previewRecycler.adapter == null) {
            binding.previewRecycler.adapter = adapter
        }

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
        uploadButtonLabel = resources.getQuantityString(
            R.plurals.upload_multi,
            selectedUris.size,
            selectedUris.size
        )
        binding.uploadButton.text = uploadButtonLabel
        binding.uploadButton.setOnClickListener {
            val currentUris = viewModel.selectedUris.value
            //Log.d("uploadButton", "currentUris: currentUris")
            Log.d("uploadButton", "currentUris.size: ${currentUris?.size}")
            if (currentUris.isNullOrEmpty()) {
                ctx.showSnackbar("No Files Selected!")
                return@setOnClickListener
            }
            ctx.processMultiUpload(currentUris)
        }
    }

    private fun Context.processMultiUpload(fileUris: Set<Uri>) {
        Log.d("processMultiUpload", "fileUris: $fileUris")
        Log.d("processMultiUpload", "fileUris.size: ${fileUris.size}")
        val preferences = PreferenceManager.getDefaultSharedPreferences(this)
        val savedUrl = preferences.getString("ziplineUrl", null)
        Log.d("processMultiUpload", "savedUrl: $savedUrl")
        val authToken = preferences.getString("ziplineToken", null)
        Log.d("processMultiUpload", "authToken: ${authToken?.take(24)}...")
        val shareUrl = preferences.getBoolean("share_after_upload", true)
        Log.d("processUpload", "shareUrl: $shareUrl")

        if (savedUrl == null || authToken == null) {
            // TODO: Show settings dialog here...
            Log.w("processMultiUpload", "Missing OR savedUrl/authToken")
            showSnackbar(getString(R.string.tst_no_url), true)
            logFileUpload(false, "URL or Token is null", true)
            return
        }
        showSnackbar("Uploading ${fileUris.size} Files...")

        val api = ServerApi(this)
        Log.d("processMultiUpload", "api: $api")
        val results: MutableList<UploadedFiles> = mutableListOf()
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
            } catch (e: Throwable) {
                e.printStackTrace()
                val msg = e.message ?: "Unknown Error"
                Log.i("processMultiUpload", "msg: $msg")
                logFileUpload(false, "Exception: $msg", true)
                showSnackbar(msg, true)
                return@launch
            }
            for (fileUri in fileUris) {
                Log.d("processMultiUpload", "fileUri: $fileUri")
                val fileName = getFileNameFromUri(this@processMultiUpload, fileUri)
                Log.d("processMultiUpload", "fileName: $fileName")
                try {
                    val inputStream = contentResolver.openInputStream(fileUri)
                    if (inputStream == null) {
                        Log.w("processMultiUpload", "inputStream is null")
                        continue
                    }
                    val response =
                        api.upload(fileName!!, inputStream, viewModel.uploadOptions.value!!)
                    Log.d("processMultiUpload", "response: $response")
                    if (response.isSuccessful) {
                        val uploadedFiles = response.body()
                        Log.d("processMultiUpload", "uploadedFiles: $uploadedFiles")
                        if (uploadedFiles != null) {
                            results.add(uploadedFiles)
                        }
                    } else {
                        // TODO: Collect errors to display to user...
                        val errMsg = "Error: ${response.code()}: ${response.message()}"
                        Log.w("processMultiUpload", "UPLOAD ERROR: $errMsg")
                        //AppLogs.d(this@processMultiUpload, "processMultiUpload - $errMsg")
                    }
                } catch (e: Throwable) {
                    e.printStackTrace()
                }
            }
            Log.d("processMultiUpload", "results: $results")
            Log.d("processMultiUpload", "results.size: ${results.size}")
            if (results.isEmpty()) {
                // TODO: Handle upload failures better...
                this@processMultiUpload.showSnackbar("All Uploads Failed!", true)
                logFileUpload(false, "All Uploads Failed", true)
                return@launch
            }
            filesViewModel.needsRefresh = true
            //val destUrl =
            //    if (results.size != 1) "${savedUrl}/dashboard/files/" else results.first().files.first().url
            //Log.d("processMultiUpload", "destUrl: $destUrl")

            val urls = results.flatMap { it.files }.joinToString("\n") { it.url }
            Log.d("processMultiUpload", "urls: \"${urls}\"")
            if (urls.isNotEmpty()) {
                copyToClipboard(urls)
            }

            val msg = if (urls.isNotEmpty()) {
                "Uploaded ${results.size} Files. URLs Copied."
            } else {
                "Uploaded ${results.size} Files."
            }
            this@processMultiUpload.showSnackbar(msg)
            val fcMsg = if (results.size == fileUris.size) null else "Some Files Failed to Upload"
            logFileUpload(true, fcMsg, true)
            if (shareUrl && urls.isNotEmpty()) {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, urls)
                }
                startActivity(Intent.createChooser(shareIntent, null))
            }
            val bundle = Bundle().apply { putString("url", "${savedUrl}/dashboard/files") }
            navController.navigate(
                R.id.nav_item_home, bundle, NavOptions.Builder()
                    .setPopUpTo(navController.graph.id, true)
                    .build()
            )
        }.invokeOnCompletion {
            _binding?.uploadButton?.post {
                setUploadingState(
                    _binding?.uploadButton,
                    _binding?.uploadProgress,
                    uploading = false,
                    label = uploadButtonLabel,
                )
            }
        }
    }
}
