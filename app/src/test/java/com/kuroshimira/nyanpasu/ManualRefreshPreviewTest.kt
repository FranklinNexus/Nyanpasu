package com.kuroshimira.nyanpasu

import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import com.kuroshimira.nyanpasu.ui.ManualRefreshPreview
import com.kuroshimira.nyanpasu.ui.PreviewSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ManualRefreshPreviewTest {
    private class Screen(scope: CoroutineScope) {
        val id = UUID.randomUUID()
        val pending = mutableListOf<Continuation<Drawable?>>()
        val rendered = mutableListOf<Drawable?>()
        var valid = true
        var source: PreviewSource? = PreviewSource(File("home.png"), 1, 100)
        val preview = ManualRefreshPreview(scope, { _, _, _ -> valid }, { source },
            { suspendCoroutine { pending.add(it) } }, { rendered.add(it) })
        init { preview.begin(id, 4L, "settings") }
        fun offer(url: String) = preview.offer(id, 4L, "settings", url)
    }

    @Test fun preparedPreviewShowsWithoutFetchingAndLateLocalReadsCannotCoverTheNetworkResult() = runBlocking {
        val screen = Screen(this)
        val key = "prepared:${screen.id}"
        val local = ColorDrawable(7)
        screen.preview.offer(screen.id, 4, "settings", key) { local }
        yield()
        assertSame(local, screen.rendered.last())
        assertTrue(screen.pending.isEmpty())
        screen.preview.discardPrepared(screen.id)
        assertFalse(screen.preview.showing)
        lateinit var late: Continuation<Drawable?>
        screen.preview.offer(screen.id, 4, "settings", key) { suspendCoroutine { late = it } }
        yield()
        screen.offer("new-network-candidate")
        yield()
        val remote = ColorDrawable(9)
        screen.pending.single().resume(remote)
        yield()
        late.resume(local)
        yield()
        assertSame(remote, screen.rendered.last())
    }

    @Test fun quickPreviewStaysUntilAcceptedFileDecodesButNeverCoversAnEarlierFullImage() = runBlocking {
        val screen = Screen(this)
        val previous = screen.source
        assertTrue(screen.preview.isActive)
        screen.offer("thumbnail")
        yield()
        screen.pending.single().resume(ColorDrawable(0))
        yield()
        assertTrue(screen.preview.showing)
        assertFalse(screen.preview.onStoredDecode(previous!!))
        assertTrue(screen.preview.showing)
        val full = previous.copy(modified = 2)
        screen.source = full
        assertFalse(screen.preview.finish(UUID.randomUUID(), accepted = true, displayed = previous))
        assertTrue(screen.preview.finish(screen.id, accepted = true, displayed = previous))
        assertTrue(screen.preview.showing)
        assertTrue(screen.preview.isActive)
        assertTrue(screen.preview.onStoredDecode(full))
        assertFalse(screen.preview.showing)
        assertFalse(screen.preview.isActive)
        screen.offer("late progress")
        yield()
        assertEquals(1, screen.pending.size)

        screen.preview.begin(screen.id, 4L, "settings")
        screen.offer("next")
        yield()
        screen.source = full.copy(modified = 3)
        screen.pending.last().resume(ColorDrawable(1))
        yield()
        assertFalse(screen.preview.showing)
    }

    @Test fun fullImageDrawnBeforeWorkReceiptRetiresThumbnailAndLateProgress() = runBlocking {
        val screen = Screen(this)
        screen.offer("thumbnail")
        yield()
        screen.pending.single().resume(ColorDrawable(0))
        yield()
        val full = screen.source!!.copy(modified = 2)
        screen.source = full
        assertTrue(screen.preview.onStoredDecode(full))
        screen.offer("late progress")
        assertFalse(screen.preview.finish(screen.id, accepted = true, displayed = full))
        yield()
        assertFalse(screen.preview.showing)
        assertEquals(1, screen.pending.size)
        assertNull(screen.rendered.last())
    }

    @Test fun lateFetchAfterCandidateWithdrawalPauseSettingsOrTerminalFailureIsIgnored() = runBlocking {
        val screen = Screen(this)
        screen.preview.offer(UUID.randomUUID(), 4, "settings", "other work")
        screen.preview.offer(screen.id, 3, "settings", "old refresh")
        screen.preview.offer(screen.id, 4, "other settings", "stale snapshot")
        yield()
        assertTrue(screen.pending.isEmpty())
        screen.offer("a")
        yield()
        screen.offer("")
        screen.offer("b")
        yield()
        screen.pending.first().resume(ColorDrawable(0))
        yield()
        assertFalse(screen.preview.showing)
        screen.pending.last().resume(ColorDrawable(1))
        yield()
        assertTrue(screen.preview.showing)
        screen.offer("")
        assertFalse(screen.preview.showing)
        for (stop in listOf<() -> Unit>(
            { screen.preview.dismiss() }, // target changed, or Activity paused
            { screen.valid = false },
            { screen.preview.finish(screen.id, accepted = false, displayed = screen.source) },
        )) {
            screen.valid = true
            screen.preview.begin(screen.id, 4L, "settings")
            screen.offer("b")
            yield()
            stop()
            screen.pending.last().resume(ColorDrawable(2))
            yield()
            assertFalse(screen.preview.showing)
        }
        assertEquals(2, screen.rendered.size) // b arrived once and was withdrawn once
    }
}
