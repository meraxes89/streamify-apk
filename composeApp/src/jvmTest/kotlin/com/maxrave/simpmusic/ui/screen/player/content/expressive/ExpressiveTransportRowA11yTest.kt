package com.maxrave.simpmusic.ui.screen.player.content.expressive

import com.maxrave.domain.mediaservice.handler.RepeatState
import com.maxrave.simpmusic.ui.icon.Pause
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.Repeat
import com.maxrave.simpmusic.ui.icon.RepeatOne
import com.maxrave.simpmusic.ui.icon.SimpIcons
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * #632 Phase 10: the transport row's accessibility/semantics contract.
 *
 * #632's UI sweep found every transport control shipping
 * `contentDescription = ""` — a screen reader reached play/pause/next/
 * previous/shuffle/repeat and announced nothing. The descriptions are now
 * wired through string resources (`play`/`pause`/`skip_to_previous`/
 * `skip_to_next`/`shuffle`/`repeat`), and this suite pins the icon half of
 * the contract through the same selection functions the row renders, so
 * the announced description's subject can never drift from the icon the
 * button actually shows.
 */
class ExpressiveTransportRowA11yTest {

    @Test
    fun playPauseIconMirrorsPlaybackState() {
        // The announced "Pause" belongs to the icon a playing control shows.
        assertEquals(SimpIcons.Pause, playPauseIconFor(isPlaying = true), "a playing control must show the Pause icon")
        assertEquals(SimpIcons.PlayArrow, playPauseIconFor(isPlaying = false), "a paused control must show the Play icon")
    }

    @Test
    fun repeatIconMirrorsRepeatState() {
        assertEquals(SimpIcons.RepeatOne, repeatIconFor(RepeatState.One()), "repeat-one must show the RepeatOne icon")
        assertEquals(SimpIcons.Repeat, repeatIconFor(RepeatState.All()), "repeat-all must show the plain Repeat icon")
        assertEquals(SimpIcons.Repeat, repeatIconFor(RepeatState.None()), "repeat-off must show the plain Repeat icon")
    }
}
