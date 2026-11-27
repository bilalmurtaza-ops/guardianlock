package com.guardianlock.app.ui

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.guardianlock.app.R
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.security.UnlockTracker
import com.guardianlock.app.service.AppLockService

class MainActivity : AppCompatActivity() {

    private lateinit var prefManager: PreferenceManager
    private lateinit var tabBar: LiquidGlassTabBar
    private lateinit var viewPager: ViewPager2

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        prefManager = PreferenceManager.getInstance(this)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.mainRoot)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        tabBar = findViewById(R.id.tabBar)
        viewPager = findViewById(R.id.viewPager)

        setupViewPager()
        wireTabBar()
        startLockService()
    }

    override fun onStart() {
        super.onStart()
        if (prefManager.isSetupComplete && !UnlockTracker.isSelfUnlocked) {
            if (UnlockTracker.awaitingPermissionReturn) {
                UnlockTracker.awaitingPermissionReturn = false
                UnlockTracker.isSelfUnlocked = true
            } else {
                startActivity(Intent(this, PinSetupActivity::class.java))
                finish()
            }
        }
    }

    private fun setupViewPager() {
        viewPager.adapter = object : FragmentStateAdapter(this) {
            override fun getItemCount() = 3
            override fun createFragment(position: Int): Fragment = when (position) {
                0 -> AppsFragment()
                1 -> PermsFragment()
                else -> AuthFragment()
            }
        }
        viewPager.offscreenPageLimit = 2

        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(
                position: Int, positionOffset: Float, positionOffsetPixels: Int
            ) {
                tabBar.indicatorPosition = position + positionOffset
            }
        })
    }

    private fun wireTabBar() {
        tabBar.onTabSelected = { index ->
            viewPager.setCurrentItem(index, true)
        }

        tabBar.onDragStart = {
            if (!viewPager.isFakeDragging) {
                viewPager.beginFakeDrag()
            }
        }
        tabBar.onDragBy = { deltaTabBarPx ->
            if (viewPager.isFakeDragging) {
                val pageW = viewPager.width.toFloat()
                val tabW = tabBar.tabSlotWidth
                if (tabW > 0f) {
                    viewPager.fakeDragBy(-deltaTabBarPx * (pageW / tabW))
                }
            }
        }
        tabBar.onDragEnd = {
            if (viewPager.isFakeDragging) {
                viewPager.endFakeDrag()
            }
        }
    }

    private fun startLockService() {
        try {
            val intent = Intent(this, AppLockService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (_: Exception) {
        }
    }
}
