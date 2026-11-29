package com.ganguydhrubo.aira.core.cap.image

import com.ganguydhrubo.aira.core.model.GeneratedImage
import com.ganguydhrubo.aira.core.model.ImageCapabilities
import com.ganguydhrubo.aira.core.model.ImageReference
import com.ganguydhrubo.aira.core.model.ImageRequest
import com.ganguydhrubo.aira.core.model.ImageResponse

/**
 * The app-side implementation of the image capability: calls the image model, writes the products into the workspace, and saves images in the workspace into the gallery.
 * Normalising workspace paths, symbolic link checks and file handle verification are all done on the app side; the core recognises only paths like `/workspace/...`.
 */
interface ImagePort {
    /** The name of the image model currently chosen, used only for records. */
    val modelName: String

    /** What the current model can do; tools refuse unsupported calls by it before sending a request. */
    val capabilities: ImageCapabilities

    /** Sends one generate/edit request; on failure throws [com.ganguydhrubo.aira.core.model.ModelError] or [com.ganguydhrubo.aira.core.model.ImageError]. */
    suspend fun generate(request: ImageRequest): ImageResponse

    /** Reads one reference image in the workspace; when the path is out of bounds, it is not an image or it is too large, throws [com.ganguydhrubo.aira.core.model.ImageError]. */
    suspend fun readReference(path: String): ImageReference

    /** Writes one image into the workspace at `/workspace/out/images/`, returning the final path and byte count; writing goes through the workspace gate, not overwriting and not following links. */
    suspend fun store(image: GeneratedImage, nameHint: String?, prompt: String): StoredImage

    /** Saves one image in the workspace into the gallery `Pictures/Aira`, returning the gallery path and content URI. */
    suspend fun saveToGallery(path: String, name: String?): SavedImage
}

/** An image already written into the workspace. */
class StoredImage(val path: String, val bytes: Int, val width: Int, val height: Int)

/** An image already saved into the gallery. */
class SavedImage(val savedAs: String, val uri: String, val bytes: Long)
