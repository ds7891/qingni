package com.qingni.bs

import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.google.android.material.bottomnavigation.BottomNavigationView
import rikka.shizuku.Shizuku
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var container: FrameLayout
    private lateinit var bottomNav: BottomNavigationView
    private var currentTag = "terminal"

    private val permListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        val granted = grantResult == PackageManager.PERMISSION_GRANTED
        Toast.makeText(this, if (granted) "Shizuku 已授权" else "Shizuku 授权被拒绝", Toast.LENGTH_SHORT).show()
        refreshCurrent()
    }
    private val binderReceived = Shizuku.OnBinderReceivedListener { refreshCurrent() }
    private val binderDead = Shizuku.OnBinderDeadListener { refreshCurrent() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        container = FrameLayout(this).apply {
            id = View.generateViewId()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        bottomNav = BottomNavigationView(this).apply {
            menu.apply {
                add(0, 1, 0, "终端").setIcon(android.R.drawable.ic_menu_edit)
                add(0, 2, 1, "权限").setIcon(android.R.drawable.ic_lock_lock)
                add(0, 3, 2, "APK").setIcon(android.R.drawable.ic_menu_save)
                add(0, 4, 3, "能力").setIcon(android.R.drawable.ic_menu_manage)
                add(0, 5, 4, "更多").setIcon(android.R.drawable.ic_menu_more)
            }
        }
        root.addView(container)
        root.addView(bottomNav)
        setContentView(root)

        bottomNav.setOnItemSelectedListener { item ->
            val tag = when (item.itemId) {
                1 -> "terminal"; 2 -> "permissions"; 3 -> "apk"; 4 -> "features"; else -> "more"
            }
            switchTo(tag)
            true
        }
        try {
            Shizuku.addRequestPermissionResultListener(permListener)
            Shizuku.addBinderReceivedListener(binderReceived)
            Shizuku.addBinderDeadListener(binderDead)
        } catch (_: Throwable) {}
        switchTo("terminal")
    }

    private fun switchTo(tag: String) {
        if (tag == currentTag && supportFragmentManager.findFragmentByTag(tag) != null) return
        currentTag = tag
        val frag: Fragment = when (tag) {
            "permissions" -> PermissionFragment()
            "apk" -> ApkFragment()
            "features" -> FeatureFragment()
            "more" -> MoreFragment()
            else -> TerminalFragment()
        }
        supportFragmentManager.beginTransaction().replace(container.id, frag, tag).commitAllowingStateLoss()
    }

    private fun refreshCurrent() {
        val frag = supportFragmentManager.findFragmentByTag(currentTag)
        if (frag is Refreshable) frag.onRefresh()
    }

    override fun onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(permListener)
            Shizuku.removeBinderReceivedListener(binderReceived)
            Shizuku.removeBinderDeadListener(binderDead)
        } catch (_: Throwable) {}
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 让 WebView 优先处理返回
        val frag = supportFragmentManager.findFragmentByTag(currentTag)
        if (frag is MoreFragment && frag.handleBack()) return
        super.onBackPressed()
    }
}

interface Refreshable { fun onRefresh() }
