package org.cssnr.zipline.ui.user

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Context.CLIPBOARD_SERVICE
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.text.format.DateFormat
import android.text.format.Formatter
import android.util.Base64
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.setFragmentResultListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavOptions
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import com.bumptech.glide.Glide
import com.bumptech.glide.signature.ObjectKey
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.shape.CornerFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cssnr.zipline.R
import org.cssnr.zipline.api.ServerApi
import org.cssnr.zipline.api.ServerApi.PatchUser
import org.cssnr.zipline.api.parseErrorBody
import org.cssnr.zipline.databinding.FragmentUserBinding
import org.cssnr.zipline.db.ServerDao
import org.cssnr.zipline.db.ServerDatabase
import org.cssnr.zipline.db.ServerEntity
import org.cssnr.zipline.db.UserDao
import org.cssnr.zipline.db.UserDatabase
import org.cssnr.zipline.db.UserEntity
import org.cssnr.zipline.db.UserRepository
import org.cssnr.zipline.log.AppLogs
import org.cssnr.zipline.ui.dialogs.showKeyboard
import org.cssnr.zipline.ui.showSnackbar
import java.io.File
import java.io.IOException
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZonedDateTime
import java.util.Date
import java.util.Locale

class UserFragment : Fragment() {

    private var _binding: FragmentUserBinding? = null
    private val binding get() = _binding!!

    private val viewModel: UserViewModel by activityViewModels()

    private val api by lazy { ServerApi(requireContext()) }
    private val navController by lazy { findNavController() }
    private val preferences by lazy { PreferenceManager.getDefaultSharedPreferences(requireContext()) }

    private lateinit var filePickerLauncher: ActivityResultLauncher<Array<String>>

    companion object {
        const val LOG_TAG = "UserFragment"
    }

    private fun formatDateTime(ctx: Context, instant: Instant): String {
        val date = Date.from(instant)
        val dateFormat = DateFormat.getMediumDateFormat(ctx)
        val timePattern = DateFormat.getBestDateTimePattern(
            Locale.getDefault(),
            if (DateFormat.is24HourFormat(ctx)) "Hms" else "hms",
        )
        val timeFormat = SimpleDateFormat(timePattern, Locale.getDefault())
        return "${dateFormat.format(date)}, ${timeFormat.format(date)}"
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        Log.d(LOG_TAG, "onCreateView: ${savedInstanceState?.size()}")
        _binding = FragmentUserBinding.inflate(inflater, container, false)
        val root: View = binding.root
        return root
    }

    override fun onDestroyView() {
        Log.d(LOG_TAG, "onDestroyView")
        super.onDestroyView()
        _binding = null
    }

    override fun onResume() {
        super.onResume()
        Log.d(LOG_TAG, "onResume")
        loadAvatar()
    }

    private fun loadAvatar() {
        val ctx = context ?: return
        val avatarFile = File(ctx.filesDir, "avatar.png")
        if (avatarFile.exists()) {
            val signature = ObjectKey(avatarFile.lastModified())
            _binding?.appIcon?.let {
                Log.i(LOG_TAG, "GLIDE LOAD - binding.appIcon: $avatarFile")
                Glide.with(it).load(avatarFile).signature(signature).into(it)
            }
            activity?.findViewById<ImageView>(R.id.header_image)?.let {
                Log.i(LOG_TAG, "GLIDE LOAD - header_image: $avatarFile")
                Glide.with(it).load(avatarFile).signature(signature).into(it)
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        Log.d(LOG_TAG, "onViewCreated: ${savedInstanceState?.size()}")

        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            Log.d("ViewCompat", "top: ${bars.top}")
            v.updatePadding(top = bars.top)
            insets
        }

        val ctx = requireContext()
        val mainActivity = requireActivity()

        val savedUrl = preferences.getString("ziplineUrl", null).toString()
        binding.headingHost.text = savedUrl.toUri().host

        viewModel.user.observe(viewLifecycleOwner) { user ->
            Log.i(LOG_TAG, "viewModel.user.observe - user: $user")
            if (user == null) return@observe

            val totpEnabled = user.totpEnabled || user.totpSecret?.isNotEmpty() == true
            Log.i(LOG_TAG, "totpEnabled: $totpEnabled")
            binding.enableTotp.visibility = if (totpEnabled) View.GONE else View.VISIBLE
            binding.disableTotp.visibility = if (totpEnabled) View.VISIBLE else View.GONE

            binding.serverSettings.visibility =
                if (user.role == "ADMIN" || user.role == "SUPERADMIN") View.VISIBLE else View.GONE

            binding.headingName.text = user.username
            binding.userId.text = user.id

            binding.userCreatedAt.text =
                formatDateTime(ctx, ZonedDateTime.parse(user.createdAt).toInstant())
            binding.userUpdatedAt.text =
                formatDateTime(ctx, ZonedDateTime.parse(user.updatedAt).toInstant())
            binding.userRefreshedAt.text =
                if (user.refreshedAt > 0)
                    formatDateTime(ctx, Instant.ofEpochMilli(user.refreshedAt))
                else "Unknown"
        }

        viewModel.server.observe(viewLifecycleOwner) { server ->
            Log.i(LOG_TAG, "viewModel.server.observe - server: $server")
            if (server == null) return@observe
            binding.stats.filesCount.text = server.filesUploaded.toString()

            binding.stats.filesSize.text =
                Formatter.formatShortFileSize(context, server.storageUsed ?: 0)

            binding.stats.fileAvg.text =
                Formatter.formatShortFileSize(context, server.avgStorageUsed?.toLong() ?: 0)

            binding.stats.fileFav.text = server.favoriteFiles.toString()
            binding.stats.fileViews.text = server.views.toString()

            val avgViews = server.avgViews ?: 0.0
            val viewsRounded = avgViews.toBigDecimal().setScale(4, RoundingMode.HALF_UP).toDouble()
            binding.stats.fileAvgViews.text = if (avgViews == viewsRounded) {
                avgViews.toString()
            } else {
                String.format(Locale.getDefault(), "%.4f", avgViews)
            }

            binding.stats.urls.text = server.urlsCreated.toString()
            binding.stats.refreshedAt.text =
                if (server.updatedAt > 0)
                    formatDateTime(ctx, Instant.ofEpochMilli(server.updatedAt))
                else "Unknown"
        }

        // Observe DB so widget/background updates refresh the page live and on resume.
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val userDao: UserDao = UserDatabase.getInstance(ctx).userDao()
                launch {
                    userDao.getUserByUrlFlow(url = savedUrl).collect { userEntity ->
                        Log.d(LOG_TAG, "userEntity: $userEntity")
                        val resolved = userEntity ?: try {
                            // Cache may be empty; fetch the authoritative user.
                            withContext(Dispatchers.IO) { ctx.updateUser() }
                        } catch (e: Exception) {
                            Log.e(LOG_TAG, "updateUser Exception: ${e.message}")
                            null
                        }
                        Log.d(LOG_TAG, "resolved userEntity: $resolved")
                        if (resolved != null) {
                            viewModel.user.value = resolved
                        }
                    }
                }

                val serverDao: ServerDao = ServerDatabase.getInstance(ctx).serverDao()
                launch {
                    serverDao.getFlow(savedUrl).collect { server ->
                        Log.d(LOG_TAG, "server: $server")
                        if (server != null) {
                            viewModel.server.value = server
                            loadAvatar()
                        }
                    }
                }
            }
        }

        //binding.avatarMenu.setOnClickListener {
        //    val popup = PopupMenu(ctx, it)
        //    val inflater: MenuInflater = popup.menuInflater
        //    inflater.inflate(R.menu.avatar_menu, popup.menu)
        //    popup.show()
        //}
        //
        //binding.userMenu.setOnClickListener {
        //    val popup = PopupMenu(ctx, it)
        //    val inflater: MenuInflater = popup.menuInflater
        //    inflater.inflate(R.menu.user_menu, popup.menu)
        //    popup.show()
        //}

        val radius = ctx.resources.getDimension(R.dimen.avatar_radius)
        binding.appIcon.shapeAppearanceModel = binding.appIcon.shapeAppearanceModel.toBuilder()
            .setAllCorners(CornerFamily.ROUNDED, radius).build()

        val avatarFile = File(ctx.filesDir, "avatar.png")
        Log.d(LOG_TAG, "avatarFile: $avatarFile")
        loadAvatar()

        setFragmentResultListener("CropFragment") { _, bundle ->
            // NOTE: Parameter _ is the requestKey
            Log.d(LOG_TAG, "CropFragment: $bundle")
            val fileName = bundle.getString("fileName") ?: return@setFragmentResultListener
            Log.d(LOG_TAG, "fileName: $fileName")

            val newFile = File(ctx.filesDir, fileName)
            Log.d(LOG_TAG, "newFile: $newFile")
            Log.d(LOG_TAG, "newFile.length: ${newFile.length()}")

            val base64String = Base64.encodeToString(newFile.readBytes(), Base64.NO_WRAP)
            Log.d(LOG_TAG, "base64String.length: ${base64String.length}")
            val avatar = "data:image/png;base64,$base64String"
            Log.d(LOG_TAG, "base64String: ${avatar.take(100)}...")

            lifecycleScope.launch {
                val user = try {
                    api.editUser(PatchUser(avatar = avatar))
                } catch (e: IOException) {
                    Log.e(LOG_TAG, "editUser IOException: ${e.message}")
                    AppLogs.d(ctx, "UserFragment: editUser IOException: ${e.message}")
                    null
                }
                Log.d(LOG_TAG, "user: $user")
                if (user != null && newFile.exists()) {
                    // TODO: Verify result
                    val result = newFile.renameTo(avatarFile)
                    Log.d(LOG_TAG, "renameTo result: $result")

                    Glide.with(binding.appIcon).load(avatarFile)
                        .signature(ObjectKey(avatarFile.lastModified())).into(binding.appIcon)
                    val headerImage = mainActivity.findViewById<ImageView>(R.id.header_image)
                    Glide.with(headerImage).load(avatarFile)
                        .signature(ObjectKey(avatarFile.lastModified())).into(headerImage)

                    ctx.showSnackbar("Avatar Updated.")
                } else {
                    ctx.showSnackbar("Error Updating Avatar!", true)
                }
            }
        }

        filePickerLauncher =
            registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                Log.d("filePickerLauncher", "uris: $uri")
                if (uri != null) {
                    val bundle = Bundle().apply { putString("uri", uri.toString()) }
                    navController.navigate(R.id.nav_item_crop, bundle)
                }
                //} else {
                //    Snackbar.make(view, "No Image Selected.").show()
                //}
                // NOTE: Uses setFragmentResultListener
            }

        binding.updateProfile.setOnClickListener {
            Log.d(LOG_TAG, "binding.updateProfile.setOnClickListener")
            binding.updateProfile.isEnabled = false
            lifecycleScope.launch {
                val user = try {
                    mainActivity.updateUserActivity()
                } catch (e: IOException) {
                    Log.e(LOG_TAG, "updateUserActivity IOException: ${e.message}")
                    AppLogs.d(ctx, "UserFragment: updateUserActivity IOException: ${e.message}")
                    null
                }
                Log.d(LOG_TAG, "binding.updateProfile - user: $user")
                viewModel.user.value = user
                _binding?.updateProfile?.isEnabled = true
                if (user == null) {
                    ctx.showSnackbar("Error Refreshing Profile!", true)
                } else {
                    ctx.showSnackbar("Profile Refreshed from Server.")
                }
            }
        }

        binding.changeUsername.setOnClickListener {
            Log.d(LOG_TAG, "binding.changeUsername.setOnClickListener")
            requireActivity().changeUsernameDialog()
        }

        binding.changePassword.setOnClickListener {
            Log.d(LOG_TAG, "binding.changeUsername.setOnClickListener")
            ctx.changePasswordDialog()
        }

        binding.copyToken.setOnClickListener {
            Log.d(LOG_TAG, "binding.copyToken.setOnClickListener")
            val authToken = preferences.getString("ziplineToken", null)
            Log.d(LOG_TAG, "authToken: ${authToken?.take(24)}...")
            if (authToken != null) {
                val clipboard = ctx.getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Token", authToken))
                ctx.showSnackbar("Token Copied to Clipboard.")
            } else {
                ctx.showSnackbar("Token is null! This is a Problem!", true)
            }
        }

        binding.enableTotp.setOnClickListener {
            Log.d(LOG_TAG, "binding.enableTotp.setOnClickListener")
            lifecycleScope.launch {
                if (viewModel.totpSecret.value == null) {
                    val totpResponse = try {
                        api.getTotpSecret()
                    } catch (e: IOException) {
                        Log.e(LOG_TAG, "getTotpSecret IOException: ${e.message}")
                        AppLogs.d(ctx, "UserFragment: getTotpSecret IOException: ${e.message}")
                        null
                    }
                    Log.d(LOG_TAG, "totpResponse: $totpResponse")
                    viewModel.totpSecret.value = totpResponse?.secret
                    viewModel.totpQrcode.value = totpResponse?.qrcode
                }

                viewModel.totpSecret.value?.let {
                    ctx.enableTotpDialog(it)
                } ?: ctx.showSnackbar("Error Getting TOTP Secret!", true)
            }
        }

        binding.disableTotp.setOnClickListener {
            Log.d(LOG_TAG, "binding.disableTotp.setOnClickListener")
            ctx.disableTotpDialog()
        }

        binding.updateStats.setOnClickListener {
            Log.d(LOG_TAG, "binding.updateStats.setOnClickListener")
            binding.updateStats.isEnabled = false
            lifecycleScope.launch {
                val serverEntity = try {
                    ctx.updateStats()
                } catch (e: IOException) {
                    Log.e(LOG_TAG, "updateStats IOException: ${e.message}")
                    AppLogs.d(ctx, "UserFragment: updateStats IOException: ${e.message}")
                    null
                }
                Log.d(LOG_TAG, "binding.updateStats - serverEntity: $serverEntity")
                viewModel.server.value = serverEntity
                _binding?.updateStats?.isEnabled = true
                if (serverEntity != null) {
                    ctx.showSnackbar("Stats Refreshed from Server.")
                } else {
                    ctx.showSnackbar("Error Refreshing Stats!", true)
                }
            }
        }

        binding.updateAvatar.setOnClickListener {
            Log.d(LOG_TAG, "binding.updateAvatar.setOnClickListener")
            binding.updateAvatar.isEnabled = false
            lifecycleScope.launch {
                val file = try {
                    mainActivity.updateAvatarActivity()
                } catch (e: IOException) {
                    Log.e(LOG_TAG, "updateAvatarActivity IOException: ${e.message}")
                    AppLogs.d(ctx, "UserFragment: updateAvatarActivity IOException: ${e.message}")
                    null
                }
                Log.d(LOG_TAG, "binding.updateAvatarActivity: file: $file")
                _binding?.let {
                    when {
                        file != null && file.exists() -> {
                            Log.i(LOG_TAG, "GLIDE LOAD - binding.appIcon: $file")
                            Glide.with(it.appIcon).load(file)
                                .signature(ObjectKey(file.lastModified()))
                                .into(it.appIcon)
                            ctx.showSnackbar("Avatar Refreshed from Server.")
                        }

                        file != null -> {
                            Glide.with(it.appIcon).load(R.mipmap.ic_launcher).into(it.appIcon)
                            ctx.showSnackbar("No Avatar on Server.")
                        }

                        else -> {
                            ctx.showSnackbar("Error Refreshing Avatar!", true)
                        }
                    }
                    it.updateAvatar.isEnabled = true
                }
            }
        }

        binding.changeAvatar.setOnClickListener {
            Log.d(LOG_TAG, "binding.changeAvatar.setOnClickListener")
            filePickerLauncher.launch(arrayOf("image/*"))
            // NOTE: Uses filePickerLauncher
        }

        binding.appIcon.setOnClickListener {
            Log.d(LOG_TAG, "binding.appIcon.setOnClickListener")
            filePickerLauncher.launch(arrayOf("image/*"))
            // NOTE: Uses filePickerLauncher
        }

        binding.shareAvatar.setOnClickListener {
            Log.d(LOG_TAG, "binding.shareAvatar.setOnClickListener")

            if (!avatarFile.exists()) {
                ctx.showSnackbar("Avatar File Not Found!", true)
                return@setOnClickListener
            }

            // TODO: Determine how to deal with caching...
            //val timestamp = System.currentTimeMillis()
            //val shareFile = File(ctx.cacheDir, "avatar_$timestamp.png")
            val shareFile = File(ctx.cacheDir, "avatar.png")
            Log.d(LOG_TAG, "shareFile: $shareFile")
            avatarFile.copyTo(shareFile, true)

            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", shareFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                //putExtra(Intent.EXTRA_TITLE, "avatar.png")
                //putExtra(Intent.EXTRA_SUBJECT, "avatar.png")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(intent, "Share Avatar"))
        }

        binding.removeAvatar.setOnClickListener {
            Log.d(LOG_TAG, "binding.removeAvatar.setOnClickListener")
            MaterialAlertDialogBuilder(ctx)
                .setTitle("Remove Avatar")
                .setIcon(R.drawable.md_hide_image_24px)
                .setMessage("This will delete your avatar!")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove") { _, _ ->
                    Log.d(LOG_TAG, "REMOVE AVATAR")
                    lifecycleScope.launch {
                        val newUser = try {
                            api.editUser(PatchUser(avatar = ""))
                        } catch (e: IOException) {
                            Log.e(LOG_TAG, "editUser IOException: ${e.message}")
                            AppLogs.d(ctx, "UserFragment: editUser IOException: ${e.message}")
                            null
                        }
                        Log.d(LOG_TAG, "newUser: $newUser")
                        if (newUser != null) {
                            _binding?.appIcon?.let {
                                Glide.with(it).load(R.mipmap.ic_launcher).into(it)
                            }
                            activity?.let { act ->
                                act.findViewById<ImageView>(R.id.header_image)?.let {
                                    Glide.with(it).load(R.mipmap.ic_launcher).into(it)
                                }
                            }
                            if (avatarFile.exists()) {
                                avatarFile.delete()
                            }
                            ctx.showSnackbar("Avatar Removed!")
                        } else {
                            ctx.showSnackbar("Error Removing Avatar!", true)
                        }
                    }
                }
                .show()
        }

        binding.copyUrlBtn.setOnClickListener {
            Log.d(LOG_TAG, "binding.copyUrlBtn.setOnClickListener")
            val clipboard = ctx.getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("URL", savedUrl))
            ctx.showSnackbar("URL copied to clipboard.")
        }

        binding.logOutBtn.setOnClickListener {
            Log.d(LOG_TAG, "binding.logOutBtn.setOnClickListener")

            MaterialAlertDialogBuilder(ctx)
                .setTitle("Log Out")
                .setIcon(R.drawable.md_logout_24px)
                .setMessage("Log out of the application?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Log Out") { _, _ ->
                    Log.d(LOG_TAG, "LOG OUT")
                    // TODO: Add logout function to ServerApi and actually log out...
                    preferences.edit { remove("ziplineToken") }
                    val bundle = Bundle().apply { putString("url", savedUrl) }
                    Log.d(LOG_TAG, "bundle: $bundle")
                    navController.navigate(
                        R.id.nav_item_login, bundle, NavOptions.Builder()
                            .setPopUpTo(navController.graph.id, true)
                            .build()
                    )
                }
                .show()
        }

        binding.clearTemp.setOnClickListener {
            Log.d(LOG_TAG, "binding.clearTemp.setOnClickListener")
            MaterialAlertDialogBuilder(ctx)
                .setTitle("Clear Temporary Files")
                .setIcon(R.drawable.md_delete_sweep_24px)
                .setMessage("Delete temporary files in your temp directory.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Confirm") { _, _ ->
                    Log.d(LOG_TAG, "Confirm")
                    lifecycleScope.launch {
                        try {
                            val response = api.clearTemp()
                            if (response.isSuccessful) {
                                val body = response.body()
                                val status = body?.status.toString()
                                Log.d(LOG_TAG, "status: $status")
                                ctx.showSnackbar(status)
                            } else {
                                val errorResponse = response.parseErrorBody(ctx) ?: "Unknown Error"
                                Log.d(LOG_TAG, "errorResponse: $errorResponse")
                                ctx.showSnackbar(errorResponse, true)
                            }
                        } catch (e: IOException) {
                            Log.e(LOG_TAG, "clearTemp IOException: ${e.message}")
                            ctx.showSnackbar("Network Error: ${e.message}", true)
                        }
                    }
                }
                .show()
        }

        binding.clearZeros.setOnClickListener {
            Log.d(LOG_TAG, "binding.clearZeros.setOnClickListener")
            MaterialAlertDialogBuilder(ctx)
                .setTitle("Clear Zero Byte Files")
                .setIcon(R.drawable.md_delete_sweep_24px)
                .setMessage("Delete files with zero-byte size from your storage/database.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Confirm") { _, _ ->
                    Log.d(LOG_TAG, "Confirm")
                    lifecycleScope.launch {
                        try {
                            val response = api.clearZeros()
                            if (response.isSuccessful) {
                                val body = response.body()
                                val status = body?.status.toString()
                                Log.d(LOG_TAG, "status: $status")
                                ctx.showSnackbar(status)
                            } else {
                                val errorResponse = response.parseErrorBody(ctx) ?: "Unknown Error"
                                Log.d(LOG_TAG, "errorResponse: $errorResponse")
                                ctx.showSnackbar(errorResponse, true)
                            }
                        } catch (e: IOException) {
                            Log.e(LOG_TAG, "clearZeros IOException: ${e.message}")
                            ctx.showSnackbar("Network Error: ${e.message}", true)
                        }
                    }
                }
                .show()
        }

        binding.genThumbnails.setOnClickListener {
            Log.d(LOG_TAG, "binding.genThumbnails.setOnClickListener")
            MaterialAlertDialogBuilder(ctx)
                .setTitle("Thumbnail Generation")
                .setIcon(R.drawable.md_videocam_24px)
                .setMessage("Trigger the video thumbnail generation task.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Confirm") { _, _ ->
                    Log.d(LOG_TAG, "Confirm")
                    lifecycleScope.launch {
                        try {
                            val response = api.thumbnails()
                            if (response.isSuccessful) {
                                val body = response.body()
                                val status = body?.status.toString()
                                Log.d(LOG_TAG, "status: $status")
                                ctx.showSnackbar(status)
                            } else {
                                val errorResponse = response.parseErrorBody(ctx) ?: "Unknown Error"
                                Log.d(LOG_TAG, "errorResponse: $errorResponse")
                                ctx.showSnackbar(errorResponse, true)
                            }
                        } catch (e: IOException) {
                            Log.e(LOG_TAG, "thumbnails IOException: ${e.message}")
                            ctx.showSnackbar("Network Error: ${e.message}", true)
                        }
                    }
                }
                .show()
        }

        binding.supportBtn.setOnClickListener {
            Log.d(LOG_TAG, "binding.supportBtn.setOnClickListener")
            ctx.showSupportDialog()
        }

        //class MyOnClickListener : View.OnClickListener {
        //    override fun onClick(v: View) {
        //        Log.d(LOG_TAG, "MyOnClickListener: $v")
        //    }
        //}
        //
        //binding.testBtn.setOnClickListener {
        //    Log.d(LOG_TAG, "binding.testBtn.setOnClickListener")
        //    Snackbar.make(view, "Test Snackbar Action Message.", Snackbar.LENGTH_LONG)
        //        .setAction("Action", MyOnClickListener()).show()
        //}
    }

    private fun Activity.changeUsernameDialog() {
        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.dialog_username, null)

        val input = view.findViewById<EditText>(R.id.username_text)

        val savedUrl = preferences.getString("ziplineUrl", null) ?: return
        Log.d("changeUsernameDialog", "savedUrl: $savedUrl")

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(view)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Change Username", null)
            .create()

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btnPositive.setOnClickListener {
                btnPositive.isEnabled = false
                val newValue = input.text.toString().trim()
                Log.d("changeUsernameDialog", "newValue: $newValue")
                if (newValue.isEmpty()) {
                    input.error = "Required"
                    input.requestFocus()
                } else if (viewModel.user.value?.username == newValue) {
                    input.error = "Not Changed"
                    input.requestFocus()
                } else {
                    val patchUser = PatchUser(username = newValue)
                    val dao: UserDao = UserDatabase.getInstance(this).userDao()
                    lifecycleScope.launch {
                        val newUser = try {
                            api.editUser(patchUser)
                        } catch (e: IOException) {
                            Log.e("changeUsernameDialog", "editUser IOException: ${e.message}")
                            AppLogs.d(this@changeUsernameDialog, "changeUsernameDialog: editUser IOException: ${e.message}")
                            null
                        }
                        Log.d("changeUsernameDialog", "newUser: $newUser")
                        if (newUser != null) {
                            val userRepository = UserRepository(dao)
                            val user = userRepository.updateUser(savedUrl, newUser)
                            Log.d("changeUsernameDialog", "user: $user")
                            viewModel.user.value = user
                            Log.i("header_username", "user.username: ${user.username}")
                            findViewById<TextView>(R.id.header_username)?.text = user.username
                            val message = "Username Changed to ${user.username}"
                            this@changeUsernameDialog.showSnackbar(message)
                            dialog.dismiss()
                        } else {
                            // TODO: Better Handle Errors here...
                            input.error = "Error Changing Username"
                            input.requestFocus()
                        }
                    }
                }
                btnPositive.isEnabled = true
            }
        }
        input.setText(viewModel.user.value?.username ?: "")
        input.setSelection(input.text.length)
        input.requestFocus()
        dialog.showKeyboard()
        dialog.show()
    }

    private fun Context.changePasswordDialog() {
        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.dialog_password, null)

        val input = view.findViewById<EditText>(R.id.password_text)
        val input2 = view.findViewById<EditText>(R.id.password_text2)

        val savedUrl = preferences.getString("ziplineUrl", null) ?: return
        Log.d("changePasswordDialog", "savedUrl: $savedUrl")

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(view)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Change Password", null)
            .create()

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btnPositive.setOnClickListener {
                btnPositive.isEnabled = false
                val newValue = input.text.toString()
                Log.d("changePasswordDialog", "newValue: $newValue")
                val newValue2 = input2.text.toString()
                Log.d("changePasswordDialog", "newValue2: $newValue2")
                if (newValue.isEmpty()) {
                    input.error = "Required"
                    input.requestFocus()
                } else if (newValue.length < 2) {
                    input.error = "Must be 2 Characters"
                    input.requestFocus()
                } else if (newValue != newValue2) {
                    input2.error = "Does Not Match"
                    input2.requestFocus()
                } else {
                    val patchUser = PatchUser(password = newValue)
                    val dao: UserDao = UserDatabase.getInstance(this).userDao()
                    lifecycleScope.launch {
                        val newUser = try {
                            api.editUser(patchUser)
                        } catch (e: IOException) {
                            Log.e("changePasswordDialog", "editUser IOException: ${e.message}")
                            AppLogs.d(this@changePasswordDialog, "changePasswordDialog: editUser IOException: ${e.message}")
                            null
                        }
                        Log.d("changePasswordDialog", "newUser: $newUser")
                        if (newUser != null) {
                            val userRepository = UserRepository(dao)
                            val user = userRepository.updateUser(savedUrl, newUser)
                            Log.d("changePasswordDialog", "user: $user")
                            viewModel.user.value = user
                            val message = "Password Changed."
                            this@changePasswordDialog.showSnackbar(message)
                            dialog.dismiss()
                        } else {
                            // TODO: Better Handle Errors here...
                            input.error = "Error Changing Password"
                            input.requestFocus()
                        }
                    }
                }
                btnPositive.isEnabled = true
            }
        }
        input.requestFocus()
        dialog.showKeyboard()
        dialog.show()
    }

    private fun Context.disableTotpDialog() {
        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.dialog_totp_disable, null)

        val input = view.findViewById<EditText>(R.id.totp_code)

        val savedUrl = preferences.getString("ziplineUrl", null) ?: return
        Log.d("disableTotpDialog", "savedUrl: $savedUrl")

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(view)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Disable TOTP", null)
            .create()

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btnPositive.setOnClickListener {
                btnPositive.isEnabled = false
                val totpCode = input.text.toString()
                Log.d("disableTotpDialog", "totpCode: $totpCode")
                if (totpCode.isEmpty()) {
                    input.error = "Required"
                    input.requestFocus()
                } else if (totpCode.length < 6) {
                    input.error = "Must be 6 Digits"
                    input.requestFocus()
                } else {
                    val dao: UserDao = UserDatabase.getInstance(this).userDao()
                    lifecycleScope.launch {
                        val userResponse = try {
                            api.disableTotp(totpCode)
                        } catch (e: Exception) {
                            Log.e("disableTotpDialog", "disableTotp Exception: ${e.message}")
                            AppLogs.d(this@disableTotpDialog, "disableTotpDialog: disableTotp Exception: ${e.message}")
                            null
                        }
                        Log.d("disableTotpDialog", "userResponse: $userResponse")
                        if (userResponse != null) {
                            // Some API responses omit TOTP fields; refetch for authoritative state.
                            val freshUser = try {
                                api.user()
                            } catch (e: Exception) {
                                Log.e("disableTotpDialog", "api.user Exception: ${e.message}")
                                null
                            }
                            val userToStore = freshUser ?: userResponse
                            val userRepository = UserRepository(dao)
                            val user = userRepository.updateUser(savedUrl, userToStore, totpEnabledOverride = false)
                            Log.d("disableTotpDialog", "user: $user")
                            viewModel.user.value = user
                            viewModel.totpSecret.value = null
                            viewModel.totpQrcode.value = null
                            val message = "TOTP Disabled!"
                            this@disableTotpDialog.showSnackbar(message)
                            dialog.dismiss()
                        } else {
                            // TODO: Better Handle Errors here...
                            input.error = "Error Disabling TOTP"
                            input.requestFocus()
                        }
                    }
                }
                btnPositive.isEnabled = true
            }
        }
        input.requestFocus()
        dialog.showKeyboard()
        dialog.show()
    }

    private fun Context.enableTotpDialog(totpSecret: String) {
        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.dialog_totp_enable, null)

        //val secretLayout = view.findViewById<FrameLayout>(R.id.secret_layout)
        val secretTextView = view.findViewById<TextView>(R.id.totp_secret)
        val openAuthLink = view.findViewById<Button>(R.id.open_auth_link)
        val qrCodeButton = view.findViewById<Button>(R.id.qrcode_button)
        val qrCodeImage = view.findViewById<ImageView>(R.id.qrcode_image)
        val copySecretBtn = view.findViewById<ImageView>(R.id.copy_secret_btn)
        val input = view.findViewById<EditText>(R.id.totp_code)

        Log.d("enableTotpDialog", "totpSecret: $totpSecret")
        secretTextView.text = totpSecret

        // NOTE: Code to load qrcode into ImageView
        //viewModel.totpQrcode.value?.let {
        //    val base64Part = it.substringAfter(",")
        //    val decodedBytes = Base64.decode(base64Part, Base64.DEFAULT)
        //    val bitmap = BitmapFactory.decodeByteArray(decodedBytes, 0, decodedBytes.size)
        //    Glide.with(view.context).load(bitmap).into(qrCodeImage)
        //}

        qrCodeButton.setOnClickListener {
            viewModel.totpQrcode.value?.let {
                qrCodeButton.visibility = View.GONE
                val base64Part = it.substringAfter(",")
                val decodedBytes = Base64.decode(base64Part, Base64.DEFAULT)
                val bitmap = BitmapFactory.decodeByteArray(decodedBytes, 0, decodedBytes.size)
                Glide.with(view.context).load(bitmap).into(qrCodeImage)
                qrCodeImage.visibility = View.VISIBLE
            }
        }

        openAuthLink.setOnClickListener {
            Log.d("enableTotpDialog", "openAuthLink.setOnClickListener")
            val username = viewModel.user.value?.username ?: "unknown"
            val uri =
                "otpauth://totp/Zipline:${username}?secret=${totpSecret}&issuer=Zipline".toUri()
            Log.d("enableTotpDialog", "uri: $uri")
            val intent = Intent(Intent.ACTION_VIEW, uri)
            startActivity(intent)
        }

        copySecretBtn.setOnClickListener {
            Log.d("enableTotpDialog", "copySecretBtn.setOnClickListener")
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Token", totpSecret))
            // TODO: Determine how to show SnakeBar in an AlertDialog
            //Snackbar.make(view, "Copied").setAnchorView(secretLayout).show()
        }

        val savedUrl = preferences.getString("ziplineUrl", null) ?: return
        Log.d("enableTotpDialog", "savedUrl: $savedUrl")

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(view)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Enable TOTP", null)
            .create()

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btnPositive.setOnClickListener {
                btnPositive.isEnabled = false
                val totpCode = input.text.toString()
                Log.d("enableTotpDialog", "totpCode: $totpCode")
                if (totpCode.isEmpty()) {
                    input.error = "Required"
                    input.requestFocus()
                } else if (totpCode.length < 6) {
                    input.error = "Must be 6 Digits"
                    input.requestFocus()
                } else {
                    val dao: UserDao = UserDatabase.getInstance(this).userDao()
                    lifecycleScope.launch {
                        val userResponse = try {
                            api.enableTotp(totpSecret, totpCode)
                        } catch (e: Exception) {
                            Log.e("enableTotpDialog", "enableTotp Exception: ${e.message}")
                            AppLogs.d(this@enableTotpDialog, "enableTotpDialog: enableTotp Exception: ${e.message}")
                            null
                        }
                        Log.d("enableTotpDialog", "userResponse: $userResponse")
                        if (userResponse != null) {
                            // Some API responses omit TOTP fields; refetch for authoritative state.
                            val freshUser = try {
                                api.user()
                            } catch (e: Exception) {
                                Log.e("enableTotpDialog", "api.user Exception: ${e.message}")
                                null
                            }
                            val userToStore = freshUser ?: userResponse
                            val userRepository = UserRepository(dao)
                            val user = userRepository.updateUser(savedUrl, userToStore, totpEnabledOverride = true)
                            Log.d("enableTotpDialog", "user: $user")
                            viewModel.user.value = user
                            viewModel.totpSecret.value = null
                            viewModel.totpQrcode.value = null
                            val message = "TOTP Enabled!"
                            this@enableTotpDialog.showSnackbar(message)
                            dialog.dismiss()
                        } else {
                            // TODO: Better Handle Errors here...
                            input.error = "Error Enabling TOTP"
                            input.requestFocus()
                        }
                    }
                }
                btnPositive.isEnabled = true
            }
        }
        input.requestFocus()
        dialog.showKeyboard()
        dialog.show()
    }

    private fun Context.showSupportDialog() {
        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.dialog_support, null)

        view.findViewById<TextView>(R.id.github_discussions).setOnClickListener { v ->
            startActivity(Intent(Intent.ACTION_VIEW, v.tag.toString().toUri()))
        }
        view.findViewById<TextView>(R.id.github_issues).setOnClickListener { v ->
            startActivity(Intent(Intent.ACTION_VIEW, v.tag.toString().toUri()))
        }
        view.findViewById<TextView>(R.id.website_btn).setOnClickListener { v ->
            startActivity(Intent(Intent.ACTION_VIEW, v.tag.toString().toUri()))
        }

        MaterialAlertDialogBuilder(this)
            .setView(view)
            .setNegativeButton("Close", null)
            .create()
            .show()
    }
}


suspend fun Context.updateStats(): ServerEntity? {
    Log.d("updateStats", "updateStats")
    val preferences = PreferenceManager.getDefaultSharedPreferences(this)
    val savedUrl = preferences.getString("ziplineUrl", null).toString()
    Log.d("updateStats", "savedUrl: $savedUrl")
    if (preferences.getString("ziplineToken", null).isNullOrEmpty()) {
        Log.i("updateStats", "ziplineToken: isNullOrEmpty")
        return null
    }
    val api = ServerApi(this, savedUrl)
    val statsResponse = api.stats()
    Log.d("updateStats", "statsResponse: $statsResponse")
    AppLogs.d(this, "updateStats: response: ${statsResponse.code()}")
    if (statsResponse.isSuccessful) {
        val stats = statsResponse.body()
        Log.d("updateStats", "stats: $stats")
        if (stats != null) {
            val dao: ServerDao = ServerDatabase.getInstance(this).serverDao()
            val serverEntity = ServerEntity(
                url = savedUrl,
                filesUploaded = stats.filesUploaded,
                favoriteFiles = stats.favoriteFiles,
                views = stats.views,
                avgViews = stats.avgViews,
                storageUsed = stats.storageUsed,
                avgStorageUsed = stats.avgStorageUsed,
                urlsCreated = stats.urlsCreated,
                urlViews = stats.urlViews,
                updatedAt = System.currentTimeMillis(),
            )
            dao.upsert(serverEntity)
            Log.d("updateStats", "dao.upsert: DONE")
            return serverEntity
        }
    }
    return null
}

suspend fun Context.updateUser(totpEnabledOverride: Boolean? = null): UserEntity? {
    Log.d("updateUser", "updateUser")
    val preferences = PreferenceManager.getDefaultSharedPreferences(this)
    val savedUrl = preferences.getString("ziplineUrl", null).toString()
    Log.d("updateUser", "savedUrl: $savedUrl")
    if (preferences.getString("ziplineToken", null).isNullOrEmpty()) {
        Log.d("updateUser", "ziplineToken: isNullOrEmpty")
        return null
    }
    val api = ServerApi(this, savedUrl)
    // TODO: Update user response to return Response<User> to check and log status
    val user = api.user() ?: return null
    Log.d("updateUser", "user: $user")
    AppLogs.d(this, "updateUser: id=${user.id} username=${user.username}")
    val repo = UserRepository(UserDatabase.getInstance(this).userDao())
    val userEntity: UserEntity = repo.updateUser(savedUrl, user, totpEnabledOverride = totpEnabledOverride)
    Log.d("updateUser", "repo.updateUser: DONE")
    return userEntity
}

suspend fun Activity.updateUserActivity(totpEnabledOverride: Boolean? = null): UserEntity? {
    Log.d("updateUserActivity", "calling: updateUser()")
    val user = updateUser(totpEnabledOverride)
    if (user != null) {
        val preferences = PreferenceManager.getDefaultSharedPreferences(this)
        val savedUrl = preferences.getString("ziplineUrl", null).toString()
        Log.d("updateUser", "savedUrl: $savedUrl")
        withContext(Dispatchers.Main) {
            Log.d("updateUserActivity", "Dispatchers.Main")
            findViewById<TextView>(R.id.header_username)?.text = user.username
            findViewById<TextView>(R.id.header_url)?.text = savedUrl
        }
    }
    return user
}

suspend fun Context.updateAvatar(): File {
    Log.d("updateAvatar", "START - updateAvatar")
    val preferences = PreferenceManager.getDefaultSharedPreferences(this)
    val savedUrl = preferences.getString("ziplineUrl", null).toString()
    Log.d("updateAvatar", "savedUrl: $savedUrl")

    val api = ServerApi(this, savedUrl)
    val file = File(filesDir, "avatar.png")
    val avatar = api.avatar()
    Log.d("updateAvatar", "avatar: ${avatar?.take(100)}")
    AppLogs.d(this, "updateAvatar: avatar: ${avatar?.take(20)}...")

    if (avatar == null) {
        Log.d("updateAvatar", "No Avatar Returned! Deleting File: $file")
        file.delete()
    } else {
        val base64Data = avatar.substringAfter("base64,", "")
        val imageBytes = Base64.decode(base64Data, Base64.DEFAULT)
        file.outputStream().use { it.write(imageBytes) }
        Log.d("updateAvatar", "Saving Avatar to File: $file")
    }
    Log.d("updateAvatar", "DONE - file: $file")
    return file
}

suspend fun Activity.updateAvatarActivity(): File {
    Log.d("updateAvatarActivity", "START - updateAvatarActivity")
    val file = updateAvatar()
    withContext(Dispatchers.Main) {
        Log.d("updateAvatarActivity", "Dispatchers.Main")
        val headerImage = findViewById<ImageView>(R.id.header_image)
        headerImage?.let {
            if (file.exists()) {
                Log.i("updateAvatarActivity", "GLIDE LOAD - headerImage: $file")
                Glide.with(it).load(file).signature(ObjectKey(file.lastModified())).into(it)
            } else {
                Log.d("updateAvatarActivity", "Set Header Image: Default Drawable")
                Glide.with(it).load(R.mipmap.ic_launcher).into(it)
            }
        }
    }
    Log.d("updateAvatarActivity", "DONE - file: $file")
    return file
}


//fun Context.copyToClipboard(text: String, label: String = "Text") {
//    Log.d("copyToClipboard", "text: $text")
//    val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
//    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
//}
