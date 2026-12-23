package org.cssnr.zipline.ui.files

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.CookieManager
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.integration.okhttp3.OkHttpUrlLoader
import com.bumptech.glide.load.model.GlideUrl
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.cssnr.zipline.MainActivity
import org.cssnr.zipline.R
import org.cssnr.zipline.api.ServerApi
import org.cssnr.zipline.api.ServerApi.FileResponse
import org.cssnr.zipline.api.ServerApi.FilesTransaction
import org.cssnr.zipline.databinding.FragmentFilesBinding
import org.cssnr.zipline.ui.setup.showTapTargets
import org.cssnr.zipline.ui.showSnackbar
import java.io.InputStream

class FilesFragment : Fragment() {

    private var _binding: FragmentFilesBinding? = null
    private val binding get() = _binding!!

    private val viewModel: FilesViewModel by activityViewModels()

    private var atEnd = false
    private var errorCount = 0
    private var isMetered = false

    private lateinit var api: ServerApi
    private lateinit var filesAdapter: FilesViewAdapter
    private lateinit var downloadManager: DownloadManager

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        Log.d("File[onCreateView]", "savedInstanceState: ${savedInstanceState?.size()}")

        //enterTransition = Slide(Gravity.END)
        //returnTransition = Slide(Gravity.END)

        _binding = FragmentFilesBinding.inflate(inflater, container, false)
        val root: View = binding.root
        return root
    }

    override fun onDestroyView() {
        Log.d("File[onDestroyView]", "ON DESTROY")
        super.onDestroyView()
        _binding = null
    }

    override fun onPause() {
        Log.d("File[onPause]", "ON PAUSE")
        _binding?.refreshLayout?.isRefreshing = false
        super.onPause()
    }

    override fun onResume() {
        Log.d("File[onResume]", "ON RESUME")
        super.onResume()
        checkMetered()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        //Log.d("File[onViewCreated]", "savedInstanceState: ${savedInstanceState?.size()}")

        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            Log.d("ViewCompat", "top: ${bars.top}")
            v.updatePadding(top = bars.top)
            insets
        }

        val ctx = requireContext()

        Log.d("File[onViewCreated]", "DELAY: postponeEnterTransition")
        postponeEnterTransition()
        binding.filesRecyclerView.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    binding.filesRecyclerView.viewTreeObserver.removeOnPreDrawListener(this)
                    Log.d("File[onPreDraw]", "BEGIN: startPostponedEnterTransition")
                    startPostponedEnterTransition()
                    return true
                }
            }
        )

        val preferences = PreferenceManager.getDefaultSharedPreferences(ctx)
        val savedUrl = preferences.getString("ziplineUrl", "").toString()
        //Log.d("File[onViewCreated]", "savedUrl: $savedUrl")
        val authToken = preferences.getString("ziplineToken", "")
        //Log.d("File[onViewCreated]", "authToken: ${authToken?.take(24)}...")
        val perPage = preferences.getInt("files_per_page", 25)
        //Log.d("File[onViewCreated]", "perPage: $perPage")
        val previewMetered = preferences.getBoolean("file_preview_metered", false)
        //Log.d("File[checkMetered]", "previewMetered: $previewMetered")

        if (authToken.isNullOrEmpty()) {
            Log.w("File[onViewCreated]", "NO AUTH TOKEN")
            ctx.showSnackbar("Missing Auth Token!", true)
            return
        }

        if (arguments?.getBoolean("isFirstRun", false) == true) {
            Log.i("onStart", "FIRST RUN ARGUMENT DETECTED")
            arguments?.remove("isFirstRun")
            //requireActivity().showTapTargets(view)
            requireActivity().showTapTargets()
        }

        viewModel.setUrl(savedUrl)

        api = ServerApi(ctx, savedUrl)
        checkMetered(previewMetered) // Set isMetered

        val versionName = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        val userAgent = "${ctx.packageName}/${versionName}"

//        val cookie = CookieManager.getInstance().getCookie(savedUrl)
        val cookie =
            if (savedUrl.isNotEmpty()) CookieManager.getInstance().getCookie(savedUrl) else null
        val okHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val builder = chain.request().newBuilder()
                    .header("User-Agent", userAgent)
                if (cookie != null) {
                    builder.addHeader("Cookie", cookie)
                }
                chain.proceed(builder.build())
            }
            .build()
        val okHttpUrlLoader = OkHttpUrlLoader.Factory(okHttpClient)
        Glide.get(ctx).registry.replace(
            GlideUrl::class.java,
            InputStream::class.java,
            okHttpUrlLoader
        )

        if (!::filesAdapter.isInitialized) {
            Log.i("File[onViewCreated]", "INITIALIZE ADAPTER isMetered: $isMetered")
            val selected = viewModel.selected.value?.toMutableSet() ?: mutableSetOf()
            Log.d("File[onViewCreated]", "viewModel.selected -> selected.size: ${selected.size}")
            filesAdapter = FilesViewAdapter(
                ctx,
                mutableListOf(),
                selected,
                savedUrl,
                isMetered,
                object : OnFileItemClickListener {
                    override fun onSelect(list: MutableSet<Int>) {
                        Log.d("OnFileItemClickListener", "onSelect: $list")
                        viewModel.selected.value = list
                    }

                    override fun onMenuClick(file: FileResponse, anchor: View) {
                        Log.d("OnFileItemClickListener", "onMenuClick: $file")
                        val bottomSheet = FilesBottomSheet()
                        viewModel.activeFile.value = file
                        bottomSheet.show(parentFragmentManager, bottomSheet.tag)
                    }

                    override fun onPreview(file: FileResponse) {
                        Log.d("OnFileItemClickListener", "onPreview: $file")
                        viewModel.activeFile.value = file
                        val navController = findNavController()
                        // NOTE: Prevent double navigation
                        if (navController.currentDestination?.id == R.id.nav_item_files) {
                            navController.navigate(R.id.nav_item_files_action_preview)
                        }

                    }
                }
            )
        }

        fun updateCheckButton() {
            val selectedSize = viewModel.selected.value?.size ?: 0
            val filesSize = viewModel.filesData.value?.size ?: 0
            binding.filesTotalText.text =
                resources.getQuantityString(R.plurals.files_total, filesSize, filesSize)
            binding.filesSelectedText.text =
                resources.getQuantityString(
                    R.plurals.files_selected_total,
                    filesSize,
                    selectedSize,
                    filesSize
                )
            if (selectedSize == filesSize) {
                //Log.i("filesData[updateCheckButton]", "ALL SELECTED")
                binding.filesSelectAll.setImageResource(R.drawable.md_check_box_24px)
            } else {
                //Log.i("filesData[updateCheckButton]", "NOT ALL SELECTED")
                binding.filesSelectAll.setImageResource(R.drawable.md_check_box_outline_blank_24px)
            }
        }

        Log.d("File[onViewCreated]", "viewModel.selectedUris.value: ${viewModel.selected.value}")
        if (!viewModel.selected.value.isNullOrEmpty()) {
            Log.d(
                "File[onViewCreated]",
                "viewModel.selectedUris.value: ${viewModel.selected.value}"
            )
            binding.filesSelectedHeader.visibility = View.VISIBLE
            Log.i("updateCheckButton", "DEBUG 1 - updateCheckButton")
            updateCheckButton()
        }

        binding.filesRecyclerView.layoutManager = LinearLayoutManager(ctx)
        binding.filesRecyclerView.adapter = filesAdapter

        Log.d("File[onViewCreated]", "filesAdapter.itemCount: ${filesAdapter.itemCount}")
        Log.d("File[onViewCreated]", "viewModel.filesData: ${viewModel.filesData.value?.size}")

        val needsRefresh = viewModel.needsRefresh
        if (needsRefresh) {
            Log.i("File[onViewCreated]", "needsRefresh=true - clearing flag")
            viewModel.needsRefresh = false
        }

        if (needsRefresh) {
            Log.i("File[onViewCreated]", "CACHE DIRTY - refreshing files")
            viewModel.selected.value = mutableSetOf()
            filesAdapter.selected.clear()
            binding.loadingSpinner.visibility = View.VISIBLE
            lifecycleScope.launch { getFiles(perPage, reset = true) }
        } else if (!viewModel.filesData.value.isNullOrEmpty() && filesAdapter.itemCount == 0) {
            Log.i("File[onViewCreated]", "LOAD FROM CACHE")
            filesAdapter.addData(viewModel.filesData.value!!)
            binding.loadingSpinner.visibility = View.GONE
        } else if (viewModel.filesData.value.isNullOrEmpty()) {
            lifecycleScope.launch { getFiles(perPage) }
        } else {
            Log.i("File[onViewCreated]", "ALREADY LOADED")
            binding.loadingSpinner.visibility = View.GONE
        }

        viewModel.filesData.observe(viewLifecycleOwner) { list ->
            if (list != null) {
                Log.d("filesData[observe]", "list: ${list.size}")
                Log.i("updateCheckButton", "DEBUG 2 - updateCheckButton")
                updateCheckButton()
            }
        }
        viewModel.selected.observe(viewLifecycleOwner) { selected ->
            Log.d("selected[observe]", "selected.size: ${selected?.size}")
            //viewModel.selected.value = selected
            if (selected.isNotEmpty()) {
                binding.filesSelectedHeader.visibility = View.VISIBLE
            } else {
                binding.filesSelectedHeader.visibility = View.GONE
            }
            //binding.filesSelectedText.text = getString(R.string.files_selected, selected.size)
            Log.i("updateCheckButton", "DEBUG 3 - updateCheckButton")
            updateCheckButton()
        }
        viewModel.atEnd.observe(viewLifecycleOwner) {
            Log.d("atEnd[observe]", "atEnd: $atEnd")
            atEnd = it ?: false
        }

        //binding.refreshLayout.isEnabled = false

        binding.filesRecyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (!rv.canScrollVertically(1)) {
                    Log.d("File[onScrolled]", "atEnd: $atEnd")
                    if (!atEnd) {
                        Log.d("File[onScrolled]", "loadingSpinner: View.VISIBLE")
                        binding.loadingSpinner.visibility = View.VISIBLE
                        Log.i("File[onScrolled]", "2 - getFiles: ON SCROLL")
                        lifecycleScope.launch {
                            getFiles(perPage)
                        }
                    } else {
                        Log.d("File[onScrolled]", "AT END - NOTHING TO DO")
                    }
                }

                //// Only Enable Refresh Layout when At Top
                //if (!rv.canScrollVertically(-1) && rv.scrollState != RecyclerView.SCROLL_STATE_IDLE) {
                //    Log.i("File[onScrolled]", "REFRESH: ON")
                //    binding.refreshLayout.isEnabled = true
                //} else if (binding.refreshLayout.isEnabled) {
                //    Log.i("File[onScrolled]", "REFRESH: OFF")
                //    binding.refreshLayout.isEnabled = false
                //}
            }
        })

        // Setup refresh listener which triggers new data loading
        binding.refreshLayout.setOnRefreshListener {
            Log.d("File[refreshLayout]", "onRefresh")
            lifecycleScope.launch {
                Log.d("File[refreshLayout]", "START")

                _binding?.let {
                    Log.d("File[refreshLayout]", "Binding is valid, starting refresh logic")
                    viewModel.selected.value = mutableSetOf()
                    filesAdapter.selected.clear()
                    Log.i("File[refreshLayout]", "Fetching files on refresh")
                    getFiles(perPage, true)
                    it.refreshLayout.isRefreshing = false

                    it.refreshBanner.post {
                        Log.d("File[refreshLayout]", "Animating refresh banner fade-in")
                        it.refreshBanner.translationY = -it.refreshBanner.height.toFloat()
                        it.refreshBanner.visibility = View.VISIBLE
                        it.refreshBanner.animate()
                            .alpha(1f)
                            .translationY(0f)
                            .setDuration(400)
                            .start()
                    }

                    Handler(Looper.getMainLooper()).postDelayed({
                        Log.d("File[refreshLayout]", "Animating refresh banner fade-out")
                        it.refreshBanner.animate()
                            .alpha(0f)
                            .translationY(-it.refreshBanner.height.toFloat())
                            .setDuration(400)
                            .withEndAction { it.refreshBanner.visibility = View.GONE }
                            .start()
                    }, 1600)
                }
            }
        }

        val filesSelectAll: (View) -> Unit = { _ ->
            val totalSize = viewModel.filesData.value?.size ?: 0
            Log.d("File[filesSelectAll]", "totalSize: $totalSize")
            val currentSelected = viewModel.selected.value?.toSet()
            Log.d("File[filesSelectAll]", "currentSelected: $currentSelected")
            if (currentSelected.isNullOrEmpty() || currentSelected.size < totalSize) {
                Log.i("File[filesSelectAll]", "SELECT ALL")
                Log.d("File[filesSelectAll]", "size: ${viewModel.selected.value?.size}")
                binding.filesSelectedHeader.visibility = View.VISIBLE
                val positionIds: MutableSet<Int> =
                    viewModel.filesData.value?.indices?.toMutableSet() ?: mutableSetOf()
                Log.d("deleteId[observe]", "positionIds: $positionIds")
                viewModel.selected.value = positionIds
                filesAdapter.selected.addAll(viewModel.selected.value!!)
                Log.d("File[filesSelectAll]", "size: ${viewModel.selected.value?.size}")
                //binding.filesSelectedText.text =
                //    getString(R.string.files_selected, viewModel.selected.value?.size)
                Log.i("updateCheckButton", "DEBUG 4 - updateCheckButton")
                updateCheckButton()

                if (positionIds.isNotEmpty()) {
                    //val first = positionIds.first()
                    //Log.d("File[filesSelectAll]", "first: $first ")
                    val last = positionIds.size
                    Log.d("File[filesSelectAll]", "last: $last")
                    filesAdapter.notifyItemRangeChanged(0, positionIds.size)
                    //filesAdapter.notifyItemRangeChanged(first, last - first + 1)
                }
            } else {
                Log.i("File[filesSelectAll]", "UNSELECT ALL")
                viewModel.selected.value = mutableSetOf()
                filesAdapter.selected.clear()
                Log.d(
                    "File[filesSelectAll]",
                    "viewModel.selected.value.size: ${viewModel.selected.value?.size}"
                )
                binding.filesSelectedHeader.visibility = View.GONE

                Log.d("File[filesSelectAll]", "currentSelected: $currentSelected")
                currentSelected.forEach { position ->
                    Log.d("File[filesSelectAll]", "position: $position")
                    filesAdapter.notifyItemChanged(position)
                }
                Log.d("File[filesSelectAll]", "currentSelected: $currentSelected")
            }
        }

        binding.filesSelectAll.setOnClickListener(filesSelectAll)
        //binding.filesDeselect.setOnClickListener(filesSelectAll)

        binding.deleteAllButton.setOnClickListener {
            Log.d("File[deleteAllButton]", "viewModel.selected.value: ${viewModel.selected.value}")
            if (viewModel.selected.value.isNullOrEmpty()) return@setOnClickListener
            val positions = viewModel.selected.value!!.toList()
            Log.d("File[deleteAllButton]", "positions: $positions")
            val data = viewModel.filesData.value!!.toList()
            Log.d("File[deleteAllButton]", "data.size: ${data.size}")
            val selectedPositions: List<Int> = viewModel.selected.value!!.toList()
            Log.d("File[deleteAllButton]", "selectedPositions: $selectedPositions")
            val ids: List<String> = selectedPositions.map { index -> data[index].id }
            Log.d("File[deleteAllButton]", "ids: $ids")
            fun callback() {
                Log.d("File[deleteAllButton]", "callback: $selectedPositions")
                filesAdapter.deleteIds(selectedPositions)
                val s = if (selectedPositions.size > 1) "s" else ""
                val message = "Deleted ${selectedPositions.size} File${s}."
                ctx.showSnackbar(message)
                viewModel.selected.value = mutableSetOf()
            }
            ctx.deleteConfirmDialog(ids, ::callback)
        }

        downloadManager = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

        binding.downloadAllButton.setOnClickListener {
            if (viewModel.selected.value.isNullOrEmpty()) return@setOnClickListener
            val filesData = viewModel.filesData.value!!.toList()
            val positions: List<Int> = viewModel.selected.value!!.toList()
            Log.d("File[downloadAllButton]", "positions: $positions")
            fun callback() {
                //val fileUrls: List<String> = positions.map { index -> "${savedUrl}/raw/${data[index].name}" }
                //Log.d("File[callback]", "fileUrls: $fileUrls")
                lifecycleScope.launch {
                    for (pos in positions) {
                        val data = filesData[pos]
                        Log.d("File[callback]", "data: $data")
                        val request = getDownloadRequest(savedUrl, data)
                        val downloadId = downloadManager.enqueue(request)
                        Log.d("downloadButton", "Download ID: $downloadId")
                    }
                }
            }
            ctx.downloadConfirmDialog(positions, ::callback)
        }

        binding.favoriteAllButton.setOnClickListener {
            Log.d(
                "File[favoriteAllButton]",
                "viewModel.selected.value: ${viewModel.selected.value}"
            )
            if (viewModel.selected.value.isNullOrEmpty()) return@setOnClickListener
            val positions = viewModel.selected.value!!.toList()
            Log.d("File[favoriteAllButton]", "positions: $positions")
            val data = viewModel.filesData.value!!.toList()
            Log.d("File[favoriteAllButton]", "data.size: ${data.size}")
            val selectedPositions: List<Int> = viewModel.selected.value!!.toList()
            Log.d("File[favoriteAllButton]", "selectedPositions: $selectedPositions")
            val ids: List<String> = selectedPositions.map { index -> data[index].id }
            Log.d("File[favoriteAllButton]", "ids: $ids")
            fun callback(result: Boolean) {
                Log.d("File[favoriteAllButton]", "callback: $result - $selectedPositions")
                // TODO: Create method to update viewModel.filesData and viewModel.filesData
                val currentList = viewModel.filesData.value!!.toMutableList()
                for (position in selectedPositions) {
                    val item = currentList[position]
                    currentList[position] = item.copy(favorite = result)
                }
                viewModel.filesData.value = currentList
                filesAdapter.updateFavorite(selectedPositions, result)
                val s = if (selectedPositions.size > 1) "s" else ""
                val message = if (result) {
                    "Added ${selectedPositions.size} File$s to Favorites."
                } else {
                    "Removed ${selectedPositions.size} File$s from Favorites."
                }
                ctx.showSnackbar(message)
            }
            ctx.favoriteConfirmDialog(ids, selectedPositions, ::callback)
        }

        //binding.expireAllButton.setOnClickListener {
        //    Log.d("File[expireAllButton]", "viewModel.selected.value: ${viewModel.selected.value}")
        //    fun callback(newExpr: String) {
        //        Log.d("File[expireAllButton]", "callback: ${viewModel.selected.value}")
        //        for (index in viewModel.selected.value!!) {
        //            val file = viewModel.filesData.value?.get(index)
        //            file?.expr = newExpr
        //        }
        //        filesAdapter.notifyIdsUpdated(viewModel.selected.value!!.toList())
        //    }
        //
        //    val fileIds = getFileIds(viewModel.selected.value!!.toList())
        //    Log.d("File[expireAllButton]", "fileIds: $fileIds")
        //    ctx.showExpireDialog(fileIds, ::callback)
        //}

        //binding.albumAllButton.setOnClickListener {
        //    Log.d("File[albumAllButton]", "viewModel.selected.value: ${viewModel.selected.value}")
        //    setFragmentResultListener("albums_result") { _, bundle ->
        //        val albums = bundle.getIntegerArrayList("albums")
        //        Log.d("File[fragmentResultListener]", "albums: $albums")
        //        for (index in viewModel.selected.value!!) {
        //            val file = viewModel.filesData.value?.get(index)
        //            file?.albums = albums!!
        //        }
        //        // TODO: Look into notifyIdsUpdated and determine if it should be NUKED!!!
        //        filesAdapter.notifyIdsUpdated(viewModel.selected.value!!.toList())
        //    }
        //    lifecycleScope.launch {
        //        val dao = AlbumDatabase.getInstance(ctx, savedUrl).albumDao()
        //        val albums = withContext(Dispatchers.IO) { dao.getAll() }
        //        Log.d("File[lifecycleScope]", "albums: $albums")
        //        val albumFragment = AlbumFragment()
        //        val fileIds = getFileIds(viewModel.selected.value!!.toList())
        //        Log.d("File[lifecycleScope]", "fileIds: $fileIds")
        //        albumFragment.setAlbumData(albums, fileIds, emptyList())
        //        albumFragment.show(parentFragmentManager, "AlbumFragment")
        //    }
        //}

        // Monitor viewModel.deleteId for changes and attempt to filesAdapter.deleteById the ID
        viewModel.deleteId.observe(viewLifecycleOwner) { fileId ->
            Log.d("deleteId[observe]", "fileId: $fileId")
            if (fileId != null) {
                filesAdapter.deleteById(fileId)
                viewModel.selected.value = mutableSetOf()
            }
        }

        // Monitor viewModel.editRequest for changes and do something...
        viewModel.editRequest.observe(viewLifecycleOwner) { editRequest ->
            Log.d("editRequest[observe]", "editRequest: $editRequest")
            if (editRequest != null) {
                filesAdapter.editById(editRequest)
            }
        }

        //// TODO: Avoid using this...
        //// Monitor viewModel.updateRequest for changes and do something...
        //viewModel.updateRequest.observe(viewLifecycleOwner) { updateRequest ->
        //    Log.d("updateRequest[observe]", "updateRequest: $updateRequest")
        //    for (pos in updateRequest) {
        //        filesAdapter.notifyItemChanged(pos)
        //    }
        //}

        binding.uploadFiles.setOnClickListener {
            Log.d("uploadFiles", "setOnClickListener")
            (requireActivity() as MainActivity).launchFilePicker()
            //val navView = requireActivity().findViewById<NavigationView>(R.id.nav_view)
            //val menuItem = navView.menu.findItem(R.id.nav_item_upload)
            //NavigationUI.onNavDestinationSelected(menuItem, findNavController())
        }

        binding.textFiles.setOnClickListener {
            Log.d("textFiles", "setOnClickListener")
            (requireActivity() as MainActivity).openTextUpload()
        }

        binding.downloadManager.setOnClickListener {
            Log.d("downloadManager", "setOnClickListener")
            try {
                startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
            } catch (e: ActivityNotFoundException) {
                Log.e("downloadManager", "No activity found to handle ACTION_VIEW_DOWNLOADS", e)
                ctx.showSnackbar("Downloads App Unavailable!", true)
            }
        }
    }

    //fun getFileIds(positions: List<Int>): List<Int> {
    //    Log.d("File[getFileIds]", "positions: $positions")
    //    val data = viewModel.filesData.value!!.toList()
    //    Log.d("File[getFileIds]", "data.size: ${data.size}")
    //    val ids: List<Int> = positions.map { index -> data[index].id }
    //    Log.d("File[getFileIds]", "ids: $ids")
    //    return ids
    //}

    suspend fun getFiles(perPage: Int, reset: Boolean = false) {
        try {
            if (reset) {
                viewModel.currentPage.value = 1
                atEnd = false
            }
            Log.d("getFiles", "currentPage: ${viewModel.currentPage.value}")
            val files = api.files(viewModel.currentPage.value!!, perPage)
            viewModel.currentPage.value = viewModel.currentPage.value?.plus(1)
            Log.d("getFiles", "files.count: ${files?.count()}")
            if (files != null) {
                filesAdapter.addData(files, reset)
                viewModel.filesData.value = filesAdapter.getData()
                if (files.count() < perPage) {
                    Log.i("getFiles", "LESS THAN $perPage - SET AT END")
                    atEnd = true
                    viewModel.atEnd.value = atEnd
                }
            } else {
                Log.i("getFiles", "NO DATA RETURNED - SET AT END")
                atEnd = true
                viewModel.atEnd.value = atEnd
            }

        } catch (e: Throwable) {
            Log.e("getFiles", "Exception: $e")
            errorCount += 1
            val msg = e.message ?: "Exception Fetching Files"
            withContext(Dispatchers.Main) {
                requireContext().showSnackbar(msg, true)
            }
        }
        Log.d("loadingSpinner", "loadingSpinner: View.GONE")
        _binding?.loadingSpinner?.visibility = View.GONE
        if (errorCount > 5) {
            atEnd = true
            viewModel.atEnd.value = atEnd
            val msg = "Recieved $errorCount Errors. Aborting!"
            withContext(Dispatchers.Main) {
                requireContext().showSnackbar(msg, true)
            }
        }
    }

    private fun checkMetered(metered: Boolean? = null) {
        Log.d("File[checkMetered]", "checkMetered")
        val previewMetered = if (metered != null) {
            metered
        } else {
            val preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
            preferences.getBoolean("file_preview_metered", false)
        }
        Log.d("File[checkMetered]", "previewMetered: $previewMetered")
        val connectivityManager =
            requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        Log.d("File[checkMetered]", "METERED: ${connectivityManager.isActiveNetworkMetered}")
        isMetered = if (previewMetered) false else connectivityManager.isActiveNetworkMetered
        Log.d("File[checkMetered]", "isMetered: $isMetered")

        if (::filesAdapter.isInitialized) {
            filesAdapter.isMetered = isMetered
            Log.d("File[checkMetered]", "filesAdapter.isMetered: ${filesAdapter.isMetered}")
        }

        Log.d("File[checkMetered]", "viewModel.meterHidden.value: ${viewModel.meterHidden.value}")
        val displayMetered = if (viewModel.meterHidden.value == true) false else isMetered
        Log.d("File[checkMetered]", "displayMetered: $displayMetered")

        if (displayMetered && connectivityManager.isActiveNetworkMetered) {
            binding.meteredText.visibility = View.VISIBLE
            binding.meteredText.setOnClickListener {
                // TODO: The recycler view does not slide until after this animation completes...
                //binding.meteredText.visibility = View.GONE
                viewModel.meterHidden.value = true
                binding.meteredText.animate()
                    .translationY(-binding.meteredText.height.toFloat())
                    .alpha(0f)
                    .setDuration(300)
                    .withEndAction {
                        binding.meteredText.visibility = View.GONE
                    }
                    .start()
            }
        } else {
            binding.meteredText.visibility = View.GONE
        }
    }
}

private fun Context.deleteConfirmDialog(
    fileIds: List<String>,
    callback: () -> Unit,
) {
    // TODO: Refactor this function to not use a callback or not exist at all...
    Log.d("deleteConfirmDialog", "fileIds: $fileIds")
    val count = fileIds.count()
    val s = if (count > 1) "s" else ""
    MaterialAlertDialogBuilder(this, R.style.AlertDialogTheme)
        .setTitle("Delete $count File${s}")
        .setIcon(R.drawable.md_delete_24px)
        .setMessage("This will permanently delete the file${s}!\nConfirm deleting $count file${s}?")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Delete $count File${s}") { _, _ ->
            Log.d("deleteConfirmDialog", "Delete Confirm: fileIds $fileIds")
            val api = ServerApi(this)
            CoroutineScope(Dispatchers.IO).launch {
                //val transaction = FilesTransaction(files = fileIds)
                val response = api.deleteMany(fileIds)
                Log.d("deleteConfirmDialog", "response: $response")
                if (response != null) {
                    withContext(Dispatchers.Main) { callback() }
                }
            }
        }
        .show()
}

private fun Context.downloadConfirmDialog(positions: List<Int>, callback: () -> Unit) {
    Log.d("downloadConfirmDialog", "positions: $positions")
    val count = positions.count()
    val s = if (count > 1) "s" else ""
    MaterialAlertDialogBuilder(this, R.style.AlertDialogTheme)
        .setTitle("Download $count File${s}")
        .setIcon(R.drawable.md_download_24px)
        .setMessage("Files are saved to the Downloads directory.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Download $count File${s}") { _, _ -> callback() }
        .show()
}

//private fun Context.favoriteConfirmDialog(
//    fileIds: List<String>,
//    selectedPositions: List<Int>,
//    callback: () -> Unit,
//) {
//    // TODO: Add option to Add to favorite or Remove to favorite...
//    Log.d("favoriteConfirmDialog", "fileIds: $fileIds - selectedPositions: $selectedPositions")
//    val count = fileIds.count()
//    val s = if (count > 1) "s" else ""
//    MaterialAlertDialogBuilder(this, R.style.AlertDialogTheme)
//        .setTitle("Favorite $count File${s}")
//        .setIcon(R.drawable.md_delete_24px)
//        .setMessage("Set all $count file${s} as favorite files?")
//        .setNegativeButton("Cancel", null)
//        .setPositiveButton("Favorite $count File${s}") { _, _ ->
//            Log.d("favoriteConfirmDialog", "Favorite Confirm: fileIds $fileIds")
//            val api = ServerApi(this)
//            CoroutineScope(Dispatchers.IO).launch {
//                //val transaction = FilesTransaction(files = fileIds)
//                val transaction = FilesTransaction(files = fileIds, favorite = true)
//                val response = api.editMany(transaction)
//                Log.d("favoriteConfirmDialog", "response: $response")
//                if (response != null) {
//                    Log.d("favoriteConfirmDialog", "callback()")
//                    withContext(Dispatchers.Main) { callback() }
//                }
//            }
//        }
//        .show()
//}

private fun Context.favoriteConfirmDialog(
    fileIds: List<String>,
    selectedPositions: List<Int>,
    callback: (result: Boolean) -> Unit,
) {
    Log.d("favoriteConfirmDialog", "fileIds: $fileIds - selectedPositions: $selectedPositions")
    val count = fileIds.count()
    val s = if (count > 1) "s" else ""
    MaterialAlertDialogBuilder(this, R.style.AlertDialogTheme)
        .setTitle("$count Selected File${s}")
        .setIcon(R.drawable.md_star_24px)
        .setMessage("Remove or Add $count file${s} from Favorites?")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Add") { _, _ ->
            handleFavoriteUpdate(fileIds, true, callback)
        }
        .setNeutralButton("Remove") { _, _ ->
            handleFavoriteUpdate(fileIds, false, callback)
        }
        .show()
}

private fun Context.handleFavoriteUpdate(
    fileIds: List<String>,
    favorite: Boolean,
    callback: (result: Boolean) -> Unit,
) {
    Log.d("favoriteConfirmDialog", "Favorite Confirm ($favorite): fileIds $fileIds")
    val api = ServerApi(this)
    CoroutineScope(Dispatchers.IO).launch {
        val transaction = FilesTransaction(files = fileIds, favorite = favorite)
        val response = api.editMany(transaction)
        Log.d("favoriteConfirmDialog", "response: $response")
        if (response != null) {
            Log.d("favoriteConfirmDialog", "callback()")
            withContext(Dispatchers.Main) { callback(favorite) }
        }
    }
}

//suspend fun Context.getAlbums(savedUrl: String) {
//    Log.d("getAlbums", "getAlbums: $savedUrl")
//    val api = ServerApi(this, savedUrl)
//    val response = api.albums()
//    Log.d("getAlbums", "response: $response")
//    if (response.isSuccessful) {
//        val dao: AlbumDao = AlbumDatabase.getInstance(this, savedUrl).albumDao()
//        val albumResponse = response.body()
//        Log.d("getAlbums", "albumResponse: $albumResponse")
//        if (albumResponse != null) {
//            dao.syncAlbums(albumResponse.albums)
//            //for (album in albumResponse.albums) {
//            //    Log.d("getAlbums", "album: $album")
//            //    val albumEntry = AlbumEntity(
//            //        id = album.id,
//            //        name = album.name,
//            //        password = album.password,
//            //        private = album.private,
//            //        info = album.info,
//            //        expr = album.expr,
//            //        date = album.date,
//            //        url = album.url,
//            //    )
//            //    Log.d("getAlbums", "albumEntry: $albumEntry")
//            //    dao.addOrUpdate(album = albumEntry)
//            //}
//            Log.d("getAlbums", "DONE")
//        }
//    }
//}
//
//fun Context.showExpireDialog(
//    fileIds: List<Int>,
//    callback: (newExpr: String) -> Unit,
//    currentValue: String? = null,
//) {
//    // TODO: Refactor this function to not use a callback or not exist at all...
//    Log.d("showExpireDialog", "$fileIds: $fileIds")
//
//    val layout = LinearLayout(this)
//    layout.orientation = LinearLayout.VERTICAL
//    layout.setPadding(10, 0, 10, 40)
//
//    val input = EditText(this)
//    input.inputType = android.text.InputType.TYPE_CLASS_TEXT
//    input.maxLines = 1
//    input.hint = "6mo"
//
//    if (currentValue != null) {
//        Log.d("showExpireDialog", "input.setText: currentValue: $currentValue")
//        input.setText(currentValue)
//        input.setSelection(0, currentValue.length)
//    }
//    input.requestFocus()
//    layout.addView(input)
//
//    val savedUrl =
//        this.getSharedPreferences("AppPreferences", MODE_PRIVATE).getString("ziplineUrl", "")
//            .toString()
//    MaterialAlertDialogBuilder(this, R.style.AlertDialogTheme)
//        .setView(layout)
//        .setTitle("Set Expiration")
//        .setIcon(R.drawable.md_timer_24)
//        .setMessage("Leave Blank for None")
//        .setNegativeButton("Cancel", null)
//        .setPositiveButton("Save") { _, _ ->
//            val newExpire = input.text.toString().trim()
//            Log.d("showExpireDialog", "newExpire: $newExpire")
//            val api = ServerApi(this, savedUrl)
//            CoroutineScope(Dispatchers.IO).launch {
//                val response =
//                    api.filesEdit(FilesEditRequest(ids = fileIds, expr = newExpire))
//                Log.d("showExpireDialog", "response: $response")
//                if (response.isSuccessful) {
//                    withContext(Dispatchers.Main) {
//                        callback(newExpire)
//                    }
//                } else {
//                    Log.w("showExpireDialog", "RESPONSE FAILURE")
//                }
//            }
//        }
//        .show()
//}


fun Context.openUrl(url: String) {
    val openIntent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(url.toUri(), "text/plain")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    this.startActivity(Intent.createChooser(openIntent, null))
}

fun Context.shareUrl(url: String) {
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, url)
    }
    this.startActivity(Intent.createChooser(shareIntent, null))
}


fun isGlideMime(mimeType: String): Boolean {
    return when (mimeType.lowercase()) {
        "image/jpeg",
        "image/png",
        "image/gif",
        "image/webp",
        "image/heif",
            -> true

        else -> false
    }
}

fun isCodeMime(mimeType: String): Boolean {
    if (mimeType.startsWith("text/x-script")) return true
    return when (mimeType.lowercase()) {
        "application/atom+xml",
        "application/javascript",
        "application/json",
        "application/ld+json",
        "application/rss+xml",
        "application/xml",
        "application/x-httpd-php",
        "application/x-python",
        "application/x-www-form-urlencoded",
        "application/yaml",
        "text/javascript",
        "text/python",
        "text/x-go",
        "text/x-ruby",
        "text/x-php",
        "text/x-python",
        "text/x-shellscript",
            -> true

        else -> false
    }
}

fun getGenericIcon(mimeType: String): Int = when {
    isCodeMime(mimeType) -> R.drawable.md_code_blocks_24
    mimeType.startsWith("application/json") -> R.drawable.md_file_json_24
    mimeType.startsWith("application/pdf") -> R.drawable.md_picture_as_pdf_24
    mimeType.startsWith("image/gif") -> R.drawable.md_gif_box_24
    mimeType.startsWith("image/png") -> R.drawable.md_file_png_24
    mimeType.startsWith("text/csv") -> R.drawable.md_csv_24
    mimeType.startsWith("audio/") -> R.drawable.md_music_note_24
    mimeType.startsWith("image/") -> R.drawable.md_imagesmode_24
    mimeType.startsWith("text/") -> R.drawable.md_docs_24
    mimeType.startsWith("video/") -> R.drawable.md_videocam_24px
    else -> R.drawable.md_unknown_document_24
}


fun getDownloadRequest(savedUrl: String, data: FileResponse): DownloadManager.Request {
    val rawUrl = "${savedUrl}/raw/${data.name}"
    Log.d("getDownloadRequest", "rawUrl: $rawUrl")
    return DownloadManager.Request(rawUrl.toUri()).apply {
        setTitle(data.originalName ?: data.name)
        setMimeType(data.type)
        setDescription("Zipline Download")
        setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        setDestinationInExternalPublicDir(
            Environment.DIRECTORY_DOWNLOADS,
            data.originalName ?: data.name
        )
        setAllowedOverMetered(true)
        setAllowedOverRoaming(true)
        setRequiresCharging(false)
    }
}

interface OnFileItemClickListener {
    fun onSelect(list: MutableSet<Int>)
    fun onMenuClick(file: FileResponse, anchor: View)
    fun onPreview(file: FileResponse)
}

