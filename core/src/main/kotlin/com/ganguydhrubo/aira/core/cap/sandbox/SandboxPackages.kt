package com.ganguydhrubo.aira.core.cap.sandbox

/**
 * The packages installed in the runtime: Python and Node, plus those the skill script manifest's `apk:` needs
 * (py3-pypdf: PDF text extraction; py3-pillow is not used by any built-in skill now, and the package itself is kept for the time being), and the tzdata needed to follow the phone's time zone.
 * All are in Alpine 3.22's main/community, and installed into the bundled runtime at build time
 * (WANT in tools/sandbox/build-runtime.py is consistent with this, checked by BundledRuntimeTest).
 */
val SANDBOX_PACKAGES: List<String> = listOf(
    "python3", "nodejs", "npm", "py3-pillow", "py3-pypdf", "tzdata",
    "py3-pip", "py3-setuptools", "py3-wheel", "py3-packaging",
    "poppler-utils", "font-wqy-zenhei", "fontconfig",
    "curl", "unzip", "zip", "git", "jq",
)
