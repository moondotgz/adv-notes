package com.advnotes.app

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.WebViewAssetLoader
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Python host page must be served from assets/python/ (regression: it was looked up at the assets root). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PythonAssetsTest {
    @Test fun hostPageIsServed() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val loader = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(ctx)).build()
        val r = loader.shouldInterceptRequest(Uri.parse("https://appassets.androidplatform.net/assets/python/host.html"))
        assertNotNull(r)
        val html = r!!.data!!.bufferedReader().readText()
        assertTrue(html.contains("loadPyodide"))
    }
}
