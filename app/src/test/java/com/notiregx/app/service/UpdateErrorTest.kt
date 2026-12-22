package com.notiregx.app.service

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class UpdateErrorTest {
    @Test fun httpStatusIsServerWithCode() =
        assertEquals(UpdateError(UpdateErrorKind.SERVER, 404), classifyUpdateError(HttpStatusException(404)))

    @Test fun ioIsNetwork() {
        assertEquals(UpdateErrorKind.NETWORK, classifyUpdateError(IOException("x")).kind)
        assertEquals(UpdateErrorKind.NETWORK, classifyUpdateError(UnknownHostException()).kind)
    }

    @Test fun jsonIsAnswer() =
        assertEquals(UpdateErrorKind.ANSWER, classifyUpdateError(JSONException("x")).kind)

    @Test fun otherIsOther() =
        assertEquals(UpdateErrorKind.OTHER, classifyUpdateError(IllegalStateException("x")).kind)
}
