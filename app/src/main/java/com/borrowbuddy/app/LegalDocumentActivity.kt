package com.borrowbuddy.app

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.borrowbuddy.app.databinding.ActivityLegalDocumentBinding
import com.borrowbuddy.app.databinding.ItemLegalSectionBinding
import com.borrowbuddy.app.model.LegalDocument
import com.borrowbuddy.app.model.LegalDocumentType
import com.borrowbuddy.app.model.LegalDocuments
import com.borrowbuddy.app.model.LegalParagraph
import com.borrowbuddy.app.model.LegalSection

/**
 * Reusable viewer activity for BorrowBuddy legal and policy documents
 * (Privacy Policy and Terms & Conditions).
 */
class LegalDocumentActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_DOCUMENT_TYPE = "EXTRA_DOCUMENT_TYPE"

        fun createIntent(context: Context, documentType: LegalDocumentType): Intent {
            return Intent(context, LegalDocumentActivity::class.java).apply {
                putExtra(EXTRA_DOCUMENT_TYPE, documentType.name)
            }
        }

        fun openPrivacyPolicy(context: Context) {
            context.startActivity(createIntent(context, LegalDocumentType.PRIVACY_POLICY))
        }

        fun openTermsAndConditions(context: Context) {
            context.startActivity(createIntent(context, LegalDocumentType.TERMS_AND_CONDITIONS))
        }

        internal fun resolveDocumentType(rawType: String?): LegalDocumentType {
            val clean = rawType?.trim()?.uppercase().orEmpty()
            return LegalDocumentType.entries.firstOrNull { it.name == clean }
                ?: LegalDocumentType.PRIVACY_POLICY
        }
    }

    private lateinit var binding: ActivityLegalDocumentBinding
    private var currentType: LegalDocumentType = LegalDocumentType.PRIVACY_POLICY

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        binding = ActivityLegalDocumentBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootLegalDocument) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, systemBars.top, 0, systemBars.bottom)
            insets
        }

        currentType = resolveDocumentType(intent.getStringExtra(EXTRA_DOCUMENT_TYPE))

        setupHeader()
        renderDocument(LegalDocuments.getDocument(currentType))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        currentType = resolveDocumentType(intent.getStringExtra(EXTRA_DOCUMENT_TYPE))
        renderDocument(LegalDocuments.getDocument(currentType))
    }

    private fun setupHeader() {
        binding.btnBack.setOnClickListener {
            finish()
        }
    }

    private fun renderDocument(document: LegalDocument) {
        val otherType = if (document.type == LegalDocumentType.PRIVACY_POLICY) {
            LegalDocumentType.TERMS_AND_CONDITIONS
        } else {
            LegalDocumentType.PRIVACY_POLICY
        }
        val otherTitle = LegalDocuments.getDocument(otherType).title

        with(binding) {
            tvHeaderTitle.text = document.title
            tvHeaderSubtitle.text = "Version ${document.version} • Effective ${document.effectiveDate}"
            ivDocumentBadgeIcon.setImageResource(
                if (document.type == LegalDocumentType.PRIVACY_POLICY) {
                    R.drawable.ic_shield
                } else {
                    R.drawable.ic_lock
                }
            )
            tvDocMetaTitle.text = "BorrowBuddy ${document.title}"
            tvDocMetaDate.text = "Version ${document.version} • Effective ${document.effectiveDate}"
            tvDocMetaSummary.text = document.summary

            layoutSectionsContainer.removeAllViews()
            val inflater = LayoutInflater.from(this@LegalDocumentActivity)
            document.sections.forEach { section ->
                val sectionBinding = ItemLegalSectionBinding.inflate(inflater, layoutSectionsContainer, false)
                bindSection(sectionBinding, section)
                layoutSectionsContainer.addView(sectionBinding.root)
            }

            tvFooterNotice.text = document.footerNote
            tvSupportEmail.text = "Support: ${document.supportEmail}"
            btnSwitchDocument.text = "Read $otherTitle"
            btnSwitchDocument.setOnClickListener {
                currentType = otherType
                renderDocument(LegalDocuments.getDocument(otherType))
                scrollLegalContent.scrollTo(0, 0)
            }
        }
    }

    private fun bindSection(sectionBinding: ItemLegalSectionBinding, section: LegalSection) {
        sectionBinding.tvSectionHeading.text = section.heading
        sectionBinding.layoutSectionBody.removeAllViews()

        section.paragraphs.forEachIndexed { index, block ->
            val topMarginDp = when {
                index == 0 -> 8
                block is LegalParagraph.Subheading -> 12
                block is LegalParagraph.Bullet -> 4
                else -> 8
            }
            val view = when (block) {
                is LegalParagraph.Subheading -> createSubheadingView(block.text, topMarginDp)
                is LegalParagraph.Body -> createBodyTextView(block.text, topMarginDp)
                is LegalParagraph.Bullet -> createBulletView(block.text, topMarginDp)
            }
            sectionBinding.layoutSectionBody.addView(view)
        }
    }

    private fun createSubheadingView(text: String, topMarginDp: Int): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(ContextCompat.getColor(context, R.color.brand_navy))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-bold", Typeface.BOLD)
            setLineSpacing(dpToPx(2).toFloat(), 1.0f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dpToPx(topMarginDp)
            }
        }
    }

    private fun createBodyTextView(text: String, topMarginDp: Int): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(ContextCompat.getColor(context, R.color.text_dark))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setLineSpacing(dpToPx(3).toFloat(), 1.0f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dpToPx(topMarginDp)
            }
        }
    }

    private fun createBulletView(text: String, topMarginDp: Int): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dpToPx(topMarginDp)
            }
        }

        val bulletMark = TextView(this).apply {
            this.text = "•"
            setTextColor(ContextCompat.getColor(context, R.color.brand_blue))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-bold", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                dpToPx(16),
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val bulletBody = TextView(this).apply {
            this.text = text
            setTextColor(ContextCompat.getColor(context, R.color.text_dark))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setLineSpacing(dpToPx(3).toFloat(), 1.0f)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1.0f
            )
        }

        row.addView(bulletMark)
        row.addView(bulletBody)
        return row
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            resources.displayMetrics
        ).toInt()
    }
}
