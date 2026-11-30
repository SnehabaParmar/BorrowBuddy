package com.borrowbuddy.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import com.borrowbuddy.app.databinding.FragmentBottomSheetHandoverVerificationBinding
import com.borrowbuddy.app.util.QRCodeHelper
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

enum class HandoverVerificationMethod {
    QR_SCAN,
    MANUAL_OTP
}

data class HandoverVerificationResult(
    val exchangeId: String,
    val pin: String,
    val method: HandoverVerificationMethod
)

sealed class VerificationCaptureOutcome {
    data class Valid(val result: HandoverVerificationResult) : VerificationCaptureOutcome()
    data class Error(val message: String) : VerificationCaptureOutcome()
}

internal object HandoverVerificationValidator {

    private val ASCII_FOUR_DIGITS_REGEX = Regex("^[0-9]{4}$")

    /**
     * Validates that [rawPin] consists of exactly 4 ASCII digits (0-9).
     */
    fun isValidAsciiPin(rawPin: String?): Boolean {
        val candidate = rawPin ?: return false
        return ASCII_FOUR_DIGITS_REGEX.matches(candidate)
    }

    /**
     * Validates manual 4-digit OTP entry and builds a [VerificationCaptureOutcome].
     * Trims accidental outer whitespace cleanly while strictly rejecting non-ASCII digits,
     * wrong lengths, or internal whitespace.
     */
    fun validateManualOtp(
        rawPin: String?,
        exchangeId: String? = null
    ): VerificationCaptureOutcome {
        val pin = rawPin?.trim().orEmpty()
        if (!isValidAsciiPin(pin)) {
            return VerificationCaptureOutcome.Error(
                "Enter the 4-digit handover PIN shown on the borrower's pass."
            )
        }
        return VerificationCaptureOutcome.Valid(
            HandoverVerificationResult(
                exchangeId = exchangeId?.trim().orEmpty(),
                pin = pin,
                method = HandoverVerificationMethod.MANUAL_OTP
            )
        )
    }

    /**
     * Resolves a scanned barcode string safely from nullable [rawValue] / [displayValue].
     */
    fun extractRawQrValue(rawValue: String?, displayValue: String?): String? {
        return rawValue?.takeIf { it.isNotBlank() } ?: displayValue?.takeIf { it.isNotBlank() }
    }

    /**
     * Parses a scanned QR string using [QRCodeHelper.parseHandoverPayload], rejecting
     * malformed payloads or passes belonging to a different [expectedExchangeId].
     */
    fun validateScannedQr(
        rawQrValue: String?,
        expectedExchangeId: String? = null
    ): VerificationCaptureOutcome {
        val parsed = QRCodeHelper.parseHandoverPayload(rawQrValue)
            ?: return VerificationCaptureOutcome.Error(
                "Invalid handover QR code. Ask the borrower to show their BorrowBuddy Exchange Pass or enter the 4-digit PIN."
            )

        val expectedId = expectedExchangeId?.trim().orEmpty()
        if (expectedId.isNotEmpty() && parsed.exchangeId != expectedId) {
            return VerificationCaptureOutcome.Error(
                "This QR pass is for a different exchange. Scan the borrower's pass for this item or enter the 4-digit PIN."
            )
        }

        return VerificationCaptureOutcome.Valid(
            HandoverVerificationResult(
                exchangeId = parsed.exchangeId,
                pin = parsed.pin,
                method = HandoverVerificationMethod.QR_SCAN
            )
        )
    }

    /**
     * Parses a fragment result bundle produced by [HandoverVerificationBottomSheetFragment].
     * Returns `(targetExchangeId, result)` or `null` if required fields are missing or invalid.
     */
    fun parseFragmentResult(
        targetExchangeId: String?,
        capturedExchangeId: String?,
        rawPin: String?,
        rawMethod: String?
    ): Pair<String, HandoverVerificationResult>? {
        val methodName = rawMethod?.trim()?.uppercase().orEmpty()
        val method = HandoverVerificationMethod.entries.firstOrNull { it.name == methodName } ?: return null
        val pin = rawPin?.trim().orEmpty()
        if (!isValidAsciiPin(pin)) return null

        val capturedId = capturedExchangeId?.trim().orEmpty()
        if (method == HandoverVerificationMethod.QR_SCAN && capturedId.isEmpty()) return null

        val resolvedTargetId = targetExchangeId?.trim()?.takeIf { it.isNotEmpty() } ?: capturedId
        if (resolvedTargetId.isEmpty()) return null

        val resultExchangeId = if (capturedId.isNotEmpty()) capturedId else resolvedTargetId
        return resolvedTargetId to HandoverVerificationResult(
            exchangeId = resultExchangeId,
            pin = pin,
            method = method
        )
    }
}

class HandoverVerificationBottomSheetFragment(
    private val expectedExchangeId: String = "",
    private val itemTitle: String = "",
    private val borrowerName: String = "",
    private var onVerificationCaptured: ((HandoverVerificationResult) -> Unit)? = null
) : BottomSheetDialogFragment() {

    fun interface OnVerificationCapturedListener {
        fun onVerificationCaptured(result: HandoverVerificationResult)
    }

    companion object {
        const val REQUEST_KEY = "handover_verification_result"
        const val BUNDLE_TARGET_EXCHANGE_ID = "target_exchange_id"
        const val BUNDLE_EXCHANGE_ID = "exchange_id"
        const val BUNDLE_PIN = "pin"
        const val BUNDLE_METHOD = "method"

        private const val ARG_EXCHANGE_ID = "arg_exchange_id"
        private const val ARG_ITEM_TITLE = "arg_item_title"
        private const val ARG_BORROWER_NAME = "arg_borrower_name"

        fun newInstance(
            expectedExchangeId: String = "",
            itemTitle: String = "",
            borrowerName: String = "",
            listener: OnVerificationCapturedListener? = null
        ): HandoverVerificationBottomSheetFragment {
            return HandoverVerificationBottomSheetFragment(
                expectedExchangeId = expectedExchangeId,
                itemTitle = itemTitle,
                borrowerName = borrowerName,
                onVerificationCaptured = listener?.let { cb -> { result -> cb.onVerificationCaptured(result) } }
            ).apply {
                arguments = Bundle().apply {
                    putString(ARG_EXCHANGE_ID, expectedExchangeId)
                    putString(ARG_ITEM_TITLE, itemTitle)
                    putString(ARG_BORROWER_NAME, borrowerName)
                }
            }
        }

        fun parseFragmentResult(bundle: Bundle): Pair<String, HandoverVerificationResult>? {
            return HandoverVerificationValidator.parseFragmentResult(
                targetExchangeId = bundle.getString(BUNDLE_TARGET_EXCHANGE_ID),
                capturedExchangeId = bundle.getString(BUNDLE_EXCHANGE_ID),
                rawPin = bundle.getString(BUNDLE_PIN),
                rawMethod = bundle.getString(BUNDLE_METHOD)
            )
        }
    }

    private var _binding: FragmentBottomSheetHandoverVerificationBinding? = null
    private val binding get() = _binding!!
    private var resultDelivered = false

    private val resolvedExchangeId: String
        get() = (arguments?.getString(ARG_EXCHANGE_ID) ?: expectedExchangeId).trim()

    private val resolvedItemTitle: String
        get() = (arguments?.getString(ARG_ITEM_TITLE) ?: itemTitle).trim()

    private val resolvedBorrowerName: String
        get() = (arguments?.getString(ARG_BORROWER_NAME) ?: borrowerName).trim()

    fun setOnVerificationCapturedListener(listener: OnVerificationCapturedListener?) {
        onVerificationCaptured = listener?.let { cb -> { result -> cb.onVerificationCaptured(result) } }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBottomSheetHandoverVerificationBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        with(binding) {
            val titleText = resolvedItemTitle
            val borrowerText = resolvedBorrowerName
            tvVerifySubtitle.text = when {
                titleText.isNotBlank() && borrowerText.isNotBlank() ->
                    "Scan ${borrowerText}'s QR pass for \"${titleText}\" or enter their 4-digit PIN."
                titleText.isNotBlank() ->
                    "Scan the borrower's QR pass for \"${titleText}\" or enter their 4-digit PIN."
                else ->
                    "Scan the borrower's QR pass or enter their 4-digit handover PIN."
            }

            etHandoverPin.doAfterTextChanged {
                tilHandoverPin.error = null
                clearErrorBanner()
            }

            etHandoverPin.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    submitManualOtp()
                    true
                } else {
                    false
                }
            }

            btnScanQrPass.setOnClickListener {
                launchQrScanner()
            }

            btnSubmitHandoverPin.setOnClickListener {
                submitManualOtp()
            }

            btnCancelVerification.setOnClickListener {
                safeDismiss()
            }

            btnCloseVerification.setOnClickListener {
                safeDismiss()
            }
        }
    }

    private fun launchQrScanner() {
        val appCtx = context?.applicationContext ?: return
        clearErrorBanner()
        binding.tilHandoverPin.error = null

        val playServicesAvailable = try {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(appCtx) == ConnectionResult.SUCCESS
        } catch (_: Exception) {
            false
        }
        if (!playServicesAvailable) {
            showError("QR scanner requires Google Play Services. Enter the borrower's 4-digit PIN manually.")
            return
        }

        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()

        binding.btnScanQrPass.isEnabled = false
        try {
            val scanner = GmsBarcodeScanning.getClient(appCtx, options)
            scanner.startScan()
                .addOnSuccessListener { barcode ->
                    if (!isAdded || _binding == null) return@addOnSuccessListener
                    binding.btnScanQrPass.isEnabled = true
                    val scannedValue = HandoverVerificationValidator.extractRawQrValue(
                        rawValue = barcode?.rawValue,
                        displayValue = barcode?.displayValue
                    )
                    handleScannedQrValue(scannedValue)
                }
                .addOnCanceledListener {
                    val activeCtx = context
                    if (!isAdded || _binding == null || activeCtx == null) return@addOnCanceledListener
                    binding.btnScanQrPass.isEnabled = true
                    Toast.makeText(
                        activeCtx,
                        "QR scan cancelled. Try again or enter the 4-digit PIN.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                .addOnFailureListener { e ->
                    if (!isAdded || _binding == null) return@addOnFailureListener
                    binding.btnScanQrPass.isEnabled = true
                    val detail = e.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: "Google Play Services scanner unavailable"
                    showError("Unable to open QR scanner ($detail). Enter the 4-digit PIN manually.")
                }
        } catch (e: Exception) {
            if (!isAdded || _binding == null) return
            binding.btnScanQrPass.isEnabled = true
            val detail = e.localizedMessage?.takeIf { it.isNotBlank() }
                ?: "QR scanner is unavailable on this device"
            showError("Unable to open QR scanner ($detail). Enter the 4-digit PIN manually.")
        }
    }

    private fun handleScannedQrValue(rawValue: String?) {
        when (val outcome = HandoverVerificationValidator.validateScannedQr(rawValue, resolvedExchangeId)) {
            is VerificationCaptureOutcome.Valid -> deliverCapturedResult(outcome.result)
            is VerificationCaptureOutcome.Error -> showError(outcome.message)
        }
    }

    private fun submitManualOtp() {
        val rawPin = binding.etHandoverPin.text?.toString()
        when (val outcome = HandoverVerificationValidator.validateManualOtp(rawPin, resolvedExchangeId)) {
            is VerificationCaptureOutcome.Valid -> {
                binding.tilHandoverPin.error = null
                deliverCapturedResult(outcome.result)
            }
            is VerificationCaptureOutcome.Error -> {
                binding.tilHandoverPin.error = outcome.message
                showError(outcome.message)
            }
        }
    }

    private fun deliverCapturedResult(result: HandoverVerificationResult) {
        if (resultDelivered) return
        resultDelivered = true
        if (isAdded) {
            val resultBundle = Bundle().apply {
                putString(BUNDLE_TARGET_EXCHANGE_ID, resolvedExchangeId)
                putString(BUNDLE_EXCHANGE_ID, result.exchangeId)
                putString(BUNDLE_PIN, result.pin)
                putString(BUNDLE_METHOD, result.method.name)
            }
            parentFragmentManager.setFragmentResult(REQUEST_KEY, resultBundle)
        }
        onVerificationCaptured?.invoke(result)
        safeDismiss()
    }

    private fun safeDismiss() {
        if (isAdded) {
            dismissAllowingStateLoss()
        }
    }

    private fun showError(message: String) {
        val b = _binding ?: return
        b.tvVerificationError.text = message
        b.tvVerificationError.visibility = View.VISIBLE
    }

    private fun clearErrorBanner() {
        val b = _binding ?: return
        b.tvVerificationError.text = ""
        b.tvVerificationError.visibility = View.GONE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
