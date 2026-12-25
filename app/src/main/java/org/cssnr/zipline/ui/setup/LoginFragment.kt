package org.cssnr.zipline.ui.setup

import android.animation.ObjectAnimator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.Html
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavOptions
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.firebase.Firebase
import com.google.firebase.analytics.analytics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.cssnr.zipline.MainActivity
import org.cssnr.zipline.R
import org.cssnr.zipline.api.ServerApi
import org.cssnr.zipline.api.ServerApi.LoginData
import org.cssnr.zipline.databinding.FragmentLoginBinding
import org.cssnr.zipline.db.UserDatabase
import org.cssnr.zipline.db.UserRepository
import org.cssnr.zipline.log.AppLogs
import org.cssnr.zipline.ui.files.FilesViewModel
import org.cssnr.zipline.ui.user.updateAvatarActivity
import org.cssnr.zipline.ui.user.updateStats
import org.cssnr.zipline.ui.user.updateUserActivity
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds

class LoginFragment : Fragment() {

    private var _binding: FragmentLoginBinding? = null
    private val binding get() = _binding!!

    private val viewModel: SetupViewModel by activityViewModels()

    private val filesViewModel: FilesViewModel by activityViewModels()

    private val navController by lazy { findNavController() }
    private val preferences by lazy { PreferenceManager.getDefaultSharedPreferences(requireContext()) }

    private var pendingLoginAfterPermission = false

    private val localNetworkPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            Log.d(LOG_TAG, "localNetworkPermissionLauncher: granted=$granted")
            if (granted) {
                if (pendingLoginAfterPermission) {
                    pendingLoginAfterPermission = false
                    lifecycleScope.launch { processLogin(requireContext()) }
                }
            } else {
                pendingLoginAfterPermission = false
                _binding?.loginButton?.isEnabled = true
                showErrorAnimation(
                    _binding?.loginButton,
                    _binding?.loginError,
                    "Local network permission required",
                )
            }
        }

    companion object {
        const val LOG_TAG = "LoginFragment"
        private const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentLoginBinding.inflate(inflater, container, false)
        val root: View = binding.root
        return root
    }

    override fun onDestroyView() {
        Log.d(LOG_TAG, "onDestroyView")
        super.onDestroyView()
        _binding = null
    }

    override fun onStart() {
        super.onStart()
        Log.d("Login[onStart]", "onStart - Hide UI and Lock Drawer")
        requireActivity().findViewById<BottomNavigationView>(R.id.bottom_nav).visibility = View.GONE
        (activity as? MainActivity)?.setDrawerLockMode(false)
    }

    override fun onStop() {
        Log.d("Login[onStop]", "onStop - Show UI and Unlock Drawer")
        requireActivity().findViewById<BottomNavigationView>(R.id.bottom_nav).visibility =
            View.VISIBLE
        (activity as? MainActivity)?.setDrawerLockMode(true)
        super.onStop()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        Log.d("onViewCreated", "savedInstanceState: $savedInstanceState")

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            // NOTE: ime() is required since targetSdk 35+ / edge-to-edge, otherwise the
            //  keyboard covers content. maxOf avoids double-padding when both are visible.
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.updatePadding(top = bars.top, bottom = maxOf(bars.bottom, ime.bottom))
            insets
        }

        val ctx = requireContext()

        val versionName = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        binding.appVersion.text = ctx.getString(R.string.version_string, versionName)

        binding.serverText.text =
            Html.fromHtml(getString(R.string.setup_zipline_text), Html.FROM_HTML_MODE_LEGACY)
        binding.serverText.movementMethod = LinkMovementMethod.getInstance()

        binding.websiteLink.paint?.isUnderlineText = true
        binding.websiteLink.setOnClickListener { v ->
            startActivity(Intent(Intent.ACTION_VIEW, v.tag.toString().toUri()))
        }
        binding.githubLink.paint?.isUnderlineText = true
        binding.githubLink.setOnClickListener { v ->
            startActivity(Intent(Intent.ACTION_VIEW, v.tag.toString().toUri()))
        }

        val enableDebugLogs = preferences.getBoolean("enable_debug_logs", true)
        Log.d(LOG_TAG, "enableDebugLogs: $enableDebugLogs")
        binding.debugLogging.visibility = if (enableDebugLogs) View.VISIBLE else View.GONE
        binding.toggleDebugLogs.isChecked = enableDebugLogs

        viewModel.totp.observe(viewLifecycleOwner) { totp ->
            Log.i(LOG_TAG, "viewModel.totp.observe: totp: $totp")
            if (totp) _binding?.loginCode?.visibility = View.VISIBLE
        }

        if (arguments?.getString("url") != null) {
            Log.i(LOG_TAG, "url: ${arguments?.getString("url")}")
            binding.loginHostname.setText(arguments?.getString("url").toString())
            arguments?.remove("url")
            binding.loginUsername.requestFocus()
        } else {
            binding.loginHostname.requestFocus()
        }

        binding.headersButton.setOnClickListener {
            navController.navigate(R.id.nav_item_headers)
        }

        binding.toggleDebugLogs.setOnClickListener {
            Log.d("toggleDebugLogs", "setOnClickListener")
            val result = !preferences.getBoolean("enable_debug_logs", false)
            Log.d("toggleDebugLogs", "result: $result")
            preferences.edit {
                putBoolean("enable_debug_logs", result)
            }
            binding.debugLogging.visibility = if (result) View.VISIBLE else View.GONE
        }
        binding.debugLogging.setOnClickListener {
            Log.d("debugLogging", "setOnClickListener: navigate(R.id.nav_item_logs)")
            navController.navigate(R.id.nav_item_logs)
        }

        binding.loginCode.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                Log.d("beforeTextChanged", "s: $s - start=$start, count=$count, after=$after")
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                Log.d("onTextChanged", "s: $s - start=$start, before=$before, count=$count")
            }

            override fun afterTextChanged(s: Editable?) {
                Log.d("afterTextChanged", "${s?.length} - $s")
                if (s?.length == 6) {
                    lifecycleScope.launch { processLogin(ctx) }
                }
            }
        })

        binding.loginButton.setOnClickListener {
            lifecycleScope.launch { processLogin(ctx) }
        }
    }

    private suspend fun processLogin(context: Context) {
        _binding?.loginButton?.isEnabled = false
        _binding?.loginError?.visibility = View.INVISIBLE
        val inputHost = _binding?.loginHostname?.text.toString().trim()
        Log.d("loginButton", "inputHost: $inputHost")
        // TODO: Overhaul this function and separate parsing and validation logic...
        val host = parseHost(inputHost)
        if (inputHost != host) {
            _binding?.loginHostname?.setText(host)
        }
        Log.d("loginButton", "host: $host")
        val user = _binding?.loginUsername?.text.toString().trim()
        Log.d("loginButton", "user: $user")
        val pass = _binding?.loginPassword?.text.toString().trim()
        Log.d("loginButton", "pass: $pass")
        val code = _binding?.loginCode?.text.toString().trim()
        Log.d("loginButton", "code: $code")

        if (host.isEmpty() || host == "https://") {
            _binding?.loginHostname?.error = "Required"
            _binding?.loginHostname?.requestFocus()
            _binding?.loginButton?.isEnabled = true
            return
        }
        if (host.toHttpUrlOrNull() == null) {
            _binding?.loginHostname?.error = "Invalid Host"
            _binding?.loginHostname?.requestFocus()
            _binding?.loginButton?.isEnabled = true
            return
        }
        if (user.isEmpty()) {
            _binding?.loginUsername?.error = "Required"
            _binding?.loginUsername?.requestFocus()
            _binding?.loginButton?.isEnabled = true
            return
        }
        if (pass.isEmpty()) {
            _binding?.loginPassword?.error = "Required"
            _binding?.loginPassword?.requestFocus()
            _binding?.loginButton?.isEnabled = true
            return
        }

        if (shouldRequestLocalNetworkPermission(host)) {
            Log.i(LOG_TAG, "Local network permission required for host: $host")
            pendingLoginAfterPermission = true
            localNetworkPermissionLauncher.launch(ACCESS_LOCAL_NETWORK)
            return
        }

        val api = ServerApi(context, host)
        val auth: LoginData = api.login(host, user, pass, code)
        Log.d("loginButton", "auth: $auth")

        if (auth.error != null && shouldRetryWithLocalNetworkPermission(host, auth.error)) {
            Log.i(LOG_TAG, "Login blocked by local network permission; requesting and retrying.")
            pendingLoginAfterPermission = true
            localNetworkPermissionLauncher.launch(ACCESS_LOCAL_NETWORK)
            return
        }
        if (auth.totp) {
            Log.d("loginButton", "TOTP REQUIRED")
            showErrorAnimation(_binding?.loginButton, _binding?.loginError, "Two-Factor Required")
            viewModel.totp.value = true
            _binding?.loginCode?.requestFocus()
        } else if (auth.error != null) {
            Log.d("loginButton", "LOGIN FAILED")
            showErrorAnimation(_binding?.loginButton, _binding?.loginError, auth.error)
            Firebase.analytics.logEvent("login_failed", null)
        } else {
            Log.d("loginButton", "LOGIN SUCCESS")
            preferences.edit {
                putString("ziplineUrl", host)
                putString("ziplineToken", auth.token)
            }
            Log.d("loginButton", "ziplineUrl: $host")
            Log.d("loginButton", "ziplineToken: ${auth.token}")
            Firebase.analytics.logEvent("login_success", null)
            // NOTE: Clear previous user's cached file data before navigating back
            filesViewModel.reset()
            //GlobalScope.launch(Dispatchers.IO) { ctx.updateStats() }
            //GlobalScope.launch(Dispatchers.IO) { requireActivity().updateAvatarActivity() }

            val ctx = requireContext()
            val activity = requireActivity()

            // TOTP state from the login response is authoritative; carry it through
            // the follow-up /api/user refresh in case that response omits TOTP fields.
            val usedTotp = !code.isNullOrBlank()
            val totpOverride = when {
                auth.user?.totpEnabled == true -> true
                usedTotp -> true
                else -> null
            }

            // Save user from login response immediately.
            auth.user?.let { loginUser ->
                try {
                    withContext(Dispatchers.IO) {
                        val dao = UserDatabase.getInstance(ctx).userDao()
                        val repo = UserRepository(dao)
                        repo.updateUser(host, loginUser, totpEnabledOverride = totpOverride)
                    }
                } catch (e: Exception) {
                    Log.w(LOG_TAG, "Failed to store login user: ${e.message}")
                }
            }

            // NOTE: This updates in the background and does not block
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    ctx.updateStats()
                } catch (e: IOException) {
                    Log.e(LOG_TAG, "updateStats IOException: ${e.message}")
                    AppLogs.d(ctx, "LoginFragment: updateStats IOException: ${e.message}")
                }
            }

            // NOTE: This runs both tasks simultaneously and blocks the current scope
            coroutineScope {
                val task1 = async {
                    try {
                        activity.updateAvatarActivity()
                    } catch (e: IOException) {
                        Log.e(LOG_TAG, "updateAvatarActivity IOException: ${e.message}")
                        AppLogs.d(ctx, "LoginFragment: updateAvatarActivity IOException: ${e.message}")
                    }
                }
                val task2 = async {
                    try {
                        activity.updateUserActivity(totpOverride)
                    } catch (e: IOException) {
                        Log.e(LOG_TAG, "updateUserActivity IOException: ${e.message}")
                        AppLogs.d(ctx, "LoginFragment: updateUserActivity IOException: ${e.message}")
                    }
                }
                task1.await()
                task2.await()
            }

            // TODO: Consider managing first run logic in MainActivity...
            if (!preferences.getBoolean("first_run_shown", false)) {
                preferences.edit { putBoolean("first_run_shown", true) }
                navController.navigate(
                    R.id.nav_action_login_setup, null, NavOptions.Builder()
                        .setPopUpTo(navController.graph.id, true)
                        .build()
                )
            } else {
                navController.navigate(
                    navController.graph.startDestinationId, null, NavOptions.Builder()
                        .setPopUpTo(navController.graph.id, true)
                        .build()
                )
            }
        }
        binding.loginButton.isEnabled = true
        Log.d("loginButton", "lifecycleScope: DONE")
    }

    private fun shouldRetryWithLocalNetworkPermission(host: String, error: String): Boolean {
        if (Build.VERSION.SDK_INT < 37) return false
        if (ContextCompat.checkSelfPermission(requireContext(), ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val e = error.lowercase()
        val looksBlocked = e.contains("permission") ||
            e.contains("eperm") ||
            e.contains("access denied") ||
            e.contains("blocked") ||
            e.contains("software caused connection abort")
        // Preflight catches obvious local hosts; this catches local hostnames we
        // couldn't classify (e.g. myserver.lan) when the OS blocks the connection.
        return isLocalNetworkHost(host) || looksBlocked
    }

    private fun shouldRequestLocalNetworkPermission(host: String): Boolean {
        if (Build.VERSION.SDK_INT < 37) return false
        if (ContextCompat.checkSelfPermission(requireContext(), ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return isLocalNetworkHost(host)
    }

    private fun isLocalNetworkHost(urlString: String): Boolean {
        val uri = runCatching { urlString.toUri() }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) {
            return true
        }
        if (host == "127.0.0.1" || host == "0.0.0.0" || host == "::1") return true

        val ipv4 = host.split('.')
        if (ipv4.size == 4 && ipv4.all { it.toIntOrNull() != null }) {
            val parts = ipv4.map { it.toInt() }
            val a = parts[0]
            val b = parts[1]
            return when {
                a == 10 -> true
                a == 127 -> true
                a == 169 && b == 254 -> true
                a == 192 && b == 168 -> true
                a == 172 && b in 16..31 -> true
                a == 100 && b in 64..127 -> true // CGNAT
                else -> false
            }
        }

        // IPv6 ULA/link-local (fc00::/7, fe80::/10) or other literal
        if (host.contains(':')) {
            return host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe8") ||
                host.startsWith("fe9") || host.startsWith("fea") || host.startsWith("feb")
        }

        // A bare hostname with no dot is commonly local (e.g. http://jammy:3000)
        if (!host.contains('.')) return true

        return false
    }

    private fun parseHost(urlString: String): String {
        try {
            var url = urlString.trim()
            if (url.isEmpty()) {
                return ""
            }
            if (!url.lowercase().startsWith("http")) {
                url = "https://$url"
            }
            if (url.toHttpUrlOrNull() == null) {
                return url
            }
            val uri = url.toUri()
            Log.d("parseHost", "uri: $uri")
            Log.d("parseHost", "uri.port: ${uri.port}")
            Log.d("parseHost", "uri.scheme: ${uri.scheme}")
            if (uri.scheme.isNullOrEmpty()) {
                return "https://"
            }
            Log.d("parseHost", "uri.host: ${uri.host}")
            if (uri.host.isNullOrEmpty()) {
                return "${uri.scheme}://"
            }
            Log.d("parseHost", "uri.path: ${uri.path}")

            val portPart = when (uri.port) {
                -1 -> ""
                80 -> ""
                443 -> ""
                else -> ":${uri.port}"
            }
            Log.d("parseHost", "portPart: $portPart")

            val result = "${uri.scheme}://${uri.host}${portPart}${uri.path}"
            Log.i("parseHost", "result: $result")
            return if (result.endsWith("/")) {
                result.dropLast(1)
            } else {
                result
            }
        } catch (e: Throwable) {
            Log.d("parseHost", "Exception: $e")
            return ""
        }
    }

    private fun showErrorAnimation(
        buttonView: View?,
        textView: TextView? = null,
        text: String? = null,
    ) {
        Log.d("loginFailed", "Context.loginFailed")
        textView?.let {
            it.text = text
            it.visibility = View.VISIBLE
        }
        val shake = buttonView?.let {
            ObjectAnimator.ofFloat(
                it, "translationX",
                0f, 25f, -25f, 20f, -20f, 15f, -15f, 6f, -6f, 0f
            )
        }
        shake?.duration = 800
        shake?.start()
        val red = ContextCompat.getColor(requireContext(), android.R.color.holo_red_dark)
        val original = ContextCompat.getColor(requireContext(), R.color.button_color)
        buttonView?.setBackgroundColor(red)
        lifecycleScope.launch {
            delay(700.milliseconds)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                buttonView?.setBackgroundColor(original)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            buttonView?.performHapticFeedback(HapticFeedbackConstants.REJECT)
        } else {
            buttonView?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }
}
