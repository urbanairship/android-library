/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.environment

import com.urbanairship.contacts.Scope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Which scope names a contact edit is applied for: all of them known, or none. */
@RunWith(RobolectricTestRunner::class)
public class ParseContactScopesTest {

    private fun edit(vararg scopes: String, subscribe: Boolean = true) =
        SubscriptionsEdit.Contact("news", scopes.toSet(), subscribe)

    @Test
    public fun testEveryKnownScopeIsApplied() {
        assertEquals(
            setOf(Scope.APP, Scope.WEB, Scope.EMAIL, Scope.SMS),
            parseContactScopes(edit("app", "web", "email", "sms"))?.toSet()
        )
    }

    @Test
    public fun testOneUnknownScopeIgnoresTheWholeEdit() {
        // "app" is known, but it is not applied on its own.
        assertNull(parseContactScopes(edit("app", "fax")))
        assertNull(parseContactScopes(edit("app", "sms", "fax")))
    }

    @Test
    public fun testOnlyUnknownScopesIgnoreTheEdit() {
        assertNull(parseContactScopes(edit("fax")))
        assertNull(parseContactScopes(edit("fax", "pager")))
    }

    @Test
    public fun testTheDirectionDoesNotMatter() {
        assertNull(parseContactScopes(edit("app", "fax", subscribe = false)))
    }

    @Test
    public fun testAnEditWithNoScopesIsIgnored() {
        assertNull(parseContactScopes(edit()))
    }
}
