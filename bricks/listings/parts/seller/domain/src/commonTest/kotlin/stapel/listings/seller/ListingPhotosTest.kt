@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings.seller

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.image.PixelSize
import stapel.image.edit.ImageEdit
import stapel.listings.Fixture
import stapel.result.TransportFailure
import stapel.session.SessionState
import stapel.wire.MediaSourceUnreadable

class ListingPhotosTest {
    private fun SellerFixture.photos(scope: kotlinx.coroutines.test.TestScope): ListingPhotos = assertNotNull(seller.photos(scope.backgroundScope))

    @Test
    fun picksAreStoredInOrderAsTheAccountThatAddedThem() = runTest {
        val f = SellerFixture(this)
        val photos = f.photos(this)
        assertEquals(0, photos.add(listOf(picture("a.jpg"), picture("b.jpg")), max = 10))
        assertEquals(listOf(PhotoPhase.Preparing, PhotoPhase.Preparing), photos.items.value.map { it.phase })
        assertEquals(listOf("preview/a.jpg", "preview/b.jpg"), photos.items.value.map { it.preview })
        runCurrent()
        assertEquals(listOf("stored/a.jpg", "stored/b.jpg"), photos.items.value.stored)
        assertTrue(photos.items.value.settled)
        assertEquals(listOf<Pair<String, String?>>("a.jpg" to "u1", "b.jpg" to "u1"), f.uploader.madeFor)
    }

    @Test
    fun onlyWhatFitsIsTaken() = runTest {
        val f = SellerFixture(this)
        val photos = f.photos(this)
        photos.adopt(listOf("stored/x", "stored/y"))
        assertEquals(2, photos.add(listOf(picture("a.jpg"), picture("b.jpg"), picture("c.jpg")), max = 3))
        runCurrent()
        assertEquals(listOf("stored/x", "stored/y", "stored/a.jpg"), photos.items.value.stored)
    }

    @Test
    fun aFailedPhotoIsRetriedOnlyWhenAskedAndOnlyWhenItMayPass() = runTest {
        val f = SellerFixture(this)
        val photos = f.photos(this)
        f.uploader.failing["a.jpg"] = TransportFailure.Offline("test")
        f.uploader.failing["b.jpg"] = MediaSourceUnreadable("gone")
        photos.add(listOf(picture("a.jpg"), picture("b.jpg")), max = 10)
        runCurrent()
        val (a, b) = photos.items.value
        assertEquals(true to false, assertIs<PhotoPhase.Failed>(a.phase).retryable to assertIs<PhotoPhase.Failed>(b.phase).retryable)
        assertEquals(emptyList(), photos.items.value.stored)
        assertEquals(2, f.uploader.madeFor.size)
        photos.retry(b.id)
        photos.retry(a.id)
        runCurrent()
        assertEquals(listOf("stored/a.jpg"), photos.items.value.stored)
        assertEquals(3, f.uploader.madeFor.size)
    }

    @Test
    fun photosMoveAndTheFirstIsTheCover() = runTest {
        val f = SellerFixture(this)
        val photos = f.photos(this)
        photos.adopt(listOf("1", "2", "3"))
        val ids = photos.items.value.map { it.id }
        photos.move(ids[2], -1)
        assertEquals(listOf("1", "3", "2"), photos.items.value.stored)
        photos.move(ids[2], -5)
        assertEquals(listOf("3", "1", "2"), photos.items.value.stored)
        photos.move(ids[2], -1)
        photos.remove(ids[0])
        assertEquals(listOf("3", "2"), photos.items.value.stored)
    }

    @Test
    fun anEditReplacesThePictureAndKeepsTheStoredOneUntilItIsStored() = runTest {
        val f = SellerFixture(this)
        val photos = f.photos(this)
        val original = picture("a.jpg")
        photos.add(listOf(original), max = 10)
        runCurrent()
        val id = photos.items.value.single().id
        val gate = CompletableDeferred<Unit>().also { f.uploader.gates["a-edited.jpg"] = it }
        val edited = ListingPicture(picture("a-edited.jpg").source, "preview/edited", ListingPictureEdit(original, ImageEdit(PixelSize(4, 3))))
        photos.replace(id, edited)
        runCurrent()
        // The unedited picture is not shown for the edited one.
        assertEquals("preview/edited", photos.items.value.single().preview)
        // Still the listing's photo while the edit is on its way.
        assertEquals(listOf("stored/a.jpg"), photos.items.value.stored)
        assertEquals(false, photos.items.value.settled)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("stored/a-edited.jpg"), photos.items.value.stored)
        assertSame(original, photos.items.value.single().picture?.pristine)
        assertFailsWith<IllegalArgumentException> { ListingPictureEdit(edited, ImageEdit(PixelSize(4, 3))) }
    }

    @Test
    fun aLateAnswerOfAReplacedOrRemovedPictureLandsNowhere() = runTest {
        val f = SellerFixture(this)
        val photos = f.photos(this)
        val gate = CompletableDeferred<Unit>().also { f.uploader.gates["a.jpg"] = it }
        photos.add(listOf(picture("a.jpg"), picture("b.jpg")), max = 10)
        runCurrent()
        val (a, b) = photos.items.value.map { it.id }
        photos.replace(a, picture("c.jpg"))
        photos.remove(b)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("stored/c.jpg"), photos.items.value.stored)
    }

    @Test
    fun aPhotoAddedWhileNobodyIsSignedInIsNeverSent() = runTest {
        val f = SellerFixture(this, session = SessionState.Unauthenticated(null))
        val photos = f.photos(this)
        photos.add(listOf(picture("a.jpg")), max = 10)
        f.sessions.value = Fixture.member(2)
        runCurrent()
        val photo = photos.items.value.single()
        assertEquals(false, assertIs<PhotoPhase.Failed>(photo.phase).retryable)
        photos.retry(photo.id)
        runCurrent()
        assertEquals(emptyList<Pair<String, String?>>(), f.uploader.madeFor)
    }
}
