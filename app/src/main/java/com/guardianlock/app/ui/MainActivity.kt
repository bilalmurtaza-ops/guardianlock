package com.guardianlock.app.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.guardianlock.app.R
import com.guardianlock.app.service.AppLockService

class MainActivity : AppCompatActivity() {

    private lateinit var tabBar: LiquidGlassTabBar
    private lateinit var viewPager: ViewPager2

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tabBar = findViewById(R.id.tabBar)
        viewPager = findViewById(R.id.viewPager)

        setupViewPager()
        wireTabBar()
        startLockService()
    }

    // ── ViewPager2 ───────────────────────────────────────────────────────

    private fun setupViewPager() {
        viewPager.adapter = object : FragmentStateAdapter(this) {
            override fun getItemCount() = 3
            override fun createFragment(position: Int): Fragment = when (position) {
                0 -> AppsFragment()
                1 -> PermsFragment()
                else -> AuthFragment()
            }
        }
        viewPager.offscreenPageLimit = 2 // keep all 3 pages alive

        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(
                position: Int, positionOffset: Float, positionOffsetPixels: Int
            ) {
                tabBar.indicatorPosition = position + positionOffset
            }
        })
    }

    // ── Tab bar wiring ───────────────────────────────────────────────────

    private fun wireTabBar() {
        // Click → navigate
        tabBar.onTabSelected = { index ->
            viewPager.setCurrentItem(index, true)
        }

        // Drag on tab bar → forward to ViewPager2 via fake-drag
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

    // ── Service ──────────────────────────────────────────────────────────

    private fun startLockService() {
        val intent = Intent(this, AppLockService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }
}
