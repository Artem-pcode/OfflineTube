package com.artempcode.offlinetube.tile

import android.app.Activity
import android.os.Bundle
import com.artempcode.offlinetube.player.PlaybackService

/** Невидимая Activity: запасной способ стартовать плеер из плитки, когда прямой старт сервиса запрещён. */
class TileTrampolineActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PlaybackService.tileToggle(this)
        finish()
    }
}
