package com.borrowbuddy.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.net.Uri
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Utility helper for central profile avatar management:
 * - Remote Cloudinary profile image loading via Glide with disk and memory caching
 * - Local image persistence (saving, loading, deletion) strictly within app internal storage
 * - UID-scoped filenames: `profile_avatar_{uid}.jpg`
 * - Memory-efficient bitmap downsampling to prevent out-of-memory errors
 * - Dynamic fallback to student initials when no photo is configured or load fails
 */
object AvatarHelper {

    private const val AVATAR_DIR = "profile_photos"
    private const val AVATAR_FILE_PREFIX = "profile_avatar_"
    private const val AVATAR_FILE_EXT = ".jpg"
    private const val MAX_DIMENSION = 800

    // In-memory cache of UID -> resolved local path (or "" if known absent) to avoid repeated disk stat() on UI thread
    private val localPathCache = ConcurrentHashMap<String, String>()

    /**
     * Resolves the UID-specific profile avatar filename.
     * Never falls back to a shared file when UID is null or empty.
     */
    fun resolveAvatarFileName(uid: String?): String? {
        val cleanUid = uid?.trim().orEmpty()
        if (cleanUid.isEmpty()) return null
        return "$AVATAR_FILE_PREFIX$cleanUid$AVATAR_FILE_EXT"
    }

    /**
     * Generate 1-2 uppercase initials from a student's full name.
     */
    fun getInitials(name: String): String {
        return name.split(" ")
            .filter { it.isNotBlank() }
            .take(2)
            .map { it.first().uppercaseChar() }
            .joinToString("")
            .ifBlank { "HM" }
    }

    /**
     * Safely clears any active or previous Glide request associated with the ImageView.
     * Prevents recycled ImageViews from displaying stale or in-flight requests.
     */
    fun clearGlide(context: Context, imageView: ImageView?) {
        if (imageView == null) return
        try {
            if (context is android.app.Activity && (context.isDestroyed || context.isFinishing)) {
                return
            }
            Glide.with(context).clear(imageView)
        } catch (_: Exception) {
            // Context destroyed or running in headless unit test
        }
    }

    /**
     * Safely load an avatar into an ImageView, or fallback to the initials TextView.
     * Supports:
     * 1. Remote Cloudinary HTTPS URLs (rendered with Glide, cached to disk/memory)
     * 2. Local internal storage profile photos (UID-scoped: `profile_avatar_{uid}.jpg`)
     * 3. Offline fallback from remote HTTPS URL to local UID-scoped avatar file
     * 4. Dynamic initials fallback when no photo is configured or loading fails
     */
    fun loadAvatar(
        context: Context,
        photoUri: String?,
        photoImageView: ImageView?,
        initialsTextView: TextView?,
        name: String,
        targetSizeDp: Int = 80,
        uid: String? = null
    ) {
        val initials = getInitials(name)
        initialsTextView?.text = initials

        // 1. If photoUri is a remote HTTPS Cloudinary URL, load via Glide
        if (!photoUri.isNullOrBlank() && photoUri.startsWith("https://", ignoreCase = true)) {
            try {
                // Show initials while loading begins
                initialsTextView?.visibility = View.VISIBLE
                photoImageView?.visibility = View.INVISIBLE
                val density = try { context.resources.displayMetrics.density } catch (_: Exception) { 1f }
                val targetPx = (targetSizeDp * density).toInt().coerceAtLeast(64)

                Glide.with(context)
                    .load(photoUri)
                    .override(targetPx, targetPx)
                    .circleCrop()
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .listener(object : RequestListener<Drawable> {
                        override fun onLoadFailed(
                            e: GlideException?,
                            model: Any?,
                            target: Target<Drawable>,
                            isFirstResource: Boolean
                        ): Boolean {
                            // Remote load failed (device offline or network error):
                            // Fall back to the UID-specific local avatar file before showing initials
                            loadLocalAvatarOrInitials(
                                context = context,
                                photoImageView = photoImageView,
                                initialsTextView = initialsTextView,
                                targetSizeDp = targetSizeDp,
                                uid = uid
                            )
                            return true
                        }

                        override fun onResourceReady(
                            resource: Drawable,
                            model: Any,
                            target: Target<Drawable>?,
                            dataSource: DataSource,
                            isFirstResource: Boolean
                        ): Boolean {
                            photoImageView?.visibility = View.VISIBLE
                            initialsTextView?.visibility = View.INVISIBLE
                            return false
                        }
                    })
                    .into(photoImageView ?: return)
                return
            } catch (_: Exception) {
                // Headless test or destroyed context fallback
                loadLocalAvatarOrInitials(
                    context = context,
                    photoImageView = photoImageView,
                    initialsTextView = initialsTextView,
                    targetSizeDp = targetSizeDp,
                    uid = uid
                )
                return
            }
        }

        // 2. Fallback: attempt to resolve local file from user's UID on local disk
        loadLocalAvatarOrInitials(
            context = context,
            photoImageView = photoImageView,
            initialsTextView = initialsTextView,
            targetSizeDp = targetSizeDp,
            uid = uid,
            fallbackPath = photoUri
        )
    }

    /**
     * Attempts to load a UID-scoped local avatar file (`profile_avatar_{uid}.jpg`).
     * Loads via Glide with circular crop and background decoding to prevent main-thread lag.
     * Falls back to initials if the local file does not exist, cannot be decoded, or UID is empty.
     */
    private fun loadLocalAvatarOrInitials(
        context: Context,
        photoImageView: ImageView?,
        initialsTextView: TextView?,
        targetSizeDp: Int,
        uid: String?,
        fallbackPath: String? = null
    ) {
        val cleanUid = uid?.trim().orEmpty()
        val resolvedLocalPath = if (cleanUid.isNotEmpty()) {
            getLocalProfilePhotoPath(context, cleanUid)
        } else if (!fallbackPath.isNullOrBlank() && !fallbackPath.startsWith("http://", ignoreCase = true) && !fallbackPath.startsWith("https://", ignoreCase = true)) {
            try {
                val parsed = Uri.parse(fallbackPath)
                if (parsed.scheme == "file") parsed.path ?: fallbackPath else fallbackPath
            } catch (_: Exception) {
                fallbackPath
            }
        } else {
            null
        }

        if (!resolvedLocalPath.isNullOrBlank()) {
            val localFile = File(resolvedLocalPath)
            if (localFile.exists() && localFile.canRead() && localFile.length() > 0) {
                // Clear any prior Glide request before switching to local avatar
                clearGlide(context, photoImageView)

                try {
                    val density = try { context.resources.displayMetrics.density } catch (_: Exception) { 1f }
                    val targetPx = (targetSizeDp * density).toInt().coerceAtLeast(64)
                    Glide.with(context)
                        .load(localFile)
                        .override(targetPx, targetPx)
                        .circleCrop()
                        .listener(object : RequestListener<Drawable> {
                            override fun onLoadFailed(
                                e: GlideException?,
                                model: Any?,
                                target: Target<Drawable>,
                                isFirstResource: Boolean
                            ): Boolean {
                                showInitialsFallback(context, photoImageView, initialsTextView)
                                return true
                            }

                            override fun onResourceReady(
                                resource: Drawable,
                                model: Any,
                                target: Target<Drawable>?,
                                dataSource: DataSource,
                                isFirstResource: Boolean
                            ): Boolean {
                                photoImageView?.visibility = View.VISIBLE
                                initialsTextView?.visibility = View.INVISIBLE
                                return false
                            }
                        })
                        .into(photoImageView ?: return)
                    return
                } catch (_: Exception) {
                    // Fallback to sampled bitmap decoding if Glide fails (e.g. unit test or destroyed context)
                    val density = try { context.resources.displayMetrics.density } catch (_: Exception) { 1f }
                    val targetPx = (targetSizeDp * density).toInt().coerceAtLeast(64)
                    val bitmap = decodeSampledBitmap(localFile, targetPx, targetPx)
                    if (bitmap != null) {
                        photoImageView?.setImageBitmap(bitmap)
                        photoImageView?.visibility = View.VISIBLE
                        initialsTextView?.visibility = View.GONE
                        return
                    }
                }
            }
        }

        // 3. Fallback to initials if no valid image exists
        showInitialsFallback(context, photoImageView, initialsTextView)
    }

    /**
     * Clears previous Glide request, resets ImageView drawable, and displays initials.
     */
    private fun showInitialsFallback(
        context: Context,
        photoImageView: ImageView?,
        initialsTextView: TextView?
    ) {
        clearGlide(context, photoImageView)
        photoImageView?.setImageDrawable(null)
        photoImageView?.visibility = View.GONE
        initialsTextView?.visibility = View.VISIBLE
    }

    /**
     * Computes scaled dimensions fitting within [maxDimension] while preserving aspect ratio.
     */
    internal fun computeScaledDimensions(srcWidth: Int, srcHeight: Int, maxDimension: Int): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0 || maxDimension <= 0) return 1 to 1
        if (srcWidth <= maxDimension && srcHeight <= maxDimension) return srcWidth to srcHeight
        val ratio = minOf(maxDimension.toFloat() / srcWidth, maxDimension.toFloat() / srcHeight)
        val targetW = (srcWidth * ratio).toInt().coerceAtLeast(1)
        val targetH = (srcHeight * ratio).toInt().coerceAtLeast(1)
        return targetW to targetH
    }

    private fun scaleBitmapIfNeeded(bitmap: Bitmap, maxDimension: Int): Bitmap {
        if (bitmap.width <= maxDimension && bitmap.height <= maxDimension) return bitmap
        val (targetW, targetH) = computeScaledDimensions(bitmap.width, bitmap.height, maxDimension)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true).also {
            if (it != bitmap) bitmap.recycle()
        }
    }

    /**
     * Decodes an image URI with bounds/subsampling and scales it within [maxDimension]
     * to avoid large main-heap allocations on high-megapixel or HEIC photos.
     */
    private fun decodeDownsampledBitmapFromUri(
        context: Context,
        sourceUri: Uri,
        maxDimension: Int = MAX_DIMENSION
    ): Bitmap? {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            try {
                val source = android.graphics.ImageDecoder.createSource(context.contentResolver, sourceUri)
                return android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    val srcW = info.size.width
                    val srcH = info.size.height
                    if (srcW > 0 && srcH > 0 && (srcW > maxDimension || srcH > maxDimension)) {
                        val (targetW, targetH) = computeScaledDimensions(srcW, srcH, maxDimension)
                        decoder.setTargetSize(targetW, targetH)
                    }
                }
            } catch (_: Throwable) {
                // Fall back to BitmapFactory path below
            }
        }

        // Note: BitmapFactory.decodeStream with inJustDecodeBounds = true intentionally returns null;
        // do not treat the return value as a failure — inspect boundsOptions.outWidth/outHeight instead.
        val boundsOptions = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        val firstStream = context.contentResolver.openInputStream(sourceUri) ?: return null
        firstStream.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOptions)
        }

        if (boundsOptions.outWidth <= 0 || boundsOptions.outHeight <= 0) {
            val fallbackStream = context.contentResolver.openInputStream(sourceUri) ?: return null
            val rawBitmap = fallbackStream.use { stream ->
                BitmapFactory.decodeStream(stream)
            } ?: return null
            return scaleBitmapIfNeeded(rawBitmap, maxDimension)
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(boundsOptions, maxDimension, maxDimension)
        }
        val secondStream = context.contentResolver.openInputStream(sourceUri) ?: return null
        val sampledBitmap = secondStream.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        } ?: return null

        return scaleBitmapIfNeeded(sampledBitmap, maxDimension)
    }

    /**
     * Reads from a photo picker URI, decodes with downsampling (max 800px), and produces
     * a temporary compressed JPEG file in the application's cache directory ready for Cloudinary upload.
     * Returns null if reading or decoding fails.
     */
    fun prepareUploadFileFromUri(context: Context, sourceUri: Uri): File? {
        return try {
            val scaledBitmap = decodeDownsampledBitmapFromUri(context, sourceUri, MAX_DIMENSION) ?: return null
            val tempFile = File(context.cacheDir, "upload_avatar_${System.currentTimeMillis()}.jpg")
            try {
                FileOutputStream(tempFile).use { fos ->
                    scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                    fos.flush()
                }
            } finally {
                scaledBitmap.recycle()
            }
            if (tempFile.exists() && tempFile.length() > 0L) tempFile else null
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /**
     * Copies an already prepared JPEG file to the UID-scoped internal profile photo location.
     * Avoids decoding the picker URI a second time after upload succeeds.
     */
    fun savePreparedAvatarFile(context: Context, preparedFile: File, uid: String?): String? {
        val fileName = resolveAvatarFileName(uid) ?: return null
        val cleanUid = uid?.trim().orEmpty()
        if (!preparedFile.exists() || preparedFile.length() <= 0L) return null
        return try {
            val dir = File(context.filesDir, AVATAR_DIR)
            if (!dir.exists()) dir.mkdirs()
            val targetFile = File(dir, fileName)
            preparedFile.copyTo(targetFile, overwrite = true)
            localPathCache[cleanUid] = targetFile.absolutePath
            targetFile.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Read from a photo picker URI, decode with downsampling, and persist to app internal storage
     * using a UID-specific filename (`profile_avatar_{uid}.jpg`).
     * Returns the absolute path of the persisted image file, or null on failure / missing UID.
     */
    fun saveProfilePhotoFromUri(context: Context, sourceUri: Uri, uid: String?): String? {
        val fileName = resolveAvatarFileName(uid) ?: return null
        val cleanUid = uid?.trim().orEmpty()
        return try {
            val scaledBitmap = decodeDownsampledBitmapFromUri(context, sourceUri, MAX_DIMENSION) ?: return null
            val dir = File(context.filesDir, AVATAR_DIR)
            if (!dir.exists()) dir.mkdirs()

            val targetFile = File(dir, fileName)
            try {
                FileOutputStream(targetFile).use { fos ->
                    scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                    fos.flush()
                }
            } finally {
                scaledBitmap.recycle()
            }

            localPathCache[cleanUid] = targetFile.absolutePath
            targetFile.absolutePath
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Delete the locally persisted profile photo file for a specific UID.
     * Does NOT affect any other user's photo file.
     */
    fun deleteProfilePhoto(context: Context, uid: String?): Boolean {
        val fileName = resolveAvatarFileName(uid) ?: return false
        val cleanUid = uid?.trim().orEmpty()
        return try {
            val targetFile = File(context.filesDir, "$AVATAR_DIR/$fileName")
            localPathCache[cleanUid] = ""
            if (targetFile.exists()) {
                targetFile.delete()
            } else {
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Check if a locally persisted profile photo exists for a specific UID and return its absolute path.
     * Never falls back to a shared file for null or missing UIDs.
     */
    fun getLocalProfilePhotoPath(context: Context, uid: String?): String? {
        val fileName = resolveAvatarFileName(uid) ?: return null
        val cleanUid = uid?.trim().orEmpty()
        localPathCache[cleanUid]?.let { cached ->
            return cached.ifEmpty { null }
        }
        val targetFile = File(context.filesDir, "$AVATAR_DIR/$fileName")
        val resolved = if (targetFile.exists() && targetFile.canRead() && targetFile.length() > 0) {
            targetFile.absolutePath
        } else {
            ""
        }
        localPathCache[cleanUid] = resolved
        return resolved.ifEmpty { null }
    }

    private fun decodeSampledBitmap(file: File, reqWidth: Int, reqHeight: Int): Bitmap? {
        if (!file.exists() || !file.canRead()) return null
        return try {
            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(file.absolutePath, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return null

            options.inSampleSize = calculateInSampleSize(options, reqWidth, reqHeight)
            options.inJustDecodeBounds = false
            BitmapFactory.decodeFile(file.absolutePath, options)
        } catch (e: Exception) {
            null
        }
    }

    private fun calculateInSampleSize(options: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
        val (height: Int, width: Int) = options.outHeight to options.outWidth
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            val halfHeight: Int = height / 2
            val halfWidth: Int = width / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }
}
