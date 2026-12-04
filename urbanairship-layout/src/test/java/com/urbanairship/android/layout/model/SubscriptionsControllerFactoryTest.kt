/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.model

import com.urbanairship.android.layout.ThomasModelFactory
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.SharedState
import com.urbanairship.android.layout.environment.State
import com.urbanairship.android.layout.info.ViewInfo
import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonValue
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** How `subscriptions_controller` is registered with the model factory, and which state a node sees. */
@RunWith(RobolectricTestRunner::class)
public class SubscriptionsControllerFactoryTest {

    private val testScope = TestScope(StandardTestDispatcher())

    /** The layout state each node was built with, in the order the factory built them. */
    private val builtWith = mutableListOf<LayoutState>()

    private val environment: ModelEnvironment = mockk(relaxed = true) {
        every { modelScope } returns testScope
        every { layoutEvents } returns emptyFlow()
        // A relaxed mock would hand out mock states.
        every { stateStorage } returns null
        every { withState(any()) } answers {
            builtWith += firstArg<LayoutState>()
            this@mockk
        }
    }

    private fun info(json: String): ViewInfo = ViewInfo.viewInfoFromJson(JsonValue.parseString(json).optMap())

    private fun controller(identifier: String, child: String) =
        """{ "type": "subscriptions_controller", "identifier": "$identifier", "view": $child }"""

    private val empty = """{ "type": "empty_view" }"""

    /** The layout state around content that is loaded later, such as an async view's. */
    private fun parentLayoutState(subscriptions: SharedState<State.Subscriptions>?) = LayoutState(
        pager = null,
        checkbox = null,
        radio = null,
        score = null,
        asyncView = null,
        layout = LayoutState.EMPTY.layout,
        video = null,
        videoControl = null,
        thomasState = LayoutState.EMPTY.thomasState,
        thomasForm = null,
        parentForm = null,
        pagerTracker = null,
        subscriptions = subscriptions
    )

    @Test
    public fun testTheIdentifierIsRequired() {
        assertThrows(JsonException::class.java) {
            info("""{ "type": "subscriptions_controller", "view": $empty }""")
        }
    }

    @Test
    public fun testTheFactoryBuildsTheControllerAroundItsView() {
        val model = ThomasModelFactory().create(info(controller("sub", empty)), environment)

        assertTrue(model is SubscriptionsController)
        assertTrue((model as SubscriptionsController).view is EmptyModel)
    }

    @Test
    public fun testTheControllerAndItsViewShareTheControllersState() {
        ThomasModelFactory().create(info(controller("sub", empty)), environment)

        // The child is built first, then the controller; both see the same state.
        assertEquals(2, builtWith.size)
        val state = builtWith[0].subscriptions
        assertNotNull(state)
        assertEquals(State.Subscriptions.Loading("sub"), state!!.changes.value)
        assertSame(state, builtWith[1].subscriptions)
    }

    @Test
    public fun testNothingOutsideAControllerSeesSubscriptions() {
        ThomasModelFactory().create(info(empty), environment)

        assertTrue(builtWith.all { it.subscriptions == null })
    }

    @Test
    public fun testAnInnerControllerShadowsTheOuterOneForItsViews() {
        ThomasModelFactory().create(info(controller("outer", controller("inner", empty))), environment)

        val identifiers = builtWith.map { (it.subscriptions?.changes?.value as State.Subscriptions).identifier }
        // The innermost view and the inner controller, then the outer controller.
        assertEquals(listOf("inner", "inner", "outer"), identifiers)
    }

    @Test
    public fun testContentLoadedInsideAControllerSeesThatController() {
        val parentState = SharedState<State.Subscriptions>(State.Subscriptions.Loading("outer"))
        val parent = parentLayoutState(parentState)

        ThomasModelFactory().create(info(empty), environment, parentLayoutState = parent)

        assertTrue(builtWith.isNotEmpty())
        assertTrue(builtWith.all { it.subscriptions === parentState })
    }

    @Test
    public fun testContentLoadedOutsideAControllerHasNone() {
        ThomasModelFactory().create(info(empty), environment, parentLayoutState = parentLayoutState(null))

        assertTrue(builtWith.all { it.subscriptions == null })
        assertNull(builtWith.firstOrNull()?.subscriptions)
    }
}
