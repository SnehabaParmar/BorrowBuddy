package com.borrowbuddy.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.borrowbuddy.app.databinding.ActivityMainBinding
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.GlanceRequest
import com.borrowbuddy.app.ui.ActionChoiceBottomSheetFragment
import com.borrowbuddy.app.ui.ExchangesFragment
import com.borrowbuddy.app.ui.ExploreFragment
import com.borrowbuddy.app.ui.HomeFragment
import com.borrowbuddy.app.ui.ProfileFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var homeFragment: HomeFragment? = null
    private var exploreFragment: ExploreFragment? = null
    private var exchangesFragment: ExchangesFragment? = null
    private var profileFragment: ProfileFragment? = null
    private var activeTabTag: String = HOME_TAG

    companion object {
        private const val HOME_TAG = "HOME_TAG"
        private const val EXPLORE_TAG = "EXPLORE_TAG"
        private const val EXCHANGES_TAG = "EXCHANGES_TAG"
        private const val PROFILE_TAG = "PROFILE_TAG"
        private const val STATE_ACTIVE_TAB_TAG = "STATE_ACTIVE_TAB_TAG"
    }

    private val listItemLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val data = result.data ?: return@registerForActivityResult
                val newItem = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    data.getSerializableExtra("EXTRA_NEW_ITEM", CampusItem::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    data.getSerializableExtra("EXTRA_NEW_ITEM") as? CampusItem
                }

                // Switch to Home tab to show new listing
                binding.curvedBottomNav.selectTab(0)
                if (newItem != null) {
                    val currentHome = (supportFragmentManager.findFragmentByTag(HOME_TAG) as? HomeFragment)
                        ?: homeFragment
                    currentHome?.addNewItem(newItem)
                }
            }
        }

    private val requestItemLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val data = result.data ?: return@registerForActivityResult
                val reqId = data.getStringExtra("EXTRA_REQ_ID")?.takeIf { it.isNotBlank() }
                    ?: ("req_" + System.currentTimeMillis())
                val item = data.getStringExtra("EXTRA_REQ_ITEM") ?: return@registerForActivityResult
                val location = data.getStringExtra("EXTRA_REQ_LOCATION") ?: "College Library"
                val name = data.getStringExtra("EXTRA_REQ_NAME") ?: "Harsh"
                val avatar = data.getStringExtra("EXTRA_REQ_AVATAR") ?: "H"
                val neededBy = data.getStringExtra("EXTRA_REQ_NEEDED_BY") ?: "ASAP"
                val desc = data.getStringExtra("EXTRA_REQ_DESC").orEmpty()
                val qty = data.getIntExtra("EXTRA_REQ_QTY", 1)
                val exp = data.getIntExtra("EXTRA_REQ_EXP", 24)
                val createdAt = data.getLongExtra("EXTRA_REQ_CREATED_AT", System.currentTimeMillis())

                val currentUid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: ""

                val newReq = GlanceRequest(
                    id = reqId,
                    name = name,
                    location = location,
                    item = item,
                    avatarLetter = avatar,
                    description = desc,
                    neededBy = neededBy,
                    quantity = qty,
                    expirationHours = exp,
                    state = "ACTIVE",
                    createdAt = createdAt,
                    requesterUid = currentUid
                )

                binding.curvedBottomNav.selectTab(0)
                val currentHome = (supportFragmentManager.findFragmentByTag(HOME_TAG) as? HomeFragment)
                    ?: homeFragment
                currentHome?.addCampusRequest(newReq)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Reliable startup profile synchronization off critical UI thread for disk checks
        val currentUser = try { com.google.firebase.auth.FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
        val startupUid = currentUser?.uid
        lifecycleScope.launch(Dispatchers.IO) {
            com.borrowbuddy.app.model.StudentProfileRepository.initLocalPhoto(applicationContext, startupUid)
        }
        com.borrowbuddy.app.model.StudentProfileRepository.syncWithFirebase(currentUser)
        com.borrowbuddy.app.model.ExchangeRepository.startListening()
        com.borrowbuddy.app.model.NotificationRepository.startListening()

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.fragmentContainer) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, systemBars.top, 0, 0)
            insets
        }

        setupCurvedNavigation()

        // Handle system back navigation: return to Home (Tab 0) if on secondary tabs
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.curvedBottomNav.getSelectedTab() != 0) {
                    navigateToTab(0)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        if (savedInstanceState == null) {
            val initialHome = HomeFragment()
            homeFragment = initialHome
            activeTabTag = HOME_TAG
            supportFragmentManager.beginTransaction()
                .add(R.id.fragmentContainer, initialHome, HOME_TAG)
                .setMaxLifecycle(initialHome, Lifecycle.State.RESUMED)
                .commit()
            val initialTab = intent.getIntExtra("EXTRA_NAVIGATE_TAB", -1)
            if (initialTab >= 0) {
                navigateToTab(initialTab)
            }
        } else {
            homeFragment = supportFragmentManager.findFragmentByTag(HOME_TAG) as? HomeFragment
            exploreFragment = supportFragmentManager.findFragmentByTag(EXPLORE_TAG) as? ExploreFragment
            exchangesFragment = supportFragmentManager.findFragmentByTag(EXCHANGES_TAG) as? ExchangesFragment
            profileFragment = supportFragmentManager.findFragmentByTag(PROFILE_TAG) as? ProfileFragment
            activeTabTag = savedInstanceState.getString(STATE_ACTIVE_TAB_TAG) ?: HOME_TAG
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ACTIVE_TAB_TAG, activeTabTag)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val tab = intent.getIntExtra("EXTRA_NAVIGATE_TAB", -1)
        if (tab >= 0) {
            navigateToTab(tab)
        }
    }

    private fun setupCurvedNavigation() {
        binding.curvedBottomNav.setOnTabSelectedListener { index ->
            when (index) {
                0 -> {
                    val frag = homeFragment
                        ?: (supportFragmentManager.findFragmentByTag(HOME_TAG) as? HomeFragment)
                        ?: HomeFragment().also { homeFragment = it }
                    switchFragment(frag, HOME_TAG)
                }
                1 -> {
                    val frag = exploreFragment
                        ?: (supportFragmentManager.findFragmentByTag(EXPLORE_TAG) as? ExploreFragment)
                        ?: ExploreFragment().also { exploreFragment = it }
                    switchFragment(frag, EXPLORE_TAG)
                }
                3 -> {
                    val frag = exchangesFragment
                        ?: (supportFragmentManager.findFragmentByTag(EXCHANGES_TAG) as? ExchangesFragment)
                        ?: ExchangesFragment().also { exchangesFragment = it }
                    switchFragment(frag, EXCHANGES_TAG)
                }
                4 -> {
                    val frag = profileFragment
                        ?: (supportFragmentManager.findFragmentByTag(PROFILE_TAG) as? ProfileFragment)
                        ?: ProfileFragment().also { profileFragment = it }
                    switchFragment(frag, PROFILE_TAG)
                }
            }
        }

        binding.curvedBottomNav.setOnCenterAddClickListener {
            val choiceSheet = ActionChoiceBottomSheetFragment(
                onChooseLend = {
                    val intent = Intent(this, ListItemActivity::class.java)
                    listItemLauncher.launch(intent)
                },
                onChooseRequest = {
                    val intent = Intent(this, RequestItemActivity::class.java)
                    requestItemLauncher.launch(intent)
                }
            )
            choiceSheet.show(supportFragmentManager, "ActionChoiceBottomSheet")
        }
    }

    fun navigateToTab(index: Int) {
        binding.curvedBottomNav.selectTab(index)
    }

    private fun switchFragment(target: Fragment, tag: String) {
        if (activeTabTag == tag && target.isAdded && !target.isHidden) return

        val transaction = supportFragmentManager.beginTransaction()
            .setReorderingAllowed(true)

        // Hide currently visible fragments without destroying their view hierarchies
        listOf(HOME_TAG, EXPLORE_TAG, EXCHANGES_TAG, PROFILE_TAG).forEach { existingTag ->
            if (existingTag != tag) {
                supportFragmentManager.findFragmentByTag(existingTag)?.let { existing ->
                    if (!existing.isHidden) {
                        transaction.hide(existing)
                    }
                    if (existing.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        transaction.setMaxLifecycle(existing, Lifecycle.State.STARTED)
                    }
                }
            }
        }

        if (target.isAdded) {
            transaction.show(target)
        } else {
            transaction.add(R.id.fragmentContainer, target, tag)
        }
        transaction.setMaxLifecycle(target, Lifecycle.State.RESUMED)
        activeTabTag = tag
        transaction.commit()
    }
}
