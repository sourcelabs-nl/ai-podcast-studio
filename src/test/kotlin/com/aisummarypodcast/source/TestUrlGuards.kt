package com.aisummarypodcast.source

import com.aisummarypodcast.config.AppProperties
import com.aisummarypodcast.config.SourceProperties
import io.mockk.every
import io.mockk.mockk

/** A [UrlGuard] for tests; fetcher tests serve from localhost, so they allow private addresses. */
fun testUrlGuard(allowPrivateAddresses: Boolean = true): UrlGuard {
    val props = mockk<AppProperties>()
    every { props.source } returns SourceProperties(allowPrivateAddresses = allowPrivateAddresses)
    return UrlGuard(props)
}
