package ani.dantotsu.media.manga.mangareader

import android.animation.ObjectAnimator
import android.content.res.Resources.getSystem
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.RecyclerView
import ani.dantotsu.R
import ani.dantotsu.databinding.ItemImageBinding
import ani.dantotsu.media.manga.MangaChapter
import ani.dantotsu.media.manga.KotatsuImageDecoder
import ani.dantotsu.media.manga.MangaCache
import ani.dantotsu.settings.CurrentReaderSettings.Directions.LEFT_TO_RIGHT
import ani.dantotsu.settings.CurrentReaderSettings.Directions.RIGHT_TO_LEFT
import ani.dantotsu.settings.CurrentReaderSettings.Layouts.PAGED
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import uy.kohesive.injekt.api.get

open class ImageAdapter(
    activity: MangaReaderActivity,
    chapter: MangaChapter
) : BaseImageAdapter(activity, chapter) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ImageViewHolder {
        val binding = ItemImageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ImageViewHolder(binding)
    }

    inner class ImageViewHolder(binding: ItemImageBinding) : RecyclerView.ViewHolder(binding.root)

    open suspend fun loadBitmap(position: Int, parent: View): Bitmap? {
        val link = images.getOrNull(position)?.url ?: return null
        if (link.url.isEmpty()) return null

        val transforms = mutableListOf<BitmapTransformation>()
        val parserTransformation = activity.getTransformation(images[position])

        if (parserTransformation != null) transforms.add(parserTransformation)
        if (settings.cropBorders) {
            transforms.add(RemoveBordersTransformation(true, settings.cropBorderThreshold))
            transforms.add(RemoveBordersTransformation(false, settings.cropBorderThreshold))
        }

        return activity.loadBitmap(link, transforms)
    }

    override suspend fun loadImage(position: Int, parent: View): Boolean {
        val imageView = parent.findViewById<SubsamplingScaleImageView>(R.id.imgProgImageNoGestures)
            ?: return false
        val progress = parent.findViewById<View>(R.id.imgProgProgress) ?: return false
        imageView.recycle()
        imageView.visibility = View.GONE

        val link = images.getOrNull(position)?.url ?: return false
        val transforms = mutableListOf<BitmapTransformation>()
        activity.getTransformation(images[position])?.let(transforms::add)
        if (settings.cropBorders) {
            transforms.add(RemoveBordersTransformation(true, settings.cropBorderThreshold))
            transforms.add(RemoveBordersTransformation(false, settings.cropBorderThreshold))
        }

        var imageWidth: Int
        var imageHeight: Int
        var imageSource: ImageSource
        val mangaCache = uy.kohesive.injekt.Injekt.get<MangaCache>()
        val kotatsuData = if (transforms.isEmpty()) mangaCache.get(link.url) else null
        val cachedPage = kotatsuData?.fetchToCacheFile(activity)

        val downscaleEnabled = PrefManager.getVal<Boolean>(PrefName.DownscaleReaderImages)
        if (cachedPage != null && !downscaleEnabled &&
            cachedPage.mimeType?.contains("avif", true) != true &&
            cachedPage.file.extension.lowercase() != "avif"
        ) {
            // Keep the compressed source on disk. SSIV reads only the visible image tiles,
            // avoiding a full-height ARGB bitmap allocation for tall manhwa pages.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(cachedPage.file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
            imageWidth = bounds.outWidth
            imageHeight = bounds.outHeight
            imageSource = ImageSource.uri(Uri.fromFile(cachedPage.file))
            ani.dantotsu.util.Logger.log(
                "Kotatsu reader using disk-backed image source: ${imageWidth}x${imageHeight}, fileBytes=${cachedPage.file.length()}"
            )
        } else {
            val decodedBitmap = if (cachedPage != null) {
                KotatsuImageDecoder.decode(
                    cachedPage.file.readBytes(),
                    cachedPage.mimeType,
                    downscale = downscaleEnabled
                )
            } else {
                loadBitmap(position, parent)
            } ?: return false
            imageWidth = decodedBitmap.width
            imageHeight = decodedBitmap.height
            imageSource = ImageSource.cachedBitmap(decodedBitmap)
        }

        var sWidth = getSystem().displayMetrics.widthPixels
        var sHeight = getSystem().displayMetrics.heightPixels

        if (settings.layout != PAGED)
            parent.updateLayoutParams {
                if (settings.direction != LEFT_TO_RIGHT && settings.direction != RIGHT_TO_LEFT) {
                    sHeight =
                        if (settings.wrapImages) imageHeight else (sWidth * imageHeight * 1f / imageWidth).toInt()
                    height = sHeight
                } else {
                    sWidth =
                        if (settings.wrapImages) imageWidth else (sHeight * imageWidth * 1f / imageHeight).toInt()
                    width = sWidth
                }
            }

        imageView.visibility = View.VISIBLE
        imageView.setImage(imageSource)

        val parentArea = sWidth * sHeight * 1f
        val bitmapArea = imageWidth * imageHeight * 1f
        val scale =
            if (parentArea < bitmapArea) (bitmapArea / parentArea) else (parentArea / bitmapArea)

        imageView.maxScale = scale * 1.1f
        imageView.minScale = scale

        ObjectAnimator.ofFloat(parent, "alpha", 0f, 1f)
            .setDuration((400 * PrefManager.getVal<Float>(PrefName.AnimationSpeed)).toLong())
            .start()
        progress.visibility = View.GONE

        return true
    }

    override fun getItemCount(): Int = images.size

    override fun isZoomed(): Boolean {
        val imageView =
            activity.findViewById<SubsamplingScaleImageView>(R.id.imgProgImageNoGestures)
        return imageView.scale > imageView.minScale
    }

    override fun setZoom(zoom: Float) {
        val imageView =
            activity.findViewById<SubsamplingScaleImageView>(R.id.imgProgImageNoGestures)
        imageView.setScaleAndCenter(zoom, imageView.center)
    }
}
