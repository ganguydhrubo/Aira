package com.ganguydhrubo.aira.media

import androidx.core.content.FileProvider

/** Hands a copy of the video made in the cache for playback to the system player as a read-only content:// address; the workspace itself is not opened up. */
class VideoPlaybackFilesProvider : FileProvider()