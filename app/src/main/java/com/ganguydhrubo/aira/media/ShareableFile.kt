package com.ganguydhrubo.aira.media

import android.net.Uri

/** A file that can be handed to another App to read: a content URI and a MIME. */
class ShareableFile(val uri: Uri, val mime: String)
