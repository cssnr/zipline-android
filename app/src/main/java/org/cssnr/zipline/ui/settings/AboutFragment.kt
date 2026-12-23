package org.cssnr.zipline.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.google.android.material.bottomnavigation.BottomNavigationView
import org.cssnr.zipline.R
import org.cssnr.zipline.databinding.FragmentAboutBinding

class AboutFragment : Fragment() {

    private var _binding: FragmentAboutBinding? = null
    private val binding get() = _binding!!

    private val navController by lazy { findNavController() }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        Log.d(LOG_TAG, "onCreateView: $savedInstanceState")
        _binding = FragmentAboutBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onDestroyView() {
        Log.d(LOG_TAG, "onDestroyView")
        super.onDestroyView()
        _binding = null
    }

    override fun onStart() {
        super.onStart()
        Log.d(LOG_TAG, "onStart: $arguments")
        if (arguments?.getBoolean("hide_bottom_nav") == true) {
            Log.d(LOG_TAG, "BottomNavigationView = View.GONE")
            requireActivity().findViewById<BottomNavigationView>(R.id.bottom_nav).visibility =
                View.GONE
        }
    }

    override fun onStop() {
        Log.d(LOG_TAG, "onStop - Show UI")
        requireActivity().findViewById<BottomNavigationView>(R.id.bottom_nav).visibility =
            View.VISIBLE
        super.onStop()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        Log.d(LOG_TAG, "onViewCreated: $savedInstanceState")

        binding.goBack.setOnClickListener {
            Log.d(LOG_TAG, "binding.goBack: navController.navigateUp()")
            navController.navigateUp()
        }

        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            Log.d(LOG_TAG, "insets: top=${bars.top} bottom=${bars.bottom}")
            v.updatePadding(top = bars.top)
            if (arguments?.getBoolean("hide_bottom_nav") == true) {
                v.updatePadding(bottom = bars.bottom)
            }
            insets
        }

        val ctx = requireContext()
        val packageInfo = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        val version = getString(
            R.string.version_code_string,
            packageInfo.versionName,
            PackageInfoCompat.getLongVersionCode(packageInfo).toString(),
        )
        binding.appVersion.text = "v$version"
        binding.appIdentifier.text = ctx.packageName

        val versionName = packageInfo.versionName
        val releaseUrl = if (versionName.isNullOrBlank()) {
            "${getString(R.string.github_url)}/releases"
        } else {
            "${getString(R.string.github_url)}/releases/tag/$versionName"
        }
        binding.appVersion.setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, releaseUrl.toUri()))
        }
        binding.appIcon.setOnClickListener {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", ctx.packageName, null)
            }
            startActivity(intent)
        }
        binding.linkWebsite.setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, getString(R.string.website_url).toUri()))
        }
        binding.linkGithub.setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, getString(R.string.github_url).toUri()))
        }
        binding.linkDiscord.setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, DISCORD_URL.toUri()))
        }
    }

    companion object {
        private const val LOG_TAG = "AboutFragment"
        private const val DISCORD_URL = "https://discord.gg/wXy6m2X8wY"
    }
}
