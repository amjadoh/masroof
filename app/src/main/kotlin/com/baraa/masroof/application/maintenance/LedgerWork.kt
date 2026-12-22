package com.baraa.masroof.application.maintenance

/** What the app is doing to movements already recorded, for one quiet line at home. */
enum class LedgerWork {
    NONE,
    /** Old movements are being read again after an update: figures may still move, and nothing is counted as waiting. */
    UPDATING,
    /** An error stopped the correction; opening the app does it again. */
    RETRY,
    /** The correction after an update failed in its three tries; the old movements stay as they were. */
    GAVE_UP;

    /** While it runs, what the older version left waiting is not a question for the owner yet. */
    val countsWait: Boolean get() = this == UPDATING
}
