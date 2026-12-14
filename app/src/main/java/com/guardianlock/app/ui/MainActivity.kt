package com.guardianlock.app.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.databinding.ActivityMainBinding
import com.guardianlock.app.security.UnlockTracker
import com.guardianlock.app.service.AppLockService

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefManager: PreferenceManager
    private var pageChangeCallback: ViewPager2.OnPageChangeCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )

        prefManager = PreferenceManager.getInstance(this)
        prefManager.ensureLoadedBlocking()
        if (!ensureAuthorized()) {
            return
        }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.mainRoot) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        setupViewPager()
        wireTabBar()
        startLockService()
    }

    override fun onStart() {
        super.onStart()
        if (::prefManager.isInitialized) {
            ensureAuthorized()
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !UnlockTracker.hasValidPermissionReturn()) {
            UnlockTracker.revokeSelfUnlock()
        }
    }

    override fun onDestroy() {
        pageChangeCallback?.let { cb ->
            if (::binding.isInitialized) {
                binding.viewPager.unregisterOnPageChangeCallback(cb)
            }
        }
        pageChangeCallback = null
        super.onDestroy()
    }

    private fun ensureAuthorized(): Boolean {
        if (!prefManager.isSetupComplete || UnlockTracker.isSelfUnlocked) {
            return true
        }
        if (UnlockTracker.consumePermissionReturnIfValid()) {
            UnlockTracker.isSelfUnlocked = true
            return true
        }
        startActivity(Intent(this, PinSetupActivity::class.java))
        finish()
        return false
    }

    private fun setupViewPager() {
        binding.viewPager.adapter = object : FragmentStateAdapter(this) {
            override fun getItemCount() = 3
            override fun createFragment(position: Int): Fragment = when (position) {
                0 -> AppsFragment()
                1 -> PermsFragment()
                else -> AuthFragment()
            }
        }
        binding.viewPager.offscreenPageLimit = 2

        val callback = object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(
                position: Int,
                positionOffset: Float,
                positionOffsetPixels: Int,
            ) {
                binding.tabBar.indicatorPosition = position + positionOffset
            }
        }
        pageChangeCallback = callback
        binding.viewPager.registerOnPageChangeCallback(callback)
        binding.tabBar.indicatorPosition = binding.viewPager.currentItem.toFloat()
    }

    private fun wireTabBar() {
        binding.tabBar.onTabSelected = { index ->
            binding.viewPager.setCurrentItem(index, true)
        }

        binding.tabBar.onDragStart = {
            if (!binding.viewPager.isFakeDragging) {
                binding.viewPager.beginFakeDrag()
            }
        }
        binding.tabBar.onDragBy = { deltaTabBarPx ->
            if (binding.viewPager.isFakeDragging) {
                val pageW = binding.viewPager.width.toFloat()
                val tabW = binding.tabBar.tabSlotWidth
                if (tabW > 0f) {
                    binding.viewPager.fakeDragBy(-deltaTabBarPx * (pageW / tabW))
                }
            }
        }
        binding.tabBar.onDragEnd = {
            if (binding.viewPager.isFakeDragging) {
                binding.viewPager.endFakeDrag()
            }
        }
    }

    private fun startLockService() {
        try {
            startForegroundService(Intent(this, AppLockService::class.java))
        } catch (_: Exception) {
        }
    }
}
